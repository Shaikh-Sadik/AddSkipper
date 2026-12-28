package com.focusguard.app.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.focusguard.app.alarm.AlarmScheduler
import com.focusguard.app.dns.AdBlockVpnService
import com.focusguard.app.guard.AppLockManager
import com.focusguard.app.guard.DeviceOwnerHelper

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            AlarmScheduler.rescheduleAllEnabled(context)
            DeviceOwnerHelper.reconcileHiddenApps(context, AppLockManager(context).getActiveLocks())

            val prefs = AppPrefs(context)
            if (prefs.vpnDesired && VpnService.prepare(context) == null) {
                val startIntent = Intent(context, AdBlockVpnService::class.java).apply {
                    this.action = AdBlockVpnService.ACTION_START
                }
                runCatching { ContextCompat.startForegroundService(context, startIntent) }
            }
        }
    }
}
