package com.focusguard.app.dns

import com.focusguard.app.core.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional, user-triggered HTTPS blocklist downloader.
 * Uses strict timeouts, HTTPS-only, size caps, and atomic file replacement.
 */
object BlocklistUpdater {

    // Well-known open-source hosts lists (user triggers fetch manually)
    const val DEFAULT_ADS_URL = "https://adaway.org/hosts.txt"
    const val DEFAULT_ADULT_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts"
    private const val MAX_BYTES = 12L * 1024L * 1024L // 12 MB safety cap
    private const val TIMEOUT_MS = 15_000

    data class UpdateResult(
        val adsAdded: Int,
        val adultAdded: Int,
        val error: String? = null
    )

    suspend fun updateLists(
        store: BlocklistStore,
        prefs: AppPrefs,
        adsUrl: String = DEFAULT_ADS_URL,
        adultUrl: String = DEFAULT_ADULT_URL
    ): UpdateResult = withContext(Dispatchers.IO) {
        val adsCount = runCatching { downloadAndSave(adsUrl, store.extraAdsFile()) }
            .getOrElse { return@withContext UpdateResult(0, 0, "Ad list update failed: ${it.message}") }

        val adultCount = runCatching { downloadAndSave(adultUrl, store.extraAdultFile()) }
            .getOrElse { return@withContext UpdateResult(adsCount, 0, "Adult list update failed: ${it.message}") }

        store.loadAll()
        prefs.lastListUpdateMs = System.currentTimeMillis()
        UpdateResult(adsCount, adultCount, null)
    }

    fun clearDownloadedLists(store: BlocklistStore, prefs: AppPrefs) {
        store.extraAdsFile().delete()
        store.extraAdultFile().delete()
        prefs.lastListUpdateMs = 0L
        store.loadAll()
    }

    private fun downloadAndSave(urlString: String, target: File): Int {
        val url = URL(urlString.trim())
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw IllegalArgumentException("Only HTTPS blocklist URLs are allowed")
        }

        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "FocusGuard/1.0 (Android)")
        }

        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }

            val parsed = HashSet<String>(4096)
            conn.inputStream.use { stream ->
                var totalRead = 0L
                val reader = stream.bufferedReader(Charsets.UTF_8)
                while (true) {
                    val line = reader.readLine() ?: break
                    totalRead += line.length + 1
                    if (totalRead > MAX_BYTES) {
                        throw IllegalStateException("Blocklist exceeded 12 MB safety limit")
                    }
                    val domain = BlocklistStore.parseHostsLine(line) ?: continue
                    if (domain != "localhost" && domain != "local") {
                        parsed.add(domain)
                    }
                }
            }

            if (parsed.isEmpty()) {
                throw IllegalStateException("No valid domains found")
            }

            tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (d in parsed) {
                    writer.write(d)
                    writer.newLine()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return parsed.size
        } finally {
            if (tmp.exists()) tmp.delete()
            conn.disconnect()
        }
    }
}
