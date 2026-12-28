package com.focusguard.app.guard

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.focusguard.app.core.SystemSafety
import org.json.JSONArray
import org.json.JSONObject

data class AppLockEntry(
    val packageName: String,
    val appLabel: String,
    val reason: String,
    val triggeredAtMs: Long,
    val lockedUntilMs: Long,
    val bootCountAtLock: Int,
    val elapsedAtLockMs: Long
) {
    /**
     * Returns remaining milliseconds using both wall-clock and monotonic elapsedRealtime
     * (within the same boot session) so pushing the phone clock forward cannot bypass the 24h lock.
     */
    fun remainingMs(nowWallMs: Long, nowElapsedMs: Long, currentBootCount: Int): Long {
        val wallRemaining = lockedUntilMs - nowWallMs
        val durationMs = lockedUntilMs - triggeredAtMs
        if (currentBootCount >= 0 && currentBootCount == bootCountAtLock && nowElapsedMs >= elapsedAtLockMs) {
            val monotonicRemaining = durationMs - (nowElapsedMs - elapsedAtLockMs)
            return maxOf(wallRemaining, monotonicRemaining).coerceAtLeast(0L)
        }
        return wallRemaining.coerceAtLeast(0L)
    }
}

class AppLockManager(private val context: Context) {
    private val sp = context.getSharedPreferences("focusguard_locks", Context.MODE_PRIVATE)
    private val lock = Any()
    private val locks = LinkedHashMap<String, AppLockEntry>()

    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        val raw = sp.getString(KEY_LOCKS, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val entry = AppLockEntry(
                        packageName = o.getString("pkg"),
                        appLabel = o.getString("label"),
                        reason = o.getString("reason"),
                        triggeredAtMs = o.getLong("triggeredAt"),
                        lockedUntilMs = o.getLong("lockedUntil"),
                        bootCountAtLock = o.optInt("bootCount", -1),
                        elapsedAtLockMs = o.optLong("elapsedAt", 0L)
                    )
                    locks[entry.packageName] = entry
                }
            }
        }
        loaded = true
    }

    fun lockFor24Hours(packageName: String, reason: String): AppLockEntry? =
        lockForDuration(packageName, LOCK_DURATION_MS, reason)

    fun lockForDuration(packageName: String, durationMs: Long, reason: String): AppLockEntry? {
        if (SystemSafety.isCriticalSystemOrSelf(context, packageName)) return null
        val safeDuration = durationMs.coerceAtLeast(10_000L)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = currentBootCount()
        val label = SystemSafety.getAppLabel(context, packageName)

        val entry = AppLockEntry(
            packageName = packageName,
            appLabel = label,
            reason = reason,
            triggeredAtMs = nowWall,
            lockedUntilMs = nowWall + safeDuration,
            bootCountAtLock = bootCount,
            elapsedAtLockMs = nowElapsed
        )

        synchronized(lock) {
            ensureLoaded()
            locks[packageName] = entry
            persistLocked()
        }
        // If Device Owner mode is active, literally hide the app icon from Home/drawer/Recents
        DeviceOwnerHelper.hideLockedApp(context, packageName, entry.lockedUntilMs)
        return entry
    }

    fun getActiveLock(packageName: String): AppLockEntry? {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = currentBootCount()
        var expired = false

        val result = synchronized(lock) {
            ensureLoaded()
            val entry = locks[packageName] ?: return null
            if (entry.remainingMs(nowWall, nowElapsed, bootCount) > 0L) {
                entry
            } else {
                locks.remove(packageName)
                persistLocked()
                expired = true
                null
            }
        }
        if (expired) {
            DeviceOwnerHelper.unhideApp(context, packageName)
        }
        return result
    }

    fun hasActiveLocks(): Boolean {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = currentBootCount()
        synchronized(lock) {
            ensureLoaded()
            if (locks.isEmpty()) return false
            for (entry in locks.values) {
                if (entry.remainingMs(nowWall, nowElapsed, bootCount) > 0L) return true
            }
            return false
        }
    }

    fun getActiveLocks(): List<AppLockEntry> {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = currentBootCount()
        var dirty = false
        val expiredPkgs = ArrayList<String>()

        val result = synchronized(lock) {
            ensureLoaded()
            val it = locks.entries.iterator()
            val active = ArrayList<AppLockEntry>()
            while (it.hasNext()) {
                val entry = it.next().value
                if (entry.remainingMs(nowWall, nowElapsed, bootCount) > 0L) {
                    active.add(entry)
                } else {
                    expiredPkgs.add(entry.packageName)
                    it.remove()
                    dirty = true
                }
            }
            if (dirty) persistLocked()
            active.sortedByDescending { it.remainingMs(nowWall, nowElapsed, bootCount) }
        }
        for (pkg in expiredPkgs) {
            DeviceOwnerHelper.unhideApp(context, pkg)
        }
        return result
    }

    fun remainingMs(entry: AppLockEntry): Long =
        entry.remainingMs(System.currentTimeMillis(), SystemClock.elapsedRealtime(), currentBootCount())

    fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    private fun persistLocked() {
        val arr = JSONArray()
        for (e in locks.values) {
            arr.put(
                JSONObject()
                    .put("pkg", e.packageName)
                    .put("label", e.appLabel)
                    .put("reason", e.reason)
                    .put("triggeredAt", e.triggeredAtMs)
                    .put("lockedUntil", e.lockedUntilMs)
                    .put("bootCount", e.bootCountAtLock)
                    .put("elapsedAt", e.elapsedAtLockMs)
            )
        }
        sp.edit().putString(KEY_LOCKS, arr.toString()).apply()
    }

    companion object {
        const val LOCK_DURATION_MS = 24L * 60L * 60L * 1000L // 24 hours
        private const val KEY_LOCKS = "active_locks_json"

        fun formatCountdown(ms: Long): String {
            val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSeconds / 3600L
            val m = (totalSeconds % 3600L) / 60L
            val s = totalSeconds % 60L
            return String.format("%02d:%02d:%02d", h, m, s)
        }
    }
}
