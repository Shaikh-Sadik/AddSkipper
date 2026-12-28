package com.focusguard.app.guard

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.focusguard.app.core.AppPrefs
import com.focusguard.app.core.SystemSafety

/**
 * Optional Device Owner (MDM) controller for true OS-level enforcement:
 * - setApplicationHidden(pkg, true): literally removes a locked app's icon from Home/drawer/Recents
 *   and prevents opening it from anywhere until the 24-hour timer expires.
 * - setUninstallBlocked(ownPkg, true): OS-level uninstall block on FocusGuard itself.
 *
 * Activates automatically only when the user runs:
 *   adb shell dpm set-device-owner com.focusguard.app/.guard.GuardDeviceAdminReceiver
 *
 * Safety invariants:
 * - Never hides FocusGuard itself, critical system packages, launchers, keyboards, or banking/messaging apps.
 * - Tracks every package FocusGuard hid in AppPrefs so reconcileHiddenApps() automatically unhides
 *   expired apps on alarm wake-up, boot, app start, and lock list checks.
 * - clearDeviceOwnerSafely() always unhides all hidden apps and removes uninstall block before releasing DO.
 */
object DeviceOwnerHelper {

    const val ADB_COMMAND =
        "adb shell dpm set-device-owner com.focusguard.app/.guard.GuardDeviceAdminReceiver"

    fun adminComponent(context: Context): ComponentName =
        ComponentName(context, GuardDeviceAdminReceiver::class.java)

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return runCatching { dpm.isDeviceOwnerApp(context.packageName) }.getOrDefault(false)
    }

    /** Fast in-memory check (no DPM IPC) suitable for RecyclerView binding. */
    fun isPackageTrackedHidden(context: Context, pkg: String): Boolean =
        pkg in AppPrefs(context).hiddenPackagesSet

    fun isPackageHiddenByUs(context: Context, pkg: String): Boolean {
        val prefs = AppPrefs(context)
        if (pkg !in prefs.hiddenPackagesSet) return false
        if (!isDeviceOwner(context)) return false
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return runCatching { dpm.isApplicationHidden(adminComponent(context), pkg) }.getOrDefault(false)
    }

    fun hiddenAppsCount(context: Context): Int = AppPrefs(context).hiddenPackagesSet.size

    fun hideLockedApp(context: Context, pkg: String, lockedUntilMs: Long): Boolean {
        if (!isDeviceOwner(context)) return false
        if (SystemSafety.isCriticalSystemOrSelf(context, pkg)) return false
        if (SystemSafety.isPaymentOrMessagingApp(pkg)) return false

        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        val ok = runCatching {
            dpm.setApplicationHidden(adminComponent(context), pkg, true)
        }.getOrDefault(false)

        if (ok) {
            val prefs = AppPrefs(context)
            prefs.hiddenPackagesSet = prefs.hiddenPackagesSet + pkg
            scheduleAutoUnhide(context, pkg, lockedUntilMs)
        }
        return ok
    }

    fun unhideApp(context: Context, pkg: String): Boolean {
        val prefs = AppPrefs(context)
        val tracked = prefs.hiddenPackagesSet
        if (pkg !in tracked && !isDeviceOwner(context)) return false

        var unhidden = false
        if (isDeviceOwner(context)) {
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            if (dpm != null) {
                unhidden = runCatching {
                    dpm.setApplicationHidden(adminComponent(context), pkg, false)
                }.getOrDefault(false)
            }
        }
        if (unhidden || !isDeviceOwner(context)) {
            prefs.hiddenPackagesSet = tracked - pkg
            cancelAutoUnhide(context, pkg)
        }
        return unhidden
    }

    /**
     * Reconciles all packages FocusGuard hid against currently active 24-hour locks.
     * Any app whose lock expired (or all apps if forceUnhideAll = true) is immediately unhidden.
     */
    fun reconcileHiddenApps(
        context: Context,
        activeLockEntries: List<AppLockEntry>,
        forceUnhideAll: Boolean = false
    ) {
        val prefs = AppPrefs(context)
        val hidden = prefs.hiddenPackagesSet
        if (!isDeviceOwner(context)) {
            if (hidden.isNotEmpty()) prefs.hiddenPackagesSet = emptySet()
            return
        }

        val activeByPkg = activeLockEntries.associateBy { it.packageName }

        // Unhide any app we hid whose lock is gone or expired (or when releasing Device Owner)
        for (pkg in hidden.toList()) {
            if (forceUnhideAll || pkg !in activeByPkg) {
                unhideApp(context, pkg)
            }
        }

        // Ensure every active lock is hidden & has an exact unhide alarm scheduled
        if (!forceUnhideAll) {
            for (entry in activeLockEntries) {
                if (entry.packageName !in prefs.hiddenPackagesSet) {
                    hideLockedApp(context, entry.packageName, entry.lockedUntilMs)
                } else {
                    scheduleAutoUnhide(context, entry.packageName, entry.lockedUntilMs)
                }
            }
        }
    }

    fun isUninstallBlocked(context: Context): Boolean {
        if (!isDeviceOwner(context)) return false
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return runCatching {
            dpm.isUninstallBlocked(adminComponent(context), context.packageName)
        }.getOrDefault(false)
    }

    fun setUninstallBlocked(context: Context, blocked: Boolean): Boolean {
        if (!isDeviceOwner(context)) return false
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return runCatching {
            dpm.setUninstallBlocked(adminComponent(context), context.packageName, blocked)
            AppPrefs(context).osUninstallBlocked = blocked
            true
        }.getOrDefault(false)
    }

    /**
     * Safely unhides all apps, disables uninstall block, and relinquishes Device Owner
     * so the phone returns to normal without requiring a factory reset.
     */
    fun clearDeviceOwnerSafely(context: Context, activeLockEntries: List<AppLockEntry>): Boolean {
        if (!isDeviceOwner(context)) return false
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        reconcileHiddenApps(context, activeLockEntries, forceUnhideAll = true)
        runCatching { dpm.setUninstallBlocked(adminComponent(context), context.packageName, false) }
        AppPrefs(context).osUninstallBlocked = false
        return runCatching {
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(context.packageName)
            true
        }.getOrDefault(false)
    }

    private fun scheduleAutoUnhide(context: Context, pkg: String, triggerAtMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = unhidePendingIntent(context, pkg, create = true) ?: return
        val fireAt = triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 1000L)
        runCatching {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pi)
        }.onFailure {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pi)
        }
    }

    private fun cancelAutoUnhide(context: Context, pkg: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = unhidePendingIntent(context, pkg, create = false) ?: return
        am.cancel(pi)
        pi.cancel()
    }

    private fun unhidePendingIntent(context: Context, pkg: String, create: Boolean): PendingIntent? {
        val intent = Intent(context, UnlockAppReceiver::class.java).apply {
            action = UnlockAppReceiver.ACTION_RECONCILE_HIDDEN
            // Unique URI per package prevents PendingIntent hash-code collisions
            data = Uri.parse("focusguard://unhide/$pkg")
            putExtra(UnlockAppReceiver.EXTRA_PKG, pkg)
        }
        val requestCode = 70000 + (pkg.hashCode() and 0x7FFF)
        val flags = (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
            PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    /**
     * Pure helper for deciding whether a package can safely be hidden by Device Owner.
     */
    fun canHidePackage(pkg: String, ownPkg: String, isCriticalOrPayment: Boolean): Boolean {
        if (pkg.isBlank() || pkg == ownPkg) return false
        return !isCriticalOrPayment
    }
}
