package com.focusguard.app.core

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlarmManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import com.focusguard.app.guard.GuardAccessibilityService
import com.focusguard.app.guard.GuardDeviceAdminReceiver

object SystemSafety {

    private val ALWAYS_SAFE_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.android.incallui",
        "com.android.contacts",
        "com.google.android.contacts",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.vending",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.sec.android.app.clockpackage",
        "com.oneplus.deskclock",
        "com.coloros.alarmclock",
        "com.oplus.alarmclock",
        "com.android.BBKClock",
        "com.miui.clock",
        "com.android.deskclock.miui",
        "com.huawei.deskclock",
        "com.hihonor.deskclock",
        "com.asus.deskclock",
        // Banking, UPI, payments, SMS & email — never lock user out of essentials
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.sbi.lotusintouch",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.thoughtcrime.securesms"
    )

    private val NON_SCAN_MESSAGING_HINTS = listOf(
        ".messaging", ".mms", ".dialer", ".bank", "upi", "paytm", "phonepe", "paisa"
    )

    fun isPaymentOrMessagingApp(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return pkg in ALWAYS_SAFE_PACKAGES || NON_SCAN_MESSAGING_HINTS.any { lower.contains(it) }
    }

    private val KNOWN_SOCIAL_APPS = setOf(
        // Reddit (official + popular clients)
        "com.reddit.frontpage",
        "com.reddit.app",
        "ml.docilealligator.infinityforreddit",
        "com.rubenmayayo.reddit",
        "com.laurencedawson.reddit_sync",
        // X / Twitter
        "com.twitter.android",
        "com.twitter.android.lite",
        // Meta / Bluesky / Mastodon / Tumblr / Pinterest / Quora / Discord / Telegram / Snapchat
        "com.instagram.android",
        "com.instagram.lite",
        "com.instagram.barcelona",
        "com.facebook.katana",
        "com.facebook.lite",
        "xyz.blueskyweb.app",
        "org.joinmastodon.android",
        "com.tumblr",
        "com.pinterest",
        "com.quora.android",
        "com.discord",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "com.snapchat.android"
    )

    private val KNOWN_CLOCK_APPS = setOf(
        "com.google.android.deskclock",
        "com.android.deskclock",
        "com.sec.android.app.clockpackage",
        "com.oneplus.deskclock",
        "com.coloros.alarmclock",
        "com.oplus.alarmclock",
        "com.android.BBKClock",
        "com.miui.clock",
        "com.android.deskclock.miui",
        "com.huawei.deskclock",
        "com.hihonor.deskclock",
        "com.asus.deskclock",
        "com.sonyericsson.organizer",
        "com.htc.android.worldclock"
    )

    fun isClockApp(pkg: String): Boolean {
        if (pkg in KNOWN_CLOCK_APPS) return true
        val lower = pkg.lowercase()
        return lower.contains("deskclock") || lower.contains("alarmclock") || lower.endsWith(".clock")
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val pkgPrefix = "${context.packageName}/"
        return flat.split(':').any { it.startsWith(pkgPrefix) }
    }

    fun openNotificationListenerSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun isSocialApp(pkg: String): Boolean {
        if (pkg in KNOWN_SOCIAL_APPS) return true
        val lower = pkg.lowercase()
        return lower.contains("reddit") || lower.contains("twitter") || lower.contains("bluesky")
    }

    private val KNOWN_BROWSERS = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.focus",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.opera.gx",
        "com.sec.android.app.sbrowser",
        "com.duckduckgo.mobile.android",
        "com.kiwibrowser.browser",
        "com.vivaldi.browser",
        "com.UCMobile.intl",
        "com.yandex.browser",
        "mark.via.gp"
    )

    @Volatile
    private var cachedDynamicSafe: Set<String> = emptySet()

    @Volatile
    private var cachedHomeLaunchers: Set<String> = emptySet()

    @Volatile
    private var lastCacheMs: Long = 0L

    fun isHomeLauncher(context: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        refreshDynamicSafeIfNeeded(context)
        return pkg in cachedHomeLaunchers
    }

    private fun refreshDynamicSafeIfNeeded(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastCacheMs <= DYNAMIC_SAFE_CACHE_TTL_MS && cachedDynamicSafe.isNotEmpty()) return
        synchronized(this) {
            val recheck = System.currentTimeMillis()
            if (recheck - lastCacheMs <= DYNAMIC_SAFE_CACHE_TTL_MS && cachedDynamicSafe.isNotEmpty()) return
            val safe = HashSet<String>()
            val launchersSet = HashSet<String>()
            val pm = context.packageManager

            // Home launchers
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launchers = pm.queryIntentActivities(homeIntent, 0)
            launchers.forEach {
                val lp = it.activityInfo.packageName
                safe.add(lp)
                launchersSet.add(lp)
            }

            // Input method keyboards
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { safe.add(it.packageName) }

            cachedHomeLaunchers = launchersSet
            cachedDynamicSafe = safe
            lastCacheMs = recheck
        }
    }

    private const val DYNAMIC_SAFE_CACHE_TTL_MS = 5L * 60L * 1000L

    fun isBrowser(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return KNOWN_BROWSERS.contains(pkg) ||
            lower.contains("browser") ||
            lower.contains("chrome") ||
            lower.contains("firefox") ||
            lower.contains("webview")
    }

    /**
     * Never lock FocusGuard itself, System UI, Settings, Phone/Emergency, Home Launchers, or Keyboards.
     */
    fun isCriticalSystemOrSelf(context: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg == context.packageName) return true
        if (pkg in ALWAYS_SAFE_PACKAGES) return true
        refreshDynamicSafeIfNeeded(context)
        return pkg in cachedDynamicSafe
    }

    fun getAppLabel(context: Context, pkg: String): String {
        return runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val expectedId = "${context.packageName}/${GuardAccessibilityService::class.java.name}"
        val shortId = "${context.packageName}/.guard.GuardAccessibilityService"
        return enabled.any { info ->
            val id = info.id
            id.equals(expectedId, ignoreCase = true) ||
                id.equals(shortId, ignoreCase = true) ||
                (info.resolveInfo.serviceInfo.packageName == context.packageName &&
                    info.resolveInfo.serviceInfo.name == GuardAccessibilityService::class.java.name)
        }
    }

    fun isVpnPrepared(context: Context): Boolean = VpnService.prepare(context) == null

    fun isNotificationsGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isMicGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    fun isDeviceAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        return dpm.isAdminActive(ComponentName(context, GuardDeviceAdminReceiver::class.java))
    }

    /**
     * Detects Android Private DNS (DNS-over-TLS).
     * Both "opportunistic" (Automatic, the Android 9-14 default) and custom "hostname" modes
     * can bypass local VpnService UDP/53 DNS filtering.
     */
    fun privateDnsMode(context: Context): String {
        val raw = runCatching {
            Settings.Global.getString(context.contentResolver, "private_dns_mode")
        }.getOrNull().orEmpty().lowercase()
        if (raw.isNotEmpty()) return raw
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "off"
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "off"
        val network = cm.activeNetwork ?: return "off"
        val lp = cm.getLinkProperties(network) ?: return "off"
        return if (lp.isPrivateDnsActive) "hostname" else "off"
    }

    fun isPrivateDnsActive(context: Context): Boolean {
        val mode = privateDnsMode(context)
        if (mode == "hostname" || mode == "opportunistic") return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val lp = cm.getLinkProperties(network) ?: return false
        return lp.isPrivateDnsActive
    }

    fun privateDnsServerName(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val network = cm.activeNetwork ?: return null
        return cm.getLinkProperties(network)?.privateDnsServerName
    }

    fun openAccessibilitySettings(context: Context) {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openPrivateDnsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
    }

    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(android.net.Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun openAppDetailsSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
