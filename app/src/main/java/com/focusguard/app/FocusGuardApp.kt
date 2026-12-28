package com.focusguard.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.focusguard.app.alarm.AlarmScheduler
import com.focusguard.app.core.AppPrefs
import com.focusguard.app.core.EventLogStore
import com.focusguard.app.dns.AdBlockVpnService
import com.focusguard.app.dns.BlocklistStore
import com.focusguard.app.guard.AppLockManager
import com.focusguard.app.guard.DeviceOwnerHelper

class FocusGuardApp : Application() {

    lateinit var prefs: AppPrefs
        private set
    lateinit var eventLogs: EventLogStore
        private set
    lateinit var blocklist: BlocklistStore
        private set
    lateinit var appLockManager: AppLockManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        eventLogs = EventLogStore(this)
        blocklist = BlocklistStore(this)
        appLockManager = AppLockManager(this)
        createNotificationChannels()
        AlarmScheduler.rescheduleAllEnabled(this)
        Thread({
            runCatching { blocklist.loadAll() }
            runCatching { DeviceOwnerHelper.reconcileHiddenApps(this, appLockManager.getActiveLocks()) }
        }, "fg-startup-init").apply {
            isDaemon = true
            start()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            AdBlockVpnService.trimMemory()
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return

        val vpnChannel = NotificationChannel(
            CHANNEL_SHIELD,
            getString(R.string.channel_shield_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_shield_desc)
            setShowBadge(false)
        }

        val lockChannel = NotificationChannel(
            CHANNEL_LOCKS,
            getString(R.string.channel_locks_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_locks_desc)
        }

        val alarmChannel = NotificationChannel(
            CHANNEL_ALARM,
            getString(R.string.channel_alarm_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_alarm_desc)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setSound(null, null) // Audio handled by AlarmRingingService with USAGE_ALARM
            enableVibration(false)
        }

        nm.createNotificationChannels(listOf(vpnChannel, lockChannel, alarmChannel))
    }

    companion object {
        const val CHANNEL_SHIELD = "fg_shield_vpn"
        const val CHANNEL_LOCKS = "fg_app_locks"
        const val CHANNEL_ALARM = "fg_voice_alarm"

        @Volatile
        lateinit var instance: FocusGuardApp
            private set
    }
}
