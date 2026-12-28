package com.focusguard.app.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class EventType(val label: String) {
    AD("AD"),
    ADULT("ADULT"),
    LOCK("LOCK"),
    ALARM("ALARM")
}

data class GuardEvent(
    val timestampMs: Long,
    val type: EventType,
    val title: String,
    val detail: String
)

class EventLogStore(context: Context) {
    private val sp = context.getSharedPreferences("focusguard_events", Context.MODE_PRIVATE)
    private val lock = Any()
    private val cache = ArrayList<GuardEvent>(MAX_EVENTS)

    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        val raw = sp.getString(KEY_EVENTS, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val type = runCatching { EventType.valueOf(obj.getString("type")) }.getOrDefault(EventType.AD)
                    cache.add(
                        GuardEvent(
                            timestampMs = obj.getLong("ts"),
                            type = type,
                            title = obj.getString("title"),
                            detail = obj.getString("detail")
                        )
                    )
                }
            }
        }
        loaded = true
    }

    fun record(type: EventType, title: String, detail: String) {
        synchronized(lock) {
            ensureLoaded()
            cache.add(0, GuardEvent(System.currentTimeMillis(), type, title.take(80), detail.take(160)))
            if (cache.size > MAX_EVENTS) {
                cache.subList(MAX_EVENTS, cache.size).clear()
            }
            persistLocked()
        }
    }

    fun list(filter: EventType? = null): List<GuardEvent> = synchronized(lock) {
        ensureLoaded()
        if (filter == null) cache.toList() else cache.filter { it.type == filter }
    }

    fun clear() = synchronized(lock) {
        cache.clear()
        loaded = true
        sp.edit().remove(KEY_EVENTS).apply()
    }

    private fun persistLocked() {
        val arr = JSONArray()
        for (e in cache) {
            arr.put(
                JSONObject()
                    .put("ts", e.timestampMs)
                    .put("type", e.type.name)
                    .put("title", e.title)
                    .put("detail", e.detail)
            )
        }
        sp.edit().putString(KEY_EVENTS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_EVENTS = "events_json"
        private const val MAX_EVENTS = 250
    }
}
