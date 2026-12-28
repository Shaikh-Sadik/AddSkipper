package com.focusguard.app.dns

import android.content.Context
import com.focusguard.app.core.AppPrefs
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference

enum class BlockVerdict {
    ALLOW,
    BLOCK_AD,
    BLOCK_ADULT,
    SAFESEARCH_GOOGLE,
    SAFESEARCH_BING,
    SAFESEARCH_DUCKDUCKGO
}

/**
 * Holds normalized ad & adult domain sets plus user custom allow/block overrides.
 * Subdomain matching walks parent labels: ads.sub.doubleclick.net matches doubleclick.net.
 */
class BlocklistStore(private val context: Context) {

    private data class Snapshot(
        val ads: Set<String>,
        val adult: Set<String>,
        val customBlocked: Set<String>,
        val customAllowed: Set<String>
    )

    private val snapshot = AtomicReference(Snapshot(emptySet(), emptySet(), emptySet(), emptySet()))
    private val loadLock = Any()

    @Volatile
    private var loaded = false

    val adDomainCount: Int get() = snapshot.get().ads.size
    val adultDomainCount: Int get() = snapshot.get().adult.size

    fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (!loaded) loadAllLocked()
        }
    }

    fun loadAll() {
        synchronized(loadLock) {
            loadAllLocked()
        }
    }

    private fun loadAllLocked() {
        val prefs = AppPrefs(context)
        val ads = HashSet<String>(1024)
        val adult = HashSet<String>(1024)

        runCatching { context.assets.open(ASSET_ADS).use { parseStreamInto(it, ads) } }
        runCatching { context.assets.open(ASSET_ADULT).use { parseStreamInto(it, adult) } }

        // Merge user-downloaded hosts lists if present in internal storage
        val extraAdsFile = File(context.filesDir, FILE_EXTRA_ADS)
        if (extraAdsFile.exists()) {
            runCatching { extraAdsFile.inputStream().use { parseStreamInto(it, ads) } }
        }
        val extraAdultFile = File(context.filesDir, FILE_EXTRA_ADULT)
        if (extraAdultFile.exists()) {
            runCatching { extraAdultFile.inputStream().use { parseStreamInto(it, adult) } }
        }

        val customBlock = prefs.customBlockedDomains.mapNotNull { normalizeDomain(it) }.toSet()
        val customAllow = prefs.customAllowedDomains.mapNotNull { normalizeDomain(it) }.toSet()

        snapshot.set(Snapshot(ads, adult, customBlock, customAllow))
        loaded = true
    }

    fun refreshCustomLists(prefs: AppPrefs) {
        val current = snapshot.get()
        val customBlock = prefs.customBlockedDomains.mapNotNull { normalizeDomain(it) }.toSet()
        val customAllow = prefs.customAllowedDomains.mapNotNull { normalizeDomain(it) }.toSet()
        snapshot.set(current.copy(customBlocked = customBlock, customAllowed = customAllow))
    }

    fun evaluate(
        rawDomain: String,
        adBlockEnabled: Boolean,
        adultBlockEnabled: Boolean,
        safeSearchEnabled: Boolean
    ): BlockVerdict {
        val domain = normalizeDomain(rawDomain) ?: return BlockVerdict.ALLOW
        val s = snapshot.get()

        // Explicit user allowlist always wins
        if (matchesDomainSet(domain, s.customAllowed)) {
            return BlockVerdict.ALLOW
        }

        // Adult filter takes priority when enabled
        if (adultBlockEnabled && matchesDomainSet(domain, s.adult)) {
            return BlockVerdict.BLOCK_ADULT
        }

        // Custom user blocklist
        if (matchesDomainSet(domain, s.customBlocked)) {
            return BlockVerdict.BLOCK_AD
        }

        // Ad & tracker filter
        if (adBlockEnabled && matchesDomainSet(domain, s.ads)) {
            return BlockVerdict.BLOCK_AD
        }

        // SafeSearch rewriting for major search engines (YouTube intentionally untouched)
        if (adultBlockEnabled && safeSearchEnabled) {
            if (isGoogleSearchDomain(domain)) return BlockVerdict.SAFESEARCH_GOOGLE
            if (domain == "bing.com" || domain == "www.bing.com") return BlockVerdict.SAFESEARCH_BING
            if (domain == "duckduckgo.com" || domain == "www.duckduckgo.com" || domain == "html.duckduckgo.com") {
                return BlockVerdict.SAFESEARCH_DUCKDUCKGO
            }
        }

        return BlockVerdict.ALLOW
    }

    fun isAdultDomain(rawHost: String): Boolean {
        val domain = normalizeDomain(rawHost) ?: return false
        val s = snapshot.get()
        if (matchesDomainSet(domain, s.customAllowed)) return false
        return matchesDomainSet(domain, s.adult)
    }

    fun extraAdsFile(): File = File(context.filesDir, FILE_EXTRA_ADS)
    fun extraAdultFile(): File = File(context.filesDir, FILE_EXTRA_ADULT)

    companion object {
        private const val ASSET_ADS = "blocklist_ads.txt"
        private const val ASSET_ADULT = "blocklist_adult.txt"
        const val FILE_EXTRA_ADS = "extra_ads_hosts.txt"
        const val FILE_EXTRA_ADULT = "extra_adult_hosts.txt"

        private val GOOGLE_SEARCH_DOMAINS = setOf(
            "google.com", "www.google.com",
            "google.co.in", "www.google.co.in",
            "google.co.uk", "www.google.co.uk",
            "google.ca", "www.google.ca",
            "google.com.au", "www.google.com.au",
            "google.de", "www.google.de",
            "google.fr", "www.google.fr",
            "google.com.pk", "www.google.com.pk",
            "google.ae", "www.google.ae",
            "google.com.sa", "www.google.com.sa"
        )

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val DOMAIN_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")

        fun isGoogleSearchDomain(domain: String): Boolean = domain in GOOGLE_SEARCH_DOMAINS

        fun normalizeDomain(raw: String): String? {
            var d = raw.trim().lowercase()
            if (d.startsWith("http://")) d = d.removePrefix("http://")
            if (d.startsWith("https://")) d = d.removePrefix("https://")
            val slashIdx = d.indexOf('/')
            if (slashIdx >= 0) d = d.substring(0, slashIdx)
            val queryIdx = d.indexOf('?')
            if (queryIdx >= 0) d = d.substring(0, queryIdx)
            val portIdx = d.indexOf(':')
            if (portIdx >= 0) d = d.substring(0, portIdx)
            d = d.removePrefix("*.").trimEnd('.')
            if (d.isEmpty() || d.length > 253) return null
            return if (DOMAIN_REGEX.matches(d)) d else null
        }

        fun matchesDomainSet(domain: String, set: Set<String>): Boolean {
            if (set.isEmpty()) return false
            var current = domain
            while (true) {
                if (current in set) return true
                val dot = current.indexOf('.')
                if (dot <= 0) return false
                current = current.substring(dot + 1)
                if (!current.contains('.')) return false
            }
        }

        /**
         * Supports both plain domain lists and standard hosts-file lines (`0.0.0.0 example.com`, `127.0.0.1 example.com`).
         */
        fun parseStreamInto(input: InputStream, target: MutableSet<String>, maxLines: Int = 150_000): Int {
            var added = 0
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                var lineNum = 0
                while (lineNum < maxLines) {
                    val raw = reader.readLine() ?: break
                    lineNum++
                    val domain = parseHostsLine(raw) ?: continue
                    if (domain == "localhost" || domain == "localhost.localdomain" || domain == "local") continue
                    if (target.add(domain)) added++
                }
            }
            return added
        }

        fun parseHostsLine(rawLine: String): String? {
            val noComment = rawLine.substringBefore('#').trim()
            if (noComment.isEmpty()) return null
            val parts = noComment.split(WHITESPACE_REGEX)
            val candidate = if (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" || parts[0] == "::1") {
                if (parts.size < 2) return null
                parts[1]
            } else if (noComment.startsWith("||") && noComment.contains("^")) {
                // Adblock-style simple rule support: ||example.com^
                noComment.removePrefix("||").substringBefore('^')
            } else {
                parts[0]
            }
            return normalizeDomain(candidate)
        }
    }
}
