package com.focusguard.app.alarm

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R

/**
 * Keeps alarm audio (USAGE_ALARM), vibration, and full-screen lock-screen wake active
 * until the user finishes reading the random English paragraph out loud.
 * Supports temporary volume ducking while SpeechRecognizer captures audio.
 */
class AlarmRingingService : Service() {

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val restoreVolumeTask = Runnable { setPlayerVolume(1.0f) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRinging()
                return START_NOT_STICKY
            }
            ACTION_DUCK -> {
                // Temporarily lower alarm audio so SpeechRecognizer can clearly hear your voice
                setPlayerVolume(0.12f)
                handler.removeCallbacks(restoreVolumeTask)
                handler.postDelayed(restoreVolumeTask, 15_000L)
                return START_STICKY
            }
            ACTION_RESTORE_VOLUME -> {
                handler.removeCallbacks(restoreVolumeTask)
                setPlayerVolume(1.0f)
                return START_STICKY
            }
            else -> {
                val alarmId = intent?.getIntExtra(AlarmScheduler.EXTRA_ALARM_ID, -1) ?: -1
                val label = intent?.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "Wake up"
                val diffId = intent?.getStringExtra(AlarmScheduler.EXTRA_DIFFICULTY)
                    ?: ParagraphDifficulty.MEDIUM.id
                val accuracy = intent?.getIntExtra(AlarmScheduler.EXTRA_ACCURACY, 85) ?: 85

                startRinging(alarmId, label, diffId, accuracy)
                return START_STICKY
            }
        }
    }

    private fun startRinging(alarmId: Int, label: String, diffId: String, accuracy: Int) {
        val dismissIntent = Intent(this, AlarmDismissActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmScheduler.EXTRA_LABEL, label)
            putExtra(AlarmScheduler.EXTRA_DIFFICULTY, diffId)
            putExtra(AlarmScheduler.EXTRA_ACCURACY, accuracy)
        }
        val fullScreenPi = PendingIntent.getActivity(
            this,
            5000 + alarmId.coerceAtLeast(0),
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, FocusGuardApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(label)
            .setContentText("Read the English paragraph aloud to turn off")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(fullScreenPi)
            .setFullScreenIntent(fullScreenPi, true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }

        acquireWakeLock()
        startAlarmAudio()
        startVibration()
        isRinging = true

        runCatching { startActivity(dismissIntent) }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FocusGuard:AlarmWakeLock").apply {
            acquire(15 * 60 * 1000L) // 15 min safety cap
        }
    }

    private fun startAlarmAudio() {
        if (player?.isPlaying == true) return
        val candidates = listOfNotNull(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ).distinct()

        for (uri in candidates) {
            val started = runCatching {
                player?.release()
                player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(this@AlarmRingingService, uri)
                    isLooping = true
                    setVolume(1.0f, 1.0f)
                    prepare()
                    start()
                }
            }.isSuccess
            if (started) return
            runCatching { player?.release() }
            player = null
        }
    }

    private fun startVibration() {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        } ?: return

        vibrator = vib
        if (vib.hasVibrator()) {
            val pattern = longArrayOf(0, 600, 400, 600, 400)
            vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }
    }

    private fun setPlayerVolume(vol: Float) {
        runCatching { player?.setVolume(vol, vol) }
    }

    private fun stopRinging() {
        handler.removeCallbacks(restoreVolumeTask)
        isRinging = false
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopRinging()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 2001
        const val ACTION_RING = "com.focusguard.app.alarm.RING"
        const val ACTION_STOP = "com.focusguard.app.alarm.STOP"
        const val ACTION_DUCK = "com.focusguard.app.alarm.DUCK"
        const val ACTION_RESTORE_VOLUME = "com.focusguard.app.alarm.RESTORE_VOL"

        @Volatile
        var isRinging: Boolean = false
            private set
    }
}
