package com.focusguard.app.alarm

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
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
        val fullScreenPi = PendingIntent.getActivity(
            context,
            6002,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, FocusGuardApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(label)
            .setContentText("Read the English paragraph aloud to stop the alarm")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(fullScreenPi)
            .setFullScreenIntent(fullScreenPi, true)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(2003, notif)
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
