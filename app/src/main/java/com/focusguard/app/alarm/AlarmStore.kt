package com.focusguard.app.alarm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class AlarmStore(context: Context) {
    private val sp = context.getSharedPreferences("focusguard_alarms", Context.MODE_PRIVATE)

    fun list(): List<AlarmItem> {
        val raw = sp.getString(KEY_ALARMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AlarmItem(
                    id = o.getInt("id"),
                    hour = o.getInt("hour"),
                    minute = o.getInt("minute"),
                    label = o.optString("label", "Wake up"),
                    enabled = o.optBoolean("enabled", true),
                    repeatDaysMask = o.optInt("days", 0),
                    difficulty = ParagraphDifficulty.fromId(o.optString("diff")),
                    requiredAccuracyPct = o.optInt("acc", 85).coerceIn(60, 100)
                )
            }.sortedWith(compareBy({ it.hour }, { it.minute }))
        }.getOrDefault(emptyList())
    }

    fun get(id: Int): AlarmItem? = list().firstOrNull { it.id == id }

    fun save(item: AlarmItem): AlarmItem {
        val current = list().toMutableList()
        val finalItem = if (item.id <= 0) {
            val nextId = (current.maxOfOrNull { it.id } ?: 0) + 1
            item.copy(id = nextId)
        } else {
            item
        }
        val idx = current.indexOfFirst { it.id == finalItem.id }
        if (idx >= 0) current[idx] = finalItem else current.add(finalItem)
        persist(current)
        return finalItem
    }

    fun delete(id: Int) {
        persist(list().filterNot { it.id == id })
    }

    private fun persist(items: List<AlarmItem>) {
        val arr = JSONArray()
        for (a in items) {
            arr.put(
                JSONObject()
                    .put("id", a.id)
                    .put("hour", a.hour)
                    .put("minute", a.minute)
                    .put("label", a.label)
                    .put("enabled", a.enabled)
                    .put("days", a.repeatDaysMask)
                    .put("diff", a.difficulty.id)
                    .put("acc", a.requiredAccuracyPct)
            )
        }
        sp.edit().putString(KEY_ALARMS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_ALARMS = "alarms_json"
    }
}
