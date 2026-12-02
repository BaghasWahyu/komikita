package mihon.feature.library

import mihon.domain.library.model.search.AndNode
import mihon.domain.library.model.search.ComparisonQueryNode
import mihon.domain.library.model.search.EmptyQueryNode
import mihon.domain.library.model.search.FieldQueryNode
import mihon.domain.library.model.search.GeneralQueryNode
import mihon.domain.library.model.search.MangaField
import mihon.domain.library.model.search.NotNode
import mihon.domain.library.model.search.OrNode
import mihon.domain.library.model.search.QueryNode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Result of matching a query against a candidate string.
 *
 * @property score Relevance score in `(0.0, 1.0]`, where exact/prefix hits outrank subsequence and typo hits.
 * @property ranges Non-overlapping inclusive character ranges in the original text that matched the query.
 */
data class FuzzyMatch(
    val score: Double,
    val ranges: List<IntRange>,
)

/**
 * Fast, allocation-lean fuzzy string matcher combining:
 * 1. Exact substring matching (highest priority, word-boundary boosted),
 * 2. Compact/acronym subsequence matching (e.g., `"opm"` -> `"One Punch Man"`),
 * 3. Bounded Optimal String Alignment (restricted Damerau-Levenshtein) distance over words and
 *    word windows to tolerate typos and adjacent transpositions (e.g., `"one peice"` -> `"One Piece"`).
 */
object FuzzySearchMatcher {

    private const val MIN_FUZZY_LENGTH = 3
    private const val MAX_WINDOW_WORDS = 4

    fun match(text: String, query: String): FuzzyMatch? {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || text.isEmpty()) return null

        // Lowercase per char so indices stay strictly 1:1 with the original string for UI spans.
        val textChars = CharArray(text.length) { text[it].lowercaseChar() }
        val queryChars = CharArray(trimmed.length) { trimmed[it].lowercaseChar() }

        matchExactSubstring(textChars, queryChars)?.let { return it }

        if (queryChars.size < MIN_FUZZY_LENGTH || isPureNumeric(queryChars)) {
            return null
        }

        val subsequenceMatch = if (!containsWhitespace(queryChars)) {
            matchSubsequence(textChars, queryChars)
        } else {
            null
        }
        val typoMatch = matchDamerauLevenshtein(textChars, queryChars)

