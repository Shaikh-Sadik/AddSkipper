package com.focusguard.app.alarm

import java.util.Calendar

enum class ParagraphDifficulty(val id: String, val label: String) {
    SHORT("short", "Short"),
    MEDIUM("medium", "Medium"),
    LONG("long", "Long");

    companion object {
        fun fromId(id: String?): ParagraphDifficulty = values().firstOrNull { it.id == id } ?: MEDIUM
    }
}

data class AlarmItem(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val label: String,
    val enabled: Boolean,
    /** Bitmask for days of week: bit 0 = Sun, bit 1 = Mon, ..., bit 6 = Sat. 0 = one-shot. */
    val repeatDaysMask: Int,
    val difficulty: ParagraphDifficulty,
    val requiredAccuracyPct: Int
) {
    fun isRepeating(): Boolean = repeatDaysMask != 0

    fun hasDay(dayIndexSun0: Int): Boolean = (repeatDaysMask and (1 shl dayIndexSun0)) != 0

    fun formattedTime24(): String = String.format("%02d:%02d", hour, minute)

    fun formattedTime12(): Pair<String, String> {
        val amPm = if (hour < 12) "AM" else "PM"
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        return String.format("%d:%02d", h12, minute) to amPm
    }

    fun repeatSummary(): String {
        if (repeatDaysMask == 0) return "Once"
        if (repeatDaysMask == ALL_DAYS) return "Every day"
        if (repeatDaysMask == WEEKDAYS) return "Weekdays"
        if (repeatDaysMask == WEEKENDS) return "Weekends"
        val names = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        return (0..6).filter { hasDay(it) }.joinToString(", ") { names[it] }
    }

    fun nextTriggerTimeMs(nowMs: Long = System.currentTimeMillis()): Long {
        val now = Calendar.getInstance().apply { timeInMillis = nowMs }
        val candidate = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (repeatDaysMask == 0) {
            if (candidate.timeInMillis <= now.timeInMillis) {
                candidate.add(Calendar.DAY_OF_YEAR, 1)
            }
            return candidate.timeInMillis
        }

        for (offset in 0..7) {
            val check = (candidate.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
            }
            val dowSun0 = check.get(Calendar.DAY_OF_WEEK) - 1 // Calendar.SUNDAY == 1
            if (hasDay(dowSun0) && check.timeInMillis > now.timeInMillis) {
                return check.timeInMillis
            }
        }
        candidate.add(Calendar.DAY_OF_YEAR, 1)
        return candidate.timeInMillis
    }

    companion object {
        const val WEEKDAYS = (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 4) or (1 shl 5)
        const val WEEKENDS = (1 shl 0) or (1 shl 6)
        const val ALL_DAYS = 0x7F
    }
}
