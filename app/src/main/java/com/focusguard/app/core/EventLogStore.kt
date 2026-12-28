package com.focusguard.app.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    private val flushScheduled = AtomicBoolean(false)
    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "fg-log-writer").apply { isDaemon = true }
    }

    @Volatile
    private var loaded = false

    @Volatile
    private var dirty = false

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
            dirty = true
        }
        scheduleFlush()
    }

    fun list(filter: EventType? = null): List<GuardEvent> = synchronized(lock) {
        ensureLoaded()
        if (filter == null) cache.toList() else cache.filter { it.type == filter }
    }

    fun clear() = synchronized(lock) {
        cache.clear()
        loaded = true
        dirty = false
        sp.edit().remove(KEY_EVENTS).apply()
    }

    fun flush() {
        val snapshot: List<GuardEvent>? = synchronized(lock) {
            if (!dirty) return@synchronized null
            dirty = false
            cache.toList()
        }
        if (snapshot != null) {
            persistSnapshot(snapshot)
        }
    }

    private fun scheduleFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            runCatching {
                writer.schedule({
                    flushScheduled.set(false)
                    flush()
                }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS)
            }.onFailure {
                flushScheduled.set(false)
            }
        }
    }

    private fun persistSnapshot(snapshot: List<GuardEvent>) {
        val arr = JSONArray()
        for (e in snapshot) {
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
        private const val FLUSH_DELAY_MS = 10_000L
    }
}