        return when {
            subsequenceMatch == null -> typoMatch
            typoMatch == null -> subsequenceMatch
            typoMatch.score >= subsequenceMatch.score -> typoMatch
            else -> subsequenceMatch
        }
    }

    /**
     * Computes merged, non-overlapping highlight ranges in [text] for all positive search terms
     * extracted from a structured library query or raw search string.
     */
    fun highlightRanges(text: String, terms: List<String>): List<IntRange> {
        if (text.isEmpty() || terms.isEmpty()) return emptyList()
        val collected = ArrayList<IntRange>(terms.size)
        for (term in terms) {
            match(text, term)?.ranges?.let { collected.addAll(it) }
        }
        return mergeRanges(collected)
    }

    /**
     * Extracts positive title-relevant search terms from a library [QueryNode] AST so UI highlighting
     * skips negated terms (`-foo`) and non-title filters (`author:oda`, `unread>5`).
     */
    fun extractTitleTerms(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val node = QueryNode.from(trimmed)
        val terms = ArrayList<String>(4)
        collectPositiveTitleTerms(node, negatedContext = false, out = terms)
        return terms
    }

    private fun collectPositiveTitleTerms(
        node: QueryNode,
        negatedContext: Boolean,
        out: MutableList<String>,
    ) {
        when (node) {
            is EmptyQueryNode, is ComparisonQueryNode -> Unit
            is AndNode -> node.children.forEach { collectPositiveTitleTerms(it, negatedContext, out) }
            is OrNode -> node.children.forEach { collectPositiveTitleTerms(it, negatedContext, out) }
            is NotNode -> collectPositiveTitleTerms(node.child, !negatedContext, out)
            is GeneralQueryNode -> {
                if (!(node.negated xor negatedContext) && node.value.isNotBlank()) {
                    out.add(node.value)
                }
            }
            is FieldQueryNode -> {
                if (
                    node.field == MangaField.TITLE &&
                    !(node.negated xor negatedContext) &&
                    node.value.isNotBlank()
                ) {
                    out.add(node.value)
                }
            }
        }
    }

    private fun matchExactSubstring(text: CharArray, query: CharArray): FuzzyMatch? {
        val idx = indexOfChars(text, query)
        if (idx < 0) return null

        val score = when {
            idx == 0 && query.size == text.size -> 1.0
            idx == 0 -> 0.95
            !text[idx - 1].isLetterOrDigit() -> 0.90
            else -> 0.84
        }
        return FuzzyMatch(
            score = score,
            ranges = listOf(idx until (idx + query.size)),
        )
    }

    private fun matchSubsequence(text: CharArray, query: CharArray): FuzzyMatch? {
        val qLen = query.size
        if (qLen > text.size) return null

        // Prefer word-boundary hits when aligning initials/abbreviations, falling back to first forward match.
        val positions = IntArray(qLen)
        var textIdx = 0
        var boundaryHits = 0
        var consecutiveHits = 0

        for (qi in 0 until qLen) {
            val target = query[qi]
            var foundBoundary = -1
            var foundAny = -1
            var scan = textIdx
            while (scan < text.size) {
                if (text[scan] == target) {
                    if (foundAny < 0) foundAny = scan
                    if (scan == 0 || !text[scan - 1].isLetterOrDigit()) {
                        foundBoundary = scan
                        break
                    }
                }
                scan++
            }

            val chosen = when {
                foundBoundary >= 0 && (qi == 0 || foundBoundary - textIdx <= 12) -> foundBoundary
                foundAny >= 0 -> foundAny
                else -> return null
            }

            if (chosen == 0 || !text[chosen - 1].isLetterOrDigit()) {
                boundaryHits++
            }
            if (qi > 0 && chosen == positions[qi - 1] + 1) {
                consecutiveHits++
            }
            positions[qi] = chosen
            textIdx = chosen + 1
        }

        val spanLength = positions[qLen - 1] - positions[0] + 1
        val isAcronym = boundaryHits == qLen
        val isCompactSubsequence = spanLength <= qLen * 2 && (boundaryHits >= 2 || consecutiveHits >= qLen - 2)
        if (!isAcronym && !isCompactSubsequence) {
            return null
        }

        val boundaryRatio = boundaryHits.toDouble() / qLen
        val compactness = (qLen.toDouble() / spanLength).coerceIn(0.0, 1.0)
        val score = (0.62 + 0.10 * boundaryRatio + 0.06 * compactness).coerceAtMost(0.78)
        return FuzzyMatch(
            score = score,
            ranges = positionsToRanges(positions),
        )
    }

    private fun matchDamerauLevenshtein(text: CharArray, query: CharArray): FuzzyMatch? {
        val queryWords = extractWordSpans(query)
        val textWords = extractWordSpans(text)
        if (queryWords.isEmpty() || textWords.isEmpty()) return null

        val normalizedQuery = normalizeSpacing(query)
        val maxDist = maxEditDistance(normalizedQuery.size)
        if (maxDist <= 0) return null

        val maxWindow = min(textWords.size, max(2, queryWords.size + 1).coerceAtMost(MAX_WINDOW_WORDS))
        var bestScore = 0.0
        var bestRange: IntRange? = null

        for (startWord in textWords.indices) {
            val spanStart = textWords[startWord].first
            for (wordCount in 1..maxWindow) {
                val endWord = startWord + wordCount - 1
                if (endWord >= textWords.size) break
                val spanEnd = textWords[endWord].last + 1

                val candidate = normalizeSpacing(text, spanStart, spanEnd)
                val dist = evaluateCandidateDistance(normalizedQuery, candidate, maxDist)
                if (dist in 0..maxDist) {
                    val similarity = 1.0 - (dist.toDouble() / max(normalizedQuery.size, candidate.size))
                    val prefixBoost = if (spanStart == 0) 0.04 else 0.0
                    val score = (0.45 + similarity * 0.33 + prefixBoost).coerceAtMost(0.80)
                    if (score > bestScore) {
                        bestScore = score
                        bestRange = spanStart until spanEnd
                    }
                }

                // Also evaluate a compact no-space comparison for merged typos like "onepeice" -> "One Piece".
                if (wordCount > 1 && queryWords.size == 1) {
                    val compact = stripNonAlnum(text, spanStart, spanEnd)
                    val compactDist = evaluateCandidateDistance(normalizedQuery, compact, maxDist)
                    if (compactDist in 0..maxDist) {
                        val similarity = 1.0 - (compactDist.toDouble() / max(normalizedQuery.size, compact.size))
                        val score = (0.44 + similarity * 0.32).coerceAtMost(0.78)
                        if (score > bestScore) {
                            bestScore = score
                            bestRange = spanStart until spanEnd
                        }
                    }
                }
            }
        }

        val range = bestRange ?: return null
        return FuzzyMatch(score = bestScore, ranges = listOf(range))
    }

    private fun evaluateCandidateDistance(
        query: CharArray,
        candidate: CharArray,
        maxDist: Int,
    ): Int {
        if (query.isEmpty() || candidate.isEmpty()) return Int.MAX_VALUE
        if (query.size <= 4 && !hasShortQueryAnchor(query, candidate)) {
            return Int.MAX_VALUE
        }
        val lengthDiff = abs(query.size - candidate.size)
        if (lengthDiff > maxDist) {
            // Allow prefix typo match on longer words (e.g., "narot" -> "naruto", "kagurabchi" -> "kagurabachi").
            if (candidate.size > query.size + maxDist && query.size >= 4) {
                val prefixLen = min(candidate.size, query.size + 1)
                val prefixCandidate = candidate.copyOf(prefixLen)
                return damerauLevenshteinBounded(query, prefixCandidate, maxDist)
            }
            return Int.MAX_VALUE
        }
        return damerauLevenshteinBounded(query, candidate, maxDist)
    }

    private fun hasShortQueryAnchor(query: CharArray, candidate: CharArray): Boolean {
        if (query[0] == candidate[0]) return true
        return query.size >= 2 && candidate.size >= 2 && query[0] == candidate[1] && query[1] == candidate[0]
    }

    /**
     * Optimal String Alignment (restricted Damerau-Levenshtein) distance with early exit when
     * every cell in the current row exceeds [maxDist].
     */
    internal fun damerauLevenshteinBounded(a: CharArray, b: CharArray, maxDist: Int): Int {
        val m = a.size
        val n = b.size
        if (abs(m - n) > maxDist) return maxDist + 1
        if (m == 0) return n
        if (n == 0) return m

        var prevPrev = IntArray(n + 1)
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)

        for (i in 1..m) {
            curr[0] = i
            var rowMin = curr[0]
            val ai = a[i - 1]
            for (j in 1..n) {
                val bj = b[j - 1]
                val cost = if (ai == bj) 0 else 1
                var best = min(
                    min(prev[j] + 1, curr[j - 1] + 1),
                    prev[j - 1] + cost,
                )
                if (i > 1 && j > 1 && ai == b[j - 2] && a[i - 2] == bj) {
                    best = min(best, prevPrev[j - 2] + 1)
                }
                curr[j] = best
                if (best < rowMin) rowMin = best
            }
            if (rowMin > maxDist) return maxDist + 1

            val tmp = prevPrev
            prevPrev = prev
            prev = curr
            curr = tmp
        }

        return prev[n]
    }

    private fun maxEditDistance(length: Int): Int = when {
        length < MIN_FUZZY_LENGTH -> 0
        length <= 4 -> 1
        length <= 8 -> 2
        else -> min(3, length / 4)
    }

    private fun indexOfChars(haystack: CharArray, needle: CharArray): Int {
        val limit = haystack.size - needle.size
        if (limit < 0) return -1
        val first = needle[0]
        outer@ for (i in 0..limit) {
            if (haystack[i] != first) continue
            for (j in 1 until needle.size) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun extractWordSpans(chars: CharArray): List<IntRange> {
        val spans = ArrayList<IntRange>(8)
        var start = -1
        for (i in chars.indices) {
            if (chars[i].isLetterOrDigit()) {
                if (start < 0) start = i
            } else if (start >= 0) {
                spans.add(start until i)
                start = -1
            }
        }
        if (start >= 0) {
            spans.add(start until chars.size)
        }
        return spans
    }

    private fun normalizeSpacing(chars: CharArray, start: Int = 0, end: Int = chars.size): CharArray {
        val buf = CharArray(end - start)
        var len = 0
        var lastWasSpace = true
        for (i in start until end) {
            val c = chars[i]
            if (c.isLetterOrDigit()) {
                buf[len++] = c
                lastWasSpace = false
            } else if (!lastWasSpace) {
                buf[len++] = ' '
                lastWasSpace = true
            }
        }
        if (len > 0 && buf[len - 1] == ' ') len--
        return buf.copyOf(len)
    }

    private fun stripNonAlnum(chars: CharArray, start: Int, end: Int): CharArray {
        val buf = CharArray(end - start)
        var len = 0
        for (i in start until end) {
            val c = chars[i]
            if (c.isLetterOrDigit()) {
                buf[len++] = c
            }
        }
        return buf.copyOf(len)
    }

    private fun isPureNumeric(chars: CharArray): Boolean {
        for (c in chars) {
            if (!c.isDigit() && c != '.' && c != ',') return false
        }
        return true
    }

    private fun containsWhitespace(chars: CharArray): Boolean {
        for (c in chars) {
            if (c.isWhitespace()) return true
        }
        return false
    }

    private fun positionsToRanges(positions: IntArray): List<IntRange> {
        if (positions.isEmpty()) return emptyList()
        val ranges = ArrayList<IntRange>(positions.size)
        var start = positions[0]
        var end = positions[0]
        for (i in 1 until positions.size) {
            val pos = positions[i]
            if (pos == end + 1) {
                end = pos
            } else {
                ranges.add(start..end)
                start = pos
                end = pos
            }
        }
        ranges.add(start..end)
        return ranges
    }

    private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        if (ranges.size <= 1) return ranges
        val sorted = ranges.sortedBy { it.first }
        val merged = ArrayList<IntRange>(sorted.size)
        var currentStart = sorted[0].first
        var currentEnd = sorted[0].last
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.first <= currentEnd + 1) {
                if (next.last > currentEnd) currentEnd = next.last
            } else {
                merged.add(currentStart..currentEnd)
                currentStart = next.first
                currentEnd = next.last
            }
        }
        merged.add(currentStart..currentEnd)
        return merged
    }
}
