package com.focusguard.app.guard

/**
 * Pure Kotlin checks for:
 * 1. Detecting attempts to uninstall / force-stop / disable FocusGuard in Android Settings
 *    while an active 24-hour lock is running.
 * 2. Matching a tapped Home-screen launcher icon against actively locked apps so the
 *    lock overlay fires before the app opens.
 */
object TamperGuardDetector {

    private val DESTRUCTIVE_WORDS = listOf(
        "uninstall",
        "force stop",
        "deactivate",
        "clear storage",
        "clear data",
        "clear all data",
        "use focusguard",
        "turn off focusguard",
        "stop focusguard",
        "delete app",
        "remove app",
        "disable app",
        "disable focusguard"
    )

    private val SAFE_PACKAGES = setOf(
        "com.android.settings",
        "com.google.android.settings",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.lool",
        "com.samsung.android.packageinstaller",
        "com.samsung.android.app.settings",
        "com.miui.securitycenter",
        "com.miui.packageinstaller",
        "com.miui.global.packageinstaller",
        "com.coloros.safecenter",
        "com.coloros.appdetail",
        "com.oplus.safecenter",
        "com.oplus.appdetail",
        "com.oneplus.security",
        "com.vivo.permissionmanager",
        "com.huawei.systemmanager"
    )

    fun isSettingsOrInstallerPackage(pkg: String): Boolean {
        if (pkg in SAFE_PACKAGES) return true
        val lower = pkg.lowercase()
        return lower.contains("packageinstaller") ||
            lower.contains(".settings") ||
            lower.contains("appdetail") ||
            lower.contains("securitycenter") ||
            lower.contains("safecenter")
    }

    /**
     * Returns true only when BOTH FocusGuard itself AND a destructive action label
     * (uninstall, force stop, deactivate admin, disable accessibility, clear data) are visible.
     * Leaves all other apps' Settings screens and normal Settings menus untouched.
     */
    fun isTamperingWithSelf(
        pkg: String,
        ownPkg: String,
        appName: String,
        visibleTexts: List<String>,
        isKnownInstallerDialog: Boolean = false
    ): Boolean {
        if (!isSettingsOrInstallerPackage(pkg) || visibleTexts.isEmpty()) return false
        val nameLower = appName.lowercase()
        val pkgLower = ownPkg.lowercase()

        var mentionsSelf = false
        var hasDestructiveControl = false

        for (raw in visibleTexts) {
            val t = raw.trim().lowercase()
            if (t.isEmpty()) continue
            if (!mentionsSelf && (t.contains(nameLower) || t.contains(pkgLower))) {
                mentionsSelf = true
            }
            if (!hasDestructiveControl && DESTRUCTIVE_WORDS.any { t.contains(it) }) {
                hasDestructiveControl = true
            }
            if (isKnownInstallerDialog && t.contains("uninstall") && mentionsSelf) return true
            if (mentionsSelf && hasDestructiveControl) return true
        }
        return false
    }

    /**
     * Matches tapped home-screen / app-drawer icon labels against actively locked apps.
     */
    fun findMatchingLockedApp(
        clickedTexts: List<String>,
        activeLocks: List<AppLockEntry>
    ): AppLockEntry? {
        if (clickedTexts.isEmpty() || activeLocks.isEmpty()) return null
        for (raw in clickedTexts) {
            val label = raw.trim()
            if (label.isEmpty()) continue
            val match = activeLocks.firstOrNull { entry ->
                entry.appLabel.equals(label, ignoreCase = true)
            }
            if (match != null) return match
        }
        return null
    }
}
