package com.focusguard.app.guard

import com.focusguard.app.dns.BlocklistStore

enum class MatchReason(val label: String) {
    ADULT_DOMAIN("Adult site blocked"),
    ADULT_SEARCH("Adult search detected")
}

data class DetectionResult(
    val reason: MatchReason,
    val label: String
)

/**
 * Pure Kotlin on-device adult URL & search-query detector.
 * Uses strict token/word-boundary matching + obfuscation normalization to minimize false positives
 * (avoids Scunthorpe-style collisions like "essex", "analysis", "document", "peacock", "cocktail").
 */
object ContentDetector {

    private val HIGH_CONFIDENCE_SINGLE_WORDS = setOf(
        "porn", "porno", "pornhub", "pornography", "pornstar", "pornstars",
        "xvideos", "xnxx", "xhamster", "redtube", "youporn", "spankbang",
        "eporner", "porntrex", "hqporner", "beeg", "brazzers", "bangbros",
        "naughtyamerica", "chaturbate", "stripchat", "bongacams", "livejasmin",
        "onlyfans", "fansly", "erome", "fapello", "hentai", "nhentai",
        "hanime", "rule34", "xxx", "nsfw", "milf", "bdsm", "gangbang",
        "blowjob", "handjob", "footjob", "deepthroat", "creampie", "cumshot",
        "bukkake", "dildo", "vibrator", "masturbate", "masturbation", "fap",
        "fapping", "shemale", "ladyboy", "camsoda", "myfreecams", "jerkmate",
        "sxyprn", "missav", "javhd", "erotica", "tittyfuck", "paizuri",
        "cunnilingus", "fellatio", "rimjob", "threesome", "foursome",
        "boobjob", "titjob", "orgy", "sexvideo", "sexvideos", "sextape",
        "sextapes", "nudepic", "nudepics", "deepfake", "desiporn", "desisex",
        "indianporn", "indiansex", "bhabhisex", "kamababa", "antarvasna"
    )

    private val HIGH_CONFIDENCE_PHRASES = listOf(
        "porn video", "porn videos", "porn site", "porn sites", "free porn",
        "hd porn", "xxx video", "xxx videos", "sex video", "sex videos",
        "sex tape", "sex chat", "sex cam", "live sex", "nude girl", "nude girls",
        "nude photo", "nude photos", "nude pics", "nude video", "nude videos",
        "naked girl", "naked girls", "naked women", "hot sex", "anal sex",
        "oral sex", "hardcore sex", "rough sex", "teen porn", "desi sex",
        "desi porn", "indian porn", "indian sex", "aunty sex", "bhabhi sex",
        "horny girl", "horny girls", "watch porn", "watch xxx", "adult video",
        "adult videos", "adult site", "adult sites", "18+ video", "18+ videos",
        "blue film", "blue films", "bp video", "x video", "x videos", "x rated",
        "hentai video", "hentai anime", "rule 34", "only fans", "cam girl",
        "cam girls", "escort service", "call girl"
    )

    private val URL_HOST_REGEX = Regex("(?:https?://)?([a-z0-9-]+(?:\\.[a-z0-9-]+)+)(?::\\d+)?(?:/[^\\s]*)?", RegexOption.IGNORE_CASE)
    private val SEARCH_QUERY_PARAM_REGEX = Regex("[?&](?:q|query|p|search|text|k|wd|search_query)=([^&#]+)", RegexOption.IGNORE_CASE)
    private val RECOVERY_INTENT_REGEX = Regex(
        "^(?:how to )?(?:quit|stop|block|prevent|disable|avoid|remove|filter|overcome) " +
            "(?:watching |viewing |accessing )?(?:porn|pornography|adult sites?|adult content|nsfw|xxx)" +
            "(?: (?:on android|on phone|on mobile|on chrome|in browser|addiction|sites?|content|videos?|blocker|app|forever|naturally|tips|help))?$"
    )
    private val RECOVERY_DISQUALIFIERS = setOf(
        "free", "hd", "4k", "download", "desi", "indian", "hot", "nude", "naked",
        "pornhub", "xvideos", "xnxx", "xhamster", "brazzers", "onlyfans", "leak", "leaked"
    )
    private val RECOVERY_EXACT_CONTAINS = listOf(
        "porn addiction", "porn recovery", "porn blocker", "adult content blocker", "anti porn app"
    )

    /**
     * Checks a browser address-bar value (may be a URL or a raw search phrase).
     */
    fun inspectAddressOrQuery(rawText: String, isDomainBlocked: (String) -> Boolean): DetectionResult? {
        val trimmed = rawText.trim()
        if (trimmed.length < 3) return null

        // 1. Check URL host(s) against domain blocklist
        for (match in URL_HOST_REGEX.findAll(trimmed)) {
            val host = BlocklistStore.normalizeDomain(match.groupValues[1]) ?: continue
            if (isDomainBlocked(host)) {
                return DetectionResult(MatchReason.ADULT_DOMAIN, maskDomain(host))
            }
            // Extract search query parameter from search-engine URLs (e.g. google.com/search?q=...)
            val queryMatch = SEARCH_QUERY_PARAM_REGEX.find(match.value)
            if (queryMatch != null) {
                val decoded = simpleUrlDecode(queryMatch.groupValues[1])
                inspectSearchText(decoded)?.let { return it }
            }
        }

        // 2. Check full text as search query
        return inspectSearchText(trimmed)
    }

