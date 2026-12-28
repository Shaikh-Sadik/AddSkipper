package com.focusguard.app.dns

/**
 * Small, thread-safe, bounded LRU in-memory DNS response cache with per-entry TTL.
 * Eliminates repeated upstream UDP lookups, cellular/Wi-Fi radio wakeups, and thread churn.
 */
class DnsResponseCache(
    private val maxEntries: Int = 512
) {
    private data class Entry(val payload: ByteArray, val expiresAtMs: Long)

    private val lock = Any()
    private val map = LinkedHashMap<String, Entry>(64, 0.75f, true)

    fun get(key: String, nowMs: Long): ByteArray? = synchronized(lock) {
        val entry = map[key] ?: return null
        if (nowMs >= entry.expiresAtMs) {
            map.remove(key)
            return null
        }
        entry.payload
    }

    fun put(key: String, dnsPayload: ByteArray, ttlSeconds: Int, nowMs: Long) {
        if (ttlSeconds <= 0 || dnsPayload.size < 12) return
        val expiresAt = nowMs + ttlSeconds * 1000L
        val copy = dnsPayload.copyOf()
        synchronized(lock) {
            map[key] = Entry(copy, expiresAt)
            if (map.size > maxEntries) {
                val it = map.entries.iterator()
                while (it.hasNext() && map.size > maxEntries) {
                    val e = it.next()
                    if (nowMs >= e.value.expiresAtMs || map.size > maxEntries) {
                        it.remove()
                    }
                }
            }
        }
    }

    fun clear() = synchronized(lock) {
        map.clear()
    }

    fun size(): Int = synchronized(lock) { map.size }
}
