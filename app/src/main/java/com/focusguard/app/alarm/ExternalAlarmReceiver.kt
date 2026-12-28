package com.focusguard.app.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.core.EventType

/**
 * Fallback receiver for OEM Clock apps that still broadcast standard ALARM_ALERT intents.
 * Complements ClockAlarmListenerService on devices where Notification Access isn't granted yet.
 */
class ExternalAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val app = context.applicationContext as? FocusGuardApp ?: return
        if (!app.prefs.interceptClockAlarms) return
        if (AlarmDismissActivity.isShowing) return
        if (System.currentTimeMillis() - AlarmDismissActivity.lastDismissedAtMs < 20_000L) return

        val label = intent.getStringExtra("alarm_label")
            ?: intent.getStringExtra("android.intent.extra.alarm.MESSAGE")
            ?: "Clock Alarm"

        app.eventLogs.record(EventType.ALARM, "Clock alarm broadcast", label)

        val dismissIntent = Intent(context, AlarmDismissActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, AlarmScheduler.EXTERNAL_ALARM_ID)
            putExtra(AlarmScheduler.EXTRA_LABEL, label)
            putExtra(AlarmScheduler.EXTRA_DIFFICULTY, ParagraphDifficulty.MEDIUM.id)
            putExtra(AlarmScheduler.EXTRA_ACCURACY, 85)
        }
        runCatching { context.startActivity(dismissIntent) }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            "com.android.deskclock.ALARM_ALERT",
            "com.samsung.sec.android.clockpackage.alarm.ALARM_ALERT",
            "com.htc.android.worldclock.ALARM_ALERT",
            "com.sonyericsson.alarm.ALARM_ALERT",
            "com.oppo.alarmclock.ALARM_ALERT",
            "com.oneplus.deskclock.ALARM_ALERT"
        )
    }
}