    /**
     * Checks search bar / typed query text using word boundaries + common leetspeak normalization.
     */
    fun inspectSearchText(rawText: String): DetectionResult? {
        val cleaned = normalizeText(rawText)
        if (cleaned.length < 3) return null

        // Allow genuine self-help / blocker setup searches unless paired with seeking/site terms
        if (isRecoveryContext(cleaned)) return null

        // Exact phrase checks (padded with spaces for boundary safety)
        val padded = " $cleaned "
        for (phrase in HIGH_CONFIDENCE_PHRASES) {
            if (padded.contains(" $phrase ")) {
                return DetectionResult(MatchReason.ADULT_SEARCH, "Blocked search query")
            }
        }

        // Word-by-word checks
        val tokens = cleaned.split(' ')
        for (token in tokens) {
            if (token.isEmpty()) continue
            if (token in HIGH_CONFIDENCE_SINGLE_WORDS) {
                return DetectionResult(MatchReason.ADULT_SEARCH, "Blocked search term")
            }
            // Also check obfuscated punctuation-split variants already collapsed in deLeet
            val deLeeted = normalizeLeet(token)
            if (deLeeted in HIGH_CONFIDENCE_SINGLE_WORDS) {
                return DetectionResult(MatchReason.ADULT_SEARCH, "Blocked search term")
            }
        }

        // Check collapsed no-space variant for bypasses like "p.o.r.n" or "x x x"
        if (rawText.contains('.') || rawText.contains('-') || rawText.contains('_')) {
            val collapsedTokens = rawText.lowercase()
                .split(Regex("\\s+"))
                .map { it.replace(Regex("[._*-]"), "") }
            for (ct in collapsedTokens) {
                if (ct.length >= 3 && (ct in HIGH_CONFIDENCE_SINGLE_WORDS || normalizeLeet(ct) in HIGH_CONFIDENCE_SINGLE_WORDS)) {
                    // Guard against collapsing benign words like "s.ex" vs genuine bypass — still check exact set
                    if (ct != "sex" && ct != "ass") {
                        return DetectionResult(MatchReason.ADULT_SEARCH, "Blocked obfuscated term")
                    }
                }
            }
        }

        return null
    }

    private fun isRecoveryContext(cleaned: String): Boolean {
        val tokens = cleaned.split(' ')
        if (tokens.any { it in RECOVERY_DISQUALIFIERS }) return false
        if (RECOVERY_INTENT_REGEX.matches(cleaned)) return true
        if (tokens.size <= 7 && RECOVERY_EXACT_CONTAINS.any { " $cleaned ".contains(" $it ") }) {
            return true
        }
        return false
    }

    private fun normalizeText(input: String): String {
        val lower = input.lowercase()
        val sb = StringBuilder(lower.length)
        var lastSpace = true
        for (c in lower) {
            val isWordChar = c in 'a'..'z' || c in '0'..'9' || c == '+'
            if (isWordChar) {
                sb.append(c)
                lastSpace = false
            } else if (!lastSpace) {
                sb.append(' ')
                lastSpace = true
            }
        }
        return sb.toString().trim()
    }

    private fun normalizeLeet(token: String): String {
        if (token.length < 3) return token
        val sb = StringBuilder(token.length)
        for (c in token) {
            when (c) {
                '0' -> sb.append('o')
                '1' -> sb.append('i')
                '3' -> sb.append('e')
                '4', '@' -> sb.append('a')
                '5', '$' -> sb.append('s')
                '7' -> sb.append('t')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun simpleUrlDecode(encoded: String): String {
        val replaced = encoded.replace('+', ' ')
        val sb = StringBuilder(replaced.length)
        var i = 0
        while (i < replaced.length) {
            val c = replaced[i]
            if (c == '%' && i + 2 < replaced.length) {
                val hex = replaced.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null && hex in 32..126) {
                    sb.append(hex.toChar())
                    i += 3
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /**
     * Masks domains in logs/UI so explicit names aren't unnecessarily echoed everywhere.
     */
    private fun maskDomain(domain: String): String {
        val parts = domain.split('.')
        if (parts.isEmpty()) return "blocked-site"
        val main = parts[0]
        val tld = if (parts.size > 1) parts.last() else ""
        val maskedMain = when {
            main.length <= 2 -> "*".repeat(main.length)
            else -> main.take(2) + "*".repeat((main.length - 2).coerceAtMost(5))
        }
        return if (tld.isNotEmpty()) "$maskedMain.$tld" else maskedMain
    }
}
