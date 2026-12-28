package com.focusguard.app.alarm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.core.EventType
import com.focusguard.app.core.SystemSafety

/**
 * Detects ringing alarms posted by the phone's built-in Clock app (Google Clock, Samsung Clock,
 * OnePlus, OPPO, Realme, Xiaomi, Vivo, AOSP, etc.) and launches the voice-to-dismiss challenge.
 *
 * Handoff behavior:
 * - If the Clock notification exposes a Dismiss/Stop action, triggers it cleanly and takes over
 *   with FocusGuard's own AlarmRingingService (single audio stream, ducks while you read aloud).
 * - Otherwise avoids double audio while the Clock app rings, and if the user dismisses/snoozes
 *   the Clock app without finishing the paragraph, immediately starts AlarmRingingService.
 */
class ClockAlarmListenerService : NotificationListenerService() {

    private var lastTriggerMs = 0L
    private var lastTriggerKey = ""

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as FocusGuardApp
        if (!app.prefs.interceptClockAlarms) return

        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val n = sbn.notification ?: return
        val isKnownClock = SystemSafety.isClockApp(pkg)
        val isAlarmCategory = n.category == Notification.CATEGORY_ALARM
        // Fast path: ignore non-Clock, non-alarm notifications without touching extras or actions
        if (!isKnownClock && !isAlarmCategory) return

        val extras = n.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val actions = n.actions?.map { it.title?.toString().orEmpty() } ?: emptyList()
        val dismissIdx = ExternalAlarmDetector.findDismissActionIndex(actions)

        val isFiring = ExternalAlarmDetector.isRingingAlarmNotification(
            pkg = pkg,
            ownPkg = packageName,
            isKnownClockPkg = isKnownClock,
            isAlarmCategory = isAlarmCategory,
            isOngoing = sbn.isOngoing || (n.flags and Notification.FLAG_ONGOING_EVENT) != 0,
            channelId = n.channelId.orEmpty(),
            title = title,
            text = text,
            hasDismissAction = dismissIdx != null
        )
        if (!isFiring) return

        val label = ExternalAlarmDetector.pickAlarmLabel(title, text)
        // If ExternalAlarmReceiver already opened the voice challenge, still track the Clock
        // notification key so dismissing/snoozing the Clock app triggers audio takeover.
        if (AlarmDismissActivity.isShowing) {
            if (app.prefs.pendingClockTakeoverKey == null && !AlarmRingingService.isRinging) {
                app.prefs.pendingClockTakeoverKey = sbn.key
                app.prefs.pendingClockTakeoverLabel = label
            }
            return
        }

        val now = System.currentTimeMillis()
        // Avoid re-triggering right after the user completed the voice challenge
        if (now - AlarmDismissActivity.lastDismissedAtMs < POST_DISMISS_COOLDOWN_MS) return
        if (sbn.key == lastTriggerKey && now - lastTriggerMs < TRIGGER_COOLDOWN_MS) return
        lastTriggerKey = sbn.key
        lastTriggerMs = now

        val clockName = SystemSafety.getAppLabel(this, pkg)
        app.eventLogs.record(EventType.ALARM, "Clock alarm detected", "$clockName • $label")

        // Try clean single-audio handoff if Clock notification provides a Dismiss/Stop button
        val dismissedClock = if (dismissIdx != null) {
            runCatching {
                n.actions[dismissIdx].actionIntent?.send()
                true
            }.getOrDefault(false)
        } else {
            false
        }

        if (dismissedClock) {
            app.prefs.pendingClockTakeoverKey = null
            startVoiceAlarmService(label)
        } else {
            app.prefs.pendingClockTakeoverKey = sbn.key
            app.prefs.pendingClockTakeoverLabel = label
            launchVoiceChallengeOnly(label)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as FocusGuardApp
        val pendingKey = app.prefs.pendingClockTakeoverKey ?: return
        if (sbn.key != pendingKey) return
        val pendingLabel = app.prefs.pendingClockTakeoverLabel
        app.prefs.pendingClockTakeoverKey = null

        if (!app.prefs.interceptClockAlarms) return

        val now = System.currentTimeMillis()
        // If user dismissed/snoozed Clock app without finishing the paragraph, take over audio
        if (now - AlarmDismissActivity.lastDismissedAtMs > POST_DISMISS_COOLDOWN_MS) {
            startVoiceAlarmService(pendingLabel)
        }
    }

    private fun startVoiceAlarmService(label: String) {
        val svcIntent = Intent(this, AlarmRingingService::class.java).apply {
            action = AlarmRingingService.ACTION_RING
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, AlarmScheduler.EXTERNAL_ALARM_ID)
            putExtra(AlarmScheduler.EXTRA_LABEL, label)
            putExtra(AlarmScheduler.EXTRA_DIFFICULTY, ParagraphDifficulty.MEDIUM.id)
            putExtra(AlarmScheduler.EXTRA_ACCURACY, 85)
        }
        runCatching { ContextCompat.startForegroundService(this, svcIntent) }
    }

    private fun launchVoiceChallengeOnly(label: String) {
        val dismissIntent = Intent(this, AlarmDismissActivity::class.java).apply {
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
        // Use a full-screen intent notification so Android 10-14 never blocks background launch
        val fullScreenPi = PendingIntent.getActivity(
            this,
            6001,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, FocusGuardApp.CHANNEL_ALARM)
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
        getSystemService(NotificationManager::class.java)?.notify(EXTERNAL_NOTIF_ID, notif)
        runCatching { startActivity(dismissIntent) }
    }

    companion object {
        const val EXTERNAL_NOTIF_ID = 2002
        private const val TRIGGER_COOLDOWN_MS = 30_000L
        private const val POST_DISMISS_COOLDOWN_MS = 20_000L
    }
}
