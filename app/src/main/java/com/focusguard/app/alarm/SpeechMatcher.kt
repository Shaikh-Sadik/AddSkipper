package com.focusguard.app.alarm

/**
 * Normalizes spoken speech-recognition transcripts and aligns them against a target paragraph
 * using ordered Longest Common Subsequence (LCS) matching.
 * Supports cumulative matching across multiple SpeechRecognizer utterances so natural pauses work.
 */
object SpeechMatcher {

    data class MatchProgress(
        val matchedTargetIndices: Set<Int>,
        val totalTargetWords: Int,
        val accuracyPct: Int,
        val passed: Boolean
    )

    fun tokenize(text: String): List<String> {
        val normalized = text.lowercase()
            .replace('\u2019', '\'')
            .replace("'", "") // don't -> dont consistently
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (c in normalized) {
            if (c in 'a'..'z' || c in '0'..'9') {
                current.append(c)
            } else if (current.isNotEmpty()) {
                out.add(canonicalizeToken(current.toString()))
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) {
            out.add(canonicalizeToken(current.toString()))
        }
        return out
    }

    /**
     * Merges newly recognized speech tokens into the cumulative set of matched target indices.
     * Uses two complementary strategies:
     * 1. Ordered LCS over the full utterance vs remaining/all target words.
     * 2. Local fuzzy match (edit distance <= 1 for words >= 5 chars) for accent/STT typos.
     */
    fun updateProgress(
        targetTokens: List<String>,
        alreadyMatched: Set<Int>,
        spokenText: String,
        requiredAccuracyPct: Int
    ): MatchProgress {
        if (targetTokens.isEmpty()) {
            return MatchProgress(emptySet(), 0, 100, true)
        }
        val spokenTokens = tokenize(spokenText)
        val matched = HashSet<Int>(alreadyMatched)

        if (spokenTokens.isNotEmpty()) {
            // Find ordered LCS matches across all target tokens (keeps reading natural)
            val lcsMatched = findOrderedMatches(targetTokens, spokenTokens)
            matched.addAll(lcsMatched)

            // Also match unmatched tokens within the active reading frontier (prevents skipped STT glitches)
            val firstUnmatched = (0 until targetTokens.size).firstOrNull { it !in matched } ?: targetTokens.size
            val windowEnd = (firstUnmatched + spokenTokens.size + 4).coerceAtMost(targetTokens.size)
            var spokenCursor = 0
            for (tIdx in firstUnmatched until windowEnd) {
                if (tIdx in matched) continue
                val target = targetTokens[tIdx]
                var foundAt = -1
                for (sIdx in spokenCursor until spokenTokens.size) {
                    if (tokensEquivalent(target, spokenTokens[sIdx])) {
                        foundAt = sIdx
                        break
                    }
                }
                if (foundAt >= 0) {
                    matched.add(tIdx)
                    spokenCursor = foundAt + 1
                }
            }
        }

        val pct = ((matched.size * 100.0) / targetTokens.size).toInt().coerceIn(0, 100)
        return MatchProgress(
            matchedTargetIndices = matched,
            totalTargetWords = targetTokens.size,
            accuracyPct = pct,
            passed = pct >= requiredAccuracyPct
        )
    }

    /**
     * Exact-text fallback check (used only if a phone has no mic or SpeechRecognizer engine).
     */
    fun matchesTypedFallback(targetParagraph: String, typedText: String): Boolean {
        val target = tokenize(targetParagraph)
        val typed = tokenize(typedText)
        if (target.isEmpty() || typed.isEmpty()) return false
        val lcs = findOrderedMatches(target, typed)
        return lcs.size >= target.size && typed.size <= target.size + 2
    }

    private fun findOrderedMatches(target: List<String>, spoken: List<String>): Set<Int> {
        val n = target.size
        val m = spoken.size
        if (n == 0 || m == 0) return emptySet()

        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (tokensEquivalent(target[i], spoken[j])) {
                    1 + dp[i + 1][j + 1]
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val matched = HashSet<Int>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (tokensEquivalent(target[i], spoken[j])) {
                matched.add(i)
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                i++
            } else {
                j++
            }
        }
        return matched
    }

    private fun tokensEquivalent(a: String, b: String): Boolean {
        if (a == b) return true
        // Allow edit distance 1 for words length >= 5 (minor STT mishearings / US-UK spelling)
        if (a.length >= 5 && b.length >= 5 && kotlin.math.abs(a.length - b.length) <= 1) {
            return editDistanceAtMostOne(a, b)
        }
        return false
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        var i = 0
        var j = 0
        var diffs = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                if (++diffs > 1) return false
                if (a.length > b.length) i++
                else if (b.length > a.length) j++
                else {
                    i++
                    j++
                }
            }
        }
        if (i < a.length || j < b.length) diffs++
        return diffs <= 1
    }

    private fun canonicalizeToken(token: String): String = when (token) {
        "colour" -> "color"
        "favour" -> "favor"
        "honour" -> "honor"
        "realise" -> "realize"
        "organise" -> "organize"
        "centre" -> "center"
        "1" -> "one"
        "2" -> "two"
        "3" -> "three"
        "4" -> "four"
        "5" -> "five"
        "10" -> "ten"
        "15" -> "fifteen"
        "30" -> "thirty"
        "60" -> "sixty"
        else -> token
    }
}
