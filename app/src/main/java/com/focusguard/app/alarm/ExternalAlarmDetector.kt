package com.focusguard.app.alarm

/**
 * Pure Kotlin helper for recognizing real ringing alarms posted by phone Clock apps
 * (Google Clock, Samsung, OnePlus, OPPO, Realme, Vivo, Xiaomi, AOSP, etc.) while
 * ignoring upcoming-alarm reminders, snoozed notices, timers, and FocusGuard's own alarms.
 */
object ExternalAlarmDetector {

    private val IGNORE_PHRASES = listOf(
        "upcoming alarm",
        "alarm set",
        "next alarm",
        "snoozed until",
        "snoozed for",
        "alarm in ",
        "ringing in ",
        "missed alarm",
        "stopwatch",
        "lap "
    )

    private val DISMISS_KEYWORDS = listOf("dismiss", "stop", "turn off", "end alarm", "cancel", "off")

    fun isRingingAlarmNotification(
        pkg: String,
        ownPkg: String,
        isKnownClockPkg: Boolean,
        isAlarmCategory: Boolean,
        isOngoing: Boolean,
        channelId: String,
        title: String,
        text: String,
        hasDismissAction: Boolean
    ): Boolean {
        if (pkg.isBlank() || pkg == ownPkg) return false

        val ch = channelId.lowercase()
        val combined = "$title $text".lowercase().trim()

        // Never intercept upcoming/snoozed pre-alerts or missed-alarm summaries
        if (IGNORE_PHRASES.any { combined.contains(it) }) return false
        if (combined.contains("dismiss now") && !isOngoing) return false

        // Ignore countdown timers unless explicitly labeled as an alarm
        val looksLikeTimer = (ch.contains("timer") || combined.contains("timer")) &&
            !ch.contains("alarm") && !combined.contains("alarm")
        if (looksLikeTimer) return false

        if (!isKnownClockPkg && !isAlarmCategory) return false

        // Strong signals that the alarm is actively firing right now
        val channelSaysFiring = ch.contains("firing") || ch.contains("alarm_alert") ||
            ch.contains("ringing") || ch.contains("alarm_channel") || ch.contains("clock_alarm")
        val textSaysFiring = combined.contains("firing") || combined.contains("ringing")
        val alarmOngoing = isAlarmCategory && (isOngoing || hasDismissAction)
        val clockWithDismiss = isKnownClockPkg && hasDismissAction &&
            !combined.contains("dismiss now")
        val clockOngoingAlarm = isKnownClockPkg && isOngoing &&
            (isAlarmCategory || ch.contains("alarm") || ch.contains("alert") || combined.contains("alarm"))

        return alarmOngoing || clockWithDismiss || clockOngoingAlarm ||
            (isKnownClockPkg && (channelSaysFiring || textSaysFiring))
    }

    /**
     * Picks the action button index that stops/dismisses the Clock alarm (never "Snooze").
     */
    fun findDismissActionIndex(actionTitles: List<String>): Int? {
        for ((index, rawTitle) in actionTitles.withIndex()) {
            val t = rawTitle.trim().lowercase()
            if (t.isEmpty() || t.contains("snooze") || t.contains("later") || t.contains("+")) continue
            if (t == "off" || DISMISS_KEYWORDS.any { it != "off" && (t == it || t.contains(it)) }) {
                return index
            }
        }
        return null
    }

    fun pickAlarmLabel(title: String, text: String): String {
        val cleanTitle = title.trim()
        val cleanText = text.trim()
        return when {
            cleanTitle.isNotEmpty() &&
                !cleanTitle.equals("alarm", ignoreCase = true) &&
                !cleanTitle.equals("clock", ignoreCase = true) -> cleanTitle.take(60)
            cleanText.isNotEmpty() -> cleanText.take(60)
            else -> "Clock Alarm"
        }
    }
}
