package com.focusguard.app.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE_ALARM) return

        val alarmId = intent.getIntExtra(AlarmScheduler.EXTRA_ALARM_ID, -1)
        val label = intent.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "Wake up"
        val diffId = intent.getStringExtra(AlarmScheduler.EXTRA_DIFFICULTY) ?: ParagraphDifficulty.MEDIUM.id
        val accuracy = intent.getIntExtra(AlarmScheduler.EXTRA_ACCURACY, 85)

        // Update repeating/one-shot schedule immediately
        if (alarmId > 0 && alarmId != AlarmScheduler.TEST_ALARM_ID && alarmId != AlarmScheduler.EXTERNAL_ALARM_ID) {
            val store = AlarmStore(context)
            val saved = store.get(alarmId)
            if (saved != null) {
                if (saved.isRepeating()) {
                    AlarmScheduler.schedule(context, saved)
                } else {
                    store.save(saved.copy(enabled = false))
                }
            }
        }

        val svcIntent = Intent(context, AlarmRingingService::class.java).apply {
            action = AlarmRingingService.ACTION_RING
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmScheduler.EXTRA_LABEL, label)
            putExtra(AlarmScheduler.EXTRA_DIFFICULTY, diffId)
            putExtra(AlarmScheduler.EXTRA_ACCURACY, accuracy)
        }
        runCatching { ContextCompat.startForegroundService(context, svcIntent) }
    }

    companion object {
        const val ACTION_FIRE_ALARM = "com.focusguard.app.alarm.FIRE"
    }
}
