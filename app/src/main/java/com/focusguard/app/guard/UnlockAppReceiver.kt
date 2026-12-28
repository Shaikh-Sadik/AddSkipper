package com.focusguard.app.guard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.core.EventType

/**
 * Fires automatically when a 24-hour lock expires so apps hidden via Device Owner
 * reappear on the Home screen / app drawer right on time.
 */
class UnlockAppReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RECONCILE_HIDDEN) return
        val app = context.applicationContext as? FocusGuardApp ?: return
        val active = app.appLockManager.getActiveLocks()
        DeviceOwnerHelper.reconcileHiddenApps(context, active)

        val pkg = intent.getStringExtra(EXTRA_PKG)
        if (!pkg.isNullOrBlank() && active.none { it.packageName == pkg }) {
            app.eventLogs.record(EventType.LOCK, "24h lock expired", "$pkg restored")
        }
    }

    companion object {
        const val ACTION_RECONCILE_HIDDEN = "com.focusguard.app.guard.RECONCILE_HIDDEN"
        const val EXTRA_PKG = "extra_pkg"
    }
}
