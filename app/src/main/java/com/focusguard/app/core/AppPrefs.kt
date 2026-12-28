package com.focusguard.app.core

import android.content.Context
import android.content.SharedPreferences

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

    var dnsPreset: DnsPreset
        get() = DnsPreset.fromId(sp.getString(KEY_DNS_PRESET, DnsPreset.CLOUDFLARE_FAMILY.id))
        set(value) = sp.edit().putString(KEY_DNS_PRESET, value.id).apply()

    var adsBlockedCount: Long
        get() = sp.getLong(KEY_ADS_BLOCKED, 0L)
        private set(value) = sp.edit().putLong(KEY_ADS_BLOCKED, value).apply()

    var adultBlockedCount: Long
        get() = sp.getLong(KEY_ADULT_BLOCKED, 0L)
        private set(value) = sp.edit().putLong(KEY_ADULT_BLOCKED, value).apply()

    var totalQueriesCount: Long
        get() = sp.getLong(KEY_TOTAL_QUERIES, 0L)
        private set(value) = sp.edit().putLong(KEY_TOTAL_QUERIES, value).apply()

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
        val current = sp.getLong(KEY_TOTAL_QUERIES, 0L) + 1L
        sp.edit().putLong(KEY_TOTAL_QUERIES, current).apply()
    }

    fun incrementAdsBlocked() {
        val current = sp.getLong(KEY_ADS_BLOCKED, 0L) + 1L
        sp.edit().putLong(KEY_ADS_BLOCKED, current).apply()
    }

    fun incrementAdultBlocked() {
        val current = sp.getLong(KEY_ADULT_BLOCKED, 0L) + 1L
        sp.edit().putLong(KEY_ADULT_BLOCKED, current).apply()
    }

    fun resetCounters() {
        sp.edit()
            .putLong(KEY_ADS_BLOCKED, 0L)
            .putLong(KEY_ADULT_BLOCKED, 0L)
            .putLong(KEY_TOTAL_QUERIES, 0L)
            .apply()
    }

    companion object {
        private const val KEY_AD_BLOCK = "ad_block_enabled"
        private const val KEY_ADULT_BLOCK = "adult_block_enabled"
        private const val KEY_VPN_DESIRED = "vpn_desired"
        private const val KEY_SAFE_SEARCH = "safe_search_enabled"
        private const val KEY_LOCK_ON_ADULT = "lock_on_adult"
        private const val KEY_DNS_PRESET = "dns_preset"
        private const val KEY_ADS_BLOCKED = "ads_blocked_count"
        private const val KEY_ADULT_BLOCKED = "adult_blocked_count"
        private const val KEY_TOTAL_QUERIES = "total_queries_count"
        private const val KEY_LAST_LIST_UPDATE = "last_list_update_ms"
        private const val KEY_CUSTOM_BLOCK = "custom_blocked_domains"
        private const val KEY_CUSTOM_ALLOW = "custom_allowed_domains"
    }
}
