package com.focusguard.app.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.focusguard.app.ui.MainActivity

object AlarmScheduler {

    const val TEST_ALARM_ID = 99999
    const val EXTERNAL_ALARM_ID = 99998

    fun schedule(context: Context, alarm: AlarmItem): Long? {
        if (!alarm.enabled) {
            cancel(context, alarm.id)
            return null
        }
        val triggerMs = alarm.nextTriggerTimeMs()
        scheduleAt(context, alarm.id, triggerMs, alarm.label, alarm.difficulty, alarm.requiredAccuracyPct)
        return triggerMs
    }

    fun scheduleTestInSeconds(context: Context, seconds: Int = 5) {
        val triggerMs = System.currentTimeMillis() + seconds * 1000L
        scheduleAt(
            context = context,
            alarmId = TEST_ALARM_ID,
            triggerMs = triggerMs,
            label = "Test Alarm",
            difficulty = ParagraphDifficulty.SHORT,
            requiredAccuracyPct = 80
        )
    }

    private fun scheduleAt(
        context: Context,
        alarmId: Int,
        triggerMs: Long,
        label: String,
        difficulty: ParagraphDifficulty,
        requiredAccuracyPct: Int
    ) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return

        val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_FIRE_ALARM
            putExtra(EXTRA_ALARM_ID, alarmId)
            putExtra(EXTRA_LABEL, label)
            putExtra(EXTRA_DIFFICULTY, difficulty.id)
            putExtra(EXTRA_ACCURACY, requiredAccuracyPct)
        }
        val firePi = PendingIntent.getBroadcast(
            context,
            alarmId,
            fireIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val showIntent = PendingIntent.getActivity(
            context,
            alarmId + 10000,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        runCatching {
            val info = AlarmManager.AlarmClockInfo(triggerMs, showIntent)
            am.setAlarmClock(info, firePi)
        }.onFailure {
            // Safe fallback if exact alarm permission was revoked on Android 12
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, firePi)
        }
    }

    fun cancel(context: Context, alarmId: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_FIRE_ALARM
        }
        val pi = PendingIntent.getBroadcast(
            context,
            alarmId,
            fireIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    fun rescheduleAllEnabled(context: Context) {
        val store = AlarmStore(context)
        for (alarm in store.list()) {
            if (alarm.enabled) schedule(context, alarm)
        }
    }

    const val EXTRA_ALARM_ID = "alarm_id"
    const val EXTRA_LABEL = "alarm_label"
    const val EXTRA_DIFFICULTY = "alarm_diff"
    const val EXTRA_ACCURACY = "alarm_acc"
}
