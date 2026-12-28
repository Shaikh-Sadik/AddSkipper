package com.focusguard.app.guard

import com.focusguard.app.dns.BlocklistStore

enum class MatchReason(val label: String, val isSoftSocialBounce: Boolean = false) {
    ADULT_DOMAIN("Adult site blocked", false),
    ADULT_SEARCH("Adult search detected", false),
    SOCIAL_NSFW_GATE("NSFW content blocked", true),
    SOCIAL_ADULT_COMMUNITY("Adult community blocked", true),
    SOCIAL_ADULT_LINK("Adult link blocked", true)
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

    private val SOCIAL_GATE_PHRASES = listOf(
        "this profile may include potentially sensitive content",
        "potentially sensitive content",
        "potentially sensitive",
        "the following media includes potentially sensitive content",
        "media includes potentially sensitive content",
        "show sensitive content",
        "view sensitive content",
        "this post may contain adult",
        "this post contains adult",
        "this community contains mature",
        "contains mature content",
        "mature content",
        "mature 18+",
        "are you over 18",
        "confirm you are 18",
        "view nsfw content",
        "view nsfw",
        "see nsfw",
        "rated 18+",
        "tagged nsfw",
        "marked nsfw",
        "flagged nsfw",
        "nsfw post",
        "nsfw profile",
        "nsfw account",
        "this subreddit is nsfw",
        "this account is nsfw",
        "nsfw community",
        "nsfw content",
        "nsfw subreddit",
        "nsfw tag",
        "nsfw warning",
        "this channel is age restricted",
        "age restricted channel",
        "age restricted community",
        "age restricted",
        "you must be 18+",
        "must be 18 or older",
        "adult content warning",
        "explicit content warning",
        "explicit media",
        "sensitive media",
        "this group cant be displayed because it was used to spread pornographic",
        "cant be displayed because it was used to spread pornographic"
    )

    private val SOCIAL_BADGE_EXACT = setOf(
        "nsfw", "18+", "r18", "xxx", "nsfw 18+", "18+ nsfw", "over 18", "mature 18+", "mature"
    )

    // Short label fallback (e.g. "NSFW • 2h", "r/pics • NSFW", "Post tagged NSFW")
    private val SOCIAL_SHORT_NSFW_TOKEN = Regex(
        "(?:^|[\\s•·|,:;()\\[\\]!?\\-])(nsfw|18\\+)(?:\$|[\\s•·|,:;()\\[\\]!?\\-])",
        RegexOption.IGNORE_CASE
    )
    private val SOCIAL_BENIGN_18_PLUS = Regex("18\\+\\s*(?:years?|yrs?|months?|days?|hours?|mins?|minutes?|countries|languages|items|tips|ways|ideas|points|members|episodes|chapters|levels|projects|apps|tools)", RegexOption.IGNORE_CASE)

    // Explicit adult terms inside social post headers/titles (even without a warning gate)
    private val SOCIAL_EXPLICIT_HIGH_CONFIDENCE = setOf(
        "porn", "porno", "pornhub", "pornography", "pornstar", "pornstars",
        "xvideos", "xnxx", "xhamster", "redtube", "youporn", "spankbang",
        "eporner", "onlyfans", "fansly", "hentai", "nhentai", "hanime",
        "rule34", "blowjob", "handjob", "deepthroat", "creampie", "cumshot",
        "bukkake", "dildo", "masturbate", "masturbation", "gangbang",
        "boobjob", "titjob", "cunnilingus", "fellatio", "rimjob",
        "sexvideo", "sexvideos", "sextape", "sextapes", "nudepic", "nudepics",
        "desiporn", "desisex", "indianporn", "indiansex", "bhabhisex", "redgifs"
    )

    private val SUBREDDIT_REGEX = Regex("\\br/([a-z0-9_]{2,32})\\b", RegexOption.IGNORE_CASE)

    // Famous Reddit SFW photography/hobby "*porn" subreddits — never bounce users from these
    private val SFW_SUBREDDIT_ALLOWLIST = setOf(
        "earthporn", "foodporn", "mapporn", "map_porn", "spaceporn", "cityporn",
        "roomporn", "historyporn", "designporn", "architectureporn", "carporn",
        "powerwashingporn", "abandonedporn", "skyporn", "waterporn", "botanicalporn",
        "machineporn", "bookporn", "exposureporn", "animalporn", "humanporn",
        "militaryporn", "infrastructureporn", "bridgeporn", "winterporn",
        "autumnporn", "desertporn", "cloudporn", "streetporn", "artporn",
        "cableporn", "penmanshipporn", "toolporn", "movieporn", "engineeringporn"
    )

