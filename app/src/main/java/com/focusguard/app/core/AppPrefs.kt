package com.focusguard.app.core

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicLong

enum class DnsPreset(val id: String, val label: String, val primary: String, val secondary: String, val blocksAdultUpstream: Boolean) {
    CLOUDFLARE_FAMILY("cf_family", "Cloudflare Family (1.1.1.3)", "1.1.1.3", "1.0.0.3", true),
    ADGUARD_FAMILY("ag_family", "AdGuard Family (94.140.14.15)", "94.140.14.15", "94.140.15.16", true),
    CLOUDFLARE_STD("cf_std", "Cloudflare Standard (1.1.1.1)", "1.1.1.1", "1.0.0.1", false);

    companion object {
        fun fromId(id: String?): DnsPreset = values().firstOrNull { it.id == id } ?: CLOUDFLARE_FAMILY
    }
}

class AppPrefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("focusguard_prefs", Context.MODE_PRIVATE)
    private val adsCount = AtomicLong(sp.getLong(KEY_ADS_BLOCKED, 0L))
    private val adultCount = AtomicLong(sp.getLong(KEY_ADULT_BLOCKED, 0L))
    private val totalCount = AtomicLong(sp.getLong(KEY_TOTAL_QUERIES, 0L))
    private val lastFlushMs = AtomicLong(0L)

    var adBlockEnabled: Boolean
        get() = sp.getBoolean(KEY_AD_BLOCK, true)
        set(value) = sp.edit().putBoolean(KEY_AD_BLOCK, value).apply()

    var adultBlockEnabled: Boolean
        get() = sp.getBoolean(KEY_ADULT_BLOCK, true)
        set(value) = sp.edit().putBoolean(KEY_ADULT_BLOCK, value).apply()

    var vpnDesired: Boolean
        get() = sp.getBoolean(KEY_VPN_DESIRED, false)
        set(value) = sp.edit().putBoolean(KEY_VPN_DESIRED, value).apply()

    var safeSearchEnabled: Boolean
        get() = sp.getBoolean(KEY_SAFE_SEARCH, true)
        set(value) = sp.edit().putBoolean(KEY_SAFE_SEARCH, value).apply()

    var lockBrowsersOnAdultSearch: Boolean
        get() = sp.getBoolean(KEY_LOCK_ON_ADULT, true)
        set(value) = sp.edit().putBoolean(KEY_LOCK_ON_ADULT, value).apply()

    var socialGuardEnabled: Boolean
        get() = sp.getBoolean(KEY_SOCIAL_GUARD, true)
        set(value) = sp.edit().putBoolean(KEY_SOCIAL_GUARD, value).apply()

    var interceptClockAlarms: Boolean
        get() = sp.getBoolean(KEY_INTERCEPT_CLOCK_ALARMS, true)
        set(value) = sp.edit().putBoolean(KEY_INTERCEPT_CLOCK_ALARMS, value).apply()

    var antiUninstallDuringLock: Boolean
        get() = sp.getBoolean(KEY_ANTI_UNINSTALL_LOCK, false)
        set(value) = sp.edit().putBoolean(KEY_ANTI_UNINSTALL_LOCK, value).apply()

    var antiUninstallAlways: Boolean
        get() = sp.getBoolean(KEY_ANTI_UNINSTALL_ALWAYS, false)
        set(value) = sp.edit().putBoolean(KEY_ANTI_UNINSTALL_ALWAYS, value).apply()

    var osUninstallBlocked: Boolean
        get() = sp.getBoolean(KEY_OS_UNINSTALL_BLOCKED, false)
        set(value) = sp.edit().putBoolean(KEY_OS_UNINSTALL_BLOCKED, value).apply()

    var hiddenPackagesSet: Set<String>
        get() = sp.getStringSet(KEY_HIDDEN_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_HIDDEN_PACKAGES, value).apply()

    var pendingClockTakeoverKey: String?
        get() = sp.getString(KEY_PENDING_CLOCK_KEY, null)
        set(value) = sp.edit().putString(KEY_PENDING_CLOCK_KEY, value).apply()

    var pendingClockTakeoverLabel: String
        get() = sp.getString(KEY_PENDING_CLOCK_LABEL, "Clock Alarm") ?: "Clock Alarm"
        set(value) = sp.edit().putString(KEY_PENDING_CLOCK_LABEL, value).apply()

    var dnsPreset: DnsPreset
        get() = DnsPreset.fromId(sp.getString(KEY_DNS_PRESET, DnsPreset.CLOUDFLARE_FAMILY.id))
        set(value) = sp.edit().putString(KEY_DNS_PRESET, value.id).apply()

    val adsBlockedCount: Long
        get() = adsCount.get()

    val adultBlockedCount: Long
        get() = adultCount.get()

    val totalQueriesCount: Long
        get() = totalCount.get()

    var lastListUpdateMs: Long
        get() = sp.getLong(KEY_LAST_LIST_UPDATE, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_LIST_UPDATE, value).apply()

    var customBlockedDomains: Set<String>
        get() = sp.getStringSet(KEY_CUSTOM_BLOCK, emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_CUSTOM_BLOCK, value).apply()

    var customAllowedDomains: Set<String>
        get() = sp.getStringSet(KEY_CUSTOM_ALLOW, emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_CUSTOM_ALLOW, value).apply()

    fun incrementTotalQueries() {
        totalCount.incrementAndGet()
        maybeFlushCounters()
    }

    fun incrementAdsBlocked() {
        adsCount.incrementAndGet()
        maybeFlushCounters()
    }

    fun incrementAdultBlocked() {
        adultCount.incrementAndGet()
        maybeFlushCounters()
    }

    fun flushCounters() {
        lastFlushMs.set(System.currentTimeMillis())
        sp.edit()
            .putLong(KEY_ADS_BLOCKED, adsCount.get())
            .putLong(KEY_ADULT_BLOCKED, adultCount.get())
            .putLong(KEY_TOTAL_QUERIES, totalCount.get())
            .apply()
    }

    private fun maybeFlushCounters() {
        val now = System.currentTimeMillis()
        val prev = lastFlushMs.get()
        if (now - prev >= COUNTER_FLUSH_INTERVAL_MS && lastFlushMs.compareAndSet(prev, now)) {
            sp.edit()
                .putLong(KEY_ADS_BLOCKED, adsCount.get())
                .putLong(KEY_ADULT_BLOCKED, adultCount.get())
                .putLong(KEY_TOTAL_QUERIES, totalCount.get())
                .apply()
        }
    }

    fun resetCounters() {
        adsCount.set(0L)
        adultCount.set(0L)
        totalCount.set(0L)
        flushCounters()
    }

    fun effectiveDnsPreset(): DnsPreset {
        val selected = dnsPreset
        return if (adultBlockEnabled && !selected.blocksAdultUpstream) {
            DnsPreset.CLOUDFLARE_FAMILY
        } else {
            selected
        }
    }

    companion object {
        private const val KEY_AD_BLOCK = "ad_block_enabled"
        private const val KEY_ADULT_BLOCK = "adult_block_enabled"
        private const val KEY_VPN_DESIRED = "vpn_desired"
        private const val KEY_SAFE_SEARCH = "safe_search_enabled"
        private const val KEY_LOCK_ON_ADULT = "lock_on_adult"
        private const val KEY_SOCIAL_GUARD = "social_guard_enabled"
        private const val KEY_INTERCEPT_CLOCK_ALARMS = "intercept_clock_alarms"
        private const val KEY_ANTI_UNINSTALL_LOCK = "anti_uninstall_during_lock"
        private const val KEY_ANTI_UNINSTALL_ALWAYS = "anti_uninstall_always"
        private const val KEY_OS_UNINSTALL_BLOCKED = "os_uninstall_blocked"
        private const val KEY_HIDDEN_PACKAGES = "hidden_packages_set"
        private const val KEY_PENDING_CLOCK_KEY = "pending_clock_takeover_key"
        private const val KEY_PENDING_CLOCK_LABEL = "pending_clock_takeover_label"
        private const val KEY_DNS_PRESET = "dns_preset"
        private const val KEY_ADS_BLOCKED = "ads_blocked_count"
        private const val KEY_ADULT_BLOCKED = "adult_blocked_count"
        private const val KEY_TOTAL_QUERIES = "total_queries_count"
        private const val KEY_LAST_LIST_UPDATE = "last_list_update_ms"
        private const val KEY_CUSTOM_BLOCK = "custom_blocked_domains"
        private const val KEY_CUSTOM_ALLOW = "custom_allowed_domains"
        private const val COUNTER_FLUSH_INTERVAL_MS = 15_000L
    }
}
