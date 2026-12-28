package com.focusguard.app.dns

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.core.AppPrefs
import com.focusguard.app.core.DnsPreset
import com.focusguard.app.core.EventLogStore
import com.focusguard.app.core.EventType
import com.focusguard.app.ui.MainActivity
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local on-device DNS-only split-tunnel VPN service (dual-stack IPv4 + IPv6).
 * Only routes virtual DNS endpoints (10.111.222.1/32 and fd00:111:222::1/128) so normal
 * app/video traffic stays at full native speed while every DNS lookup is filtered locally.
 */
class AdBlockVpnService : VpnService() {

    private val running = AtomicBoolean(false)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var readerThread: Thread? = null
    private val workerPool = ThreadPoolExecutor(
        2,
        8,
        20L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(64),
        ThreadFactory { r -> Thread(r, "fg-dns-worker").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy()
    ).apply { allowCoreThreadTimeOut(true) }
    private val tunWriteLock = Any()
    private val lifecycleLock = Any()
    private val recentLogTimes = ConcurrentHashMap<String, Long>()
    private val safeSearchIpCache = ConcurrentHashMap<String, CachedIp>()
    private val upstreamAddrCache = ConcurrentHashMap<String, InetAddress>()
    private val dnsCache = DnsResponseCache(maxEntries = 512)
    private var lastNotifUpdateMs = 0L

    private lateinit var prefs: AppPrefs
    private lateinit var blocklist: BlocklistStore
    private lateinit var eventLogs: EventLogStore
    private var powerManager: PowerManager? = null

    private data class CachedIp(val ipv4: ByteArray, val expiresAtMs: Long)

    override fun onCreate() {
        super.onCreate()
        val app = application as FocusGuardApp
        prefs = app.prefs
        blocklist = app.blocklist
        eventLogs = app.eventLogs
        powerManager = getSystemService(PowerManager::class.java)
        activeInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.vpnDesired = false
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                blocklist.refreshCustomLists(prefs)
                dnsCache.clear()
                safeSearchIpCache.clear()
                updateNotification()
                return START_STICKY
            }
            else -> {
                prefs.vpnDesired = true
                startVpn()
                return START_STICKY
            }
        }
    }

    private fun startVpn() {
        if (running.get()) {
            updateNotification()
            return
        }
        blocklist.ensureLoaded()

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val builder = Builder()
            .setSession("FocusGuard DNS Shield")
            .setMtu(1500)
            .addAddress(VPN_ADDR_V4, 30)
            .addDnsServer(VIRTUAL_DNS_V4)
            .addRoute(VIRTUAL_DNS_V4, 32)
            .setBlocking(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { builder.setMetered(false) }
        }
        runCatching { builder.setUnderlyingNetworks(null) }

        // Add IPv6 virtual DNS only if supported; fall back to IPv4-only if establish fails
        val ipv6Added = runCatching {
            builder.addAddress(VPN_ADDR_V6, 126)
                .addDnsServer(VIRTUAL_DNS_V6)
                .addRoute(VIRTUAL_DNS_V6, 128)
            true
        }.getOrDefault(false)

        // Exclude FocusGuard itself so manual hosts updates never loop
        runCatching { builder.addDisallowedApplication(packageName) }

        var establishError: String? = null
        var pfd = runCatching { builder.establish() }.getOrElse { e ->
            establishError = e.message ?: e.javaClass.simpleName
            Log.e(TAG, "Failed to establish dual-stack VPN", e)
            null
        }

        // Retry IPv4-only if IPv6 setup broke establish() on this phone/network
        if (pfd == null && ipv6Added) {
            val v4Builder = Builder()
                .setSession("FocusGuard DNS Shield")
                .setMtu(1500)
                .addAddress(VPN_ADDR_V4, 30)
                .addDnsServer(VIRTUAL_DNS_V4)
                .addRoute(VIRTUAL_DNS_V4, 32)
                .setBlocking(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { v4Builder.setMetered(false) }
            }
            runCatching { v4Builder.setUnderlyingNetworks(null) }
            runCatching { v4Builder.addDisallowedApplication(packageName) }
            pfd = runCatching { v4Builder.establish() }.getOrElse { e ->
                establishError = e.message ?: e.javaClass.simpleName
                Log.e(TAG, "Failed to establish IPv4-only VPN", e)
                null
            }
        }

        if (pfd == null) {
            lastError = establishError ?: "VPN permission revoked or blocked by another VPN"
            Log.w(TAG, "VPN establish returned null: $lastError")
            prefs.vpnDesired = false
            isRunning = false
            sendStatusBroadcast()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        lastError = null
        synchronized(lifecycleLock) {
            vpnInterface = pfd
            running.set(true)
            isRunning = true
        }
        sendStatusBroadcast()

        readerThread = Thread({ readLoop(pfd) }, "fg-dns-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val buffer = ByteArray(4096)

        try {
            while (running.get()) {
                val length = input.read(buffer)
                if (length < 0) break
                if (length == 0) continue

                val query = DnsPacketCodec.parseUdpDnsQuery(buffer, length) ?: continue
                handleQuery(query, output)
            }
        } catch (e: Exception) {
            if (running.get()) {
                Log.w(TAG, "VPN read loop stopped: ${e.message}")
            }
        } finally {
            // Do not close input/output streams directly — stopVpn() owns closing pfd once.
            if (running.get()) {
                stopVpn()
            }
        }
    }

    private fun handleQuery(query: DnsPacketCodec.ParsedDnsPacket, output: FileOutputStream) {
        prefs.incrementTotalQueries()

        val verdict = blocklist.evaluate(
            rawDomain = query.domain,
            adBlockEnabled = prefs.adBlockEnabled,
            adultBlockEnabled = prefs.adultBlockEnabled,
            safeSearchEnabled = prefs.safeSearchEnabled
        )

        when (verdict) {
            BlockVerdict.BLOCK_AD -> {
                prefs.incrementAdsBlocked()
                val dnsResp = DnsPacketCodec.buildSinkholeDnsPayload(query)
                writePacket(output, DnsPacketCodec.wrapUdpResponse(query, dnsResp))
                recordThrottled(EventType.AD, "Ad blocked", query.domain)
                maybeUpdateNotification()
                return
            }
            BlockVerdict.BLOCK_ADULT -> {
                prefs.incrementAdultBlocked()
                val dnsResp = DnsPacketCodec.buildSinkholeDnsPayload(query)
                writePacket(output, DnsPacketCodec.wrapUdpResponse(query, dnsResp))
                recordThrottled(EventType.ADULT, "Adult domain blocked", maskDomain(query.domain))
                maybeUpdateNotification()
                return
            }
            BlockVerdict.SAFESEARCH_GOOGLE,
            BlockVerdict.SAFESEARCH_BING,
            BlockVerdict.SAFESEARCH_DUCKDUCKGO -> {
                workerPool.execute {
                    val safeHost = when (verdict) {
                        BlockVerdict.SAFESEARCH_GOOGLE -> "forcesafesearch.google.com"
                        BlockVerdict.SAFESEARCH_BING -> "strict.bing.com"
                        else -> "safe.duckduckgo.com"
                    }
                    val safeIp = resolveSafeSearchIp(safeHost)
                    if (safeIp != null) {
                        val dnsResp = DnsPacketCodec.buildSafeSearchDnsPayload(query, safeIp)
                        writePacket(output, DnsPacketCodec.wrapUdpResponse(query, dnsResp))
                    } else {
                        forwardUpstream(query, activePreset(), null, output)
                    }
                }
                return
            }
            BlockVerdict.ALLOW -> {
                val preset = activePreset()
                val cacheKey = "${preset.id}|${query.domain}|${query.qType}|${query.qClass}"
                val cached = dnsCache.get(cacheKey, System.currentTimeMillis())
                if (cached != null) {
                    val resp = DnsPacketCodec.rewriteTxId(cached, query.dnsPayload)
                    writePacket(output, DnsPacketCodec.wrapUdpResponse(query, resp))
                    return
                }
                workerPool.execute { forwardUpstream(query, preset, cacheKey, output) }
            }
        }
    }

    private fun resolveSafeSearchIp(safeHost: String): ByteArray? {
        val now = System.currentTimeMillis()
        val cached = safeSearchIpCache[safeHost]
        if (cached != null && now < cached.expiresAtMs) {
            return cached.ipv4
        }

        val queryPayload = DnsPacketCodec.buildSimpleAQuery(safeHost)
        val resp = queryUpstreamBytes(queryPayload, activePreset()) ?: return null
        val ipv4 = DnsPacketCodec.extractFirstIpv4Answer(resp) ?: return null
        safeSearchIpCache[safeHost] = CachedIp(ipv4, now + 10L * 60L * 1000L)
        return ipv4
    }

    private fun forwardUpstream(
        query: DnsPacketCodec.ParsedDnsPacket,
        preset: DnsPreset,
        cacheKey: String?,
        output: FileOutputStream
    ) {
        val resp = queryUpstreamBytes(query.dnsPayload, preset) ?: return
        if (resp.size >= 12 &&
            resp[0] == query.dnsPayload[0] &&
            resp[1] == query.dnsPayload[1]
        ) {
            if (cacheKey != null) {
                val ttl = DnsPacketCodec.extractCacheableTtlSeconds(resp)
                if (ttl > 0) {
                    dnsCache.put(cacheKey, resp, ttl, System.currentTimeMillis())
                }
            }
            val wrapped = DnsPacketCodec.wrapUdpResponse(query, resp)
            writePacket(output, wrapped)
        }
    }

    private fun activePreset(): DnsPreset = prefs.effectiveDnsPreset()

    private fun queryUpstreamBytes(payload: ByteArray, preset: DnsPreset): ByteArray? {
        if (payload.size < 2) return null
        val servers = listOf(preset.primary, preset.secondary)
        for (ip in servers) {
            if (!running.get()) return null
            val resp = sendProtectedUdp(payload, ip)
            if (resp != null && resp.size >= 12 &&
                resp[0] == payload[0] && resp[1] == payload[1]
            ) {
                return resp
            }
        }
        return null
    }

    private fun sendProtectedUdp(payload: ByteArray, serverIp: String): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            if (!protect(socket)) {
                return null
            }
            socket.soTimeout = UPSTREAM_TIMEOUT_MS
            val addr = upstreamAddrCache.getOrPut(serverIp) { InetAddress.getByName(serverIp) }
            socket.send(DatagramPacket(payload, payload.size, addr, 53))
            val recvBuf = ByteArray(2048)
            val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
            socket.receive(recvPkt)
            recvBuf.copyOf(recvPkt.length)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun writePacket(output: FileOutputStream, pkt: ByteArray) {
        if (!running.get()) return
        synchronized(tunWriteLock) {
            runCatching {
                output.write(pkt)
                output.flush()
            }
        }
    }

    private fun recordThrottled(type: EventType, title: String, detail: String) {
        val key = "${type.name}:$detail"
        val now = System.currentTimeMillis()
        val prev = recentLogTimes[key] ?: 0L
        if (now - prev > 15_000L) {
            recentLogTimes[key] = now
            if (recentLogTimes.size > 300) {
                recentLogTimes.entries.removeIf { now - it.value > 60_000L }
            }
            workerPool.execute {
                eventLogs.record(type, title, detail)
            }
        }
    }

    private fun maybeUpdateNotification() {
        if (!running.get()) return
        if (powerManager?.isInteractive == false) return
        val now = System.currentTimeMillis()
        if (now - lastNotifUpdateMs > NOTIF_UPDATE_INTERVAL_MS) {
            lastNotifUpdateMs = now
            updateNotification()
        }
    }

    private fun updateNotification() {
        if (!running.get()) return
        val nm = getSystemService(android.app.NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification() = NotificationCompat.Builder(this, FocusGuardApp.CHANNEL_SHIELD)
        .setSmallIcon(R.drawable.ic_shield)
        .setContentTitle(getString(R.string.notif_shield_title))
        .setContentText(
            "Queries: ${prefs.totalQueriesCount}  •  Ads: ${prefs.adsBlockedCount}  •  Adult: ${prefs.adultBlockedCount}"
        )
        .setOngoing(true)
        .setSilent(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .build()

    private fun closeVpnInterfaceOnce() {
        synchronized(lifecycleLock) {
            runCatching { vpnInterface?.close() }
            vpnInterface = null
        }
    }

    private fun stopVpn() {
        val wasRunning = running.getAndSet(false)
        val hasFd = synchronized(lifecycleLock) { vpnInterface != null }
        if (!wasRunning && !hasFd) {
            stopSelf()
            return
        }
        isRunning = false
        prefs.flushCounters()
        eventLogs.flush()
        closeVpnInterfaceOnce()
        readerThread?.interrupt()
        readerThread = null
        sendStatusBroadcast()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun sendStatusBroadcast() {
        sendBroadcast(Intent(ACTION_STATUS_CHANGED).setPackage(packageName))
    }

    override fun onRevoke() {
        prefs.vpnDesired = false
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        running.set(false)
        isRunning = false
        activeInstance = null
        prefs.flushCounters()
        eventLogs.flush()
        dnsCache.clear()
        safeSearchIpCache.clear()
        closeVpnInterfaceOnce()
        workerPool.shutdownNow()
        sendStatusBroadcast()
        super.onDestroy()
    }

    private fun maskDomain(domain: String): String {
        val parts = domain.split('.')
        val main = parts.firstOrNull().orEmpty()
        val tld = if (parts.size > 1) parts.last() else ""
        val masked = if (main.length <= 2) "*".repeat(main.length) else main.take(2) + "****"
        return if (tld.isNotEmpty()) "$masked.$tld" else masked
    }

    companion object {
        private const val TAG = "FocusGuardVPN"
        private const val NOTIF_ID = 1001
        private const val VPN_ADDR_V4 = "10.111.222.2"
        private const val VIRTUAL_DNS_V4 = "10.111.222.1"
        private const val VPN_ADDR_V6 = "fd00:111:222::2"
        private const val VIRTUAL_DNS_V6 = "fd00:111:222::1"
        private const val UPSTREAM_TIMEOUT_MS = 1800
        private const val NOTIF_UPDATE_INTERVAL_MS = 10_000L

        const val ACTION_START = "com.focusguard.app.vpn.START"
        const val ACTION_STOP = "com.focusguard.app.vpn.STOP"
        const val ACTION_REFRESH = "com.focusguard.app.vpn.REFRESH"
        const val ACTION_STATUS_CHANGED = "com.focusguard.app.vpn.STATUS_CHANGED"

        @Volatile
        private var activeInstance: AdBlockVpnService? = null

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastError: String? = null
            private set

        fun trimMemory() {
            activeInstance?.let {
                it.dnsCache.clear()
                it.safeSearchIpCache.clear()
            }
        }
    }
}