    private val ADULT_SUBREDDIT_KEYWORDS = listOf(
        "nsfw", "porn", "gonewild", "hentai", "rule34", "onlyfans", "fansly",
        "nude", "nudes", "boobs", "boob", "tits", "titty", "pussy", "dick",
        "cock", "milf", "fetish", "bdsm", "ecchi", "lewd", "slut", "bhabhi",
        "desisex", "desigirl", "incest", "cuck", "fap", "jerkoff", "cum",
        "orgasm", "erotic", "hotwife", "xxx", "sexting", "blowjob", "handjob",
        "creampie", "deepthroat", "gangbang", "asshole", "pawg", "thicc",
        "gwcouples", "gwnsfw", "realgirls", "dirtyr4r", "r4rnsfw", "hookup",
        "camslut", "camgirl", "pornhub", "xvideos", "xnxx"
    )

    /**
     * Checks visible text / contentDescription inside social apps (Reddit, X, Discord, Telegram, etc.).
     * Returns soft-bounce results so accidental feed encounters exit immediately instead of hard-locking
     * on the first occurrence.
     */
    fun inspectSocialContent(rawText: String, isDomainBlocked: (String) -> Boolean): DetectionResult? {
        val trimmed = rawText.trim()
        if (trimmed.length < 3) return null

        val lower = trimmed.lowercase().replace('\u2019', '\'')

        // 1. Exact compact NSFW / 18+ badge labels (text or contentDescription)
        val compact = lower.replace(Regex("[•·|,/()\\[\\]]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (compact in SOCIAL_BADGE_EXACT) {
            return DetectionResult(MatchReason.SOCIAL_NSFW_GATE, "NSFW badge detected")
        }

        // 1b. Short chip/label containing standalone NSFW or 18+ token (e.g. "NSFW • 2h")
        if (trimmed.length <= 48 && !SOCIAL_BENIGN_18_PLUS.containsMatchIn(lower)) {
            if (SOCIAL_SHORT_NSFW_TOKEN.containsMatchIn(lower)) {
                return DetectionResult(MatchReason.SOCIAL_NSFW_GATE, "NSFW tag detected")
            }
        }

        // 2. High-confidence platform warning gates (Reddit / X / Discord / Telegram)
        val normalized = normalizeText(lower).replace("can t", "cant")
        for (phrase in SOCIAL_GATE_PHRASES) {
            if (normalized.contains(phrase)) {
                return DetectionResult(MatchReason.SOCIAL_NSFW_GATE, "18+ / sensitive gate")
            }
        }

        // 3. Reddit r/<subreddit> names (skipping benign photography *porn allowlist)
        if (containsAdultSubreddit(trimmed)) {
            return DetectionResult(MatchReason.SOCIAL_ADULT_COMMUNITY, "Adult community")
        }

        // 4. Embedded adult links in bios, posts, or comments (e.g. onlyfans.com/...)
        for (match in URL_HOST_REGEX.findAll(trimmed)) {
            val host = BlocklistStore.normalizeDomain(match.groupValues[1]) ?: continue
            if (isDomainBlocked(host)) {
                return DetectionResult(MatchReason.SOCIAL_ADULT_LINK, maskDomain(host))
            }
        }

        // 5. Explicit unambiguous adult tokens in social post titles/bios (skipping recovery context)
        if (!isRecoveryContext(normalized)) {
            for (token in normalized.split(' ')) {
                if (token in SOCIAL_EXPLICIT_HIGH_CONFIDENCE) {
                    return DetectionResult(MatchReason.SOCIAL_NSFW_GATE, "Explicit adult text")
                }
            }
        }

        return null
    }

    /**
     * Checks typed search queries inside social apps (catches adult terms, adult domains,
     * and explicit adult subreddits like r/gonewild).
     */
    fun inspectSocialSearch(rawText: String, isDomainBlocked: (String) -> Boolean): DetectionResult? {
        inspectAddressOrQuery(rawText, isDomainBlocked)?.let { return it }
        if (containsAdultSubreddit(rawText)) {
            return DetectionResult(MatchReason.ADULT_SEARCH, "Blocked adult community search")
        }
        return null
    }

    fun containsAdultSubreddit(rawText: String): Boolean {
        for (match in SUBREDDIT_REGEX.findAll(rawText)) {
            val sub = match.groupValues[1].lowercase()
            if (sub in SFW_SUBREDDIT_ALLOWLIST) continue
            if (ADULT_SUBREDDIT_KEYWORDS.any { sub == it || sub.contains(it) }) {
                return true
            }
        }
        return false
    }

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
