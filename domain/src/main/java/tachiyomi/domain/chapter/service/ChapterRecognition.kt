package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

/**
 * Recognizes the volume and chapter number of chapters from their names.
 *
 * Each name is first read on its own: the volume or season is taken out, a part becomes the letter of a sub-chapter,
 * and the chapter number is the number after "ch." or else the first one left. Reading the whole chapter list then
 * fills in what single names don't tell, see [parseChapterNumbers].
 *
 * -R> = recognition conversion.
 */
object ChapterRecognition {

    private val romanNumerals = arrayOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x")
    private val chapterPrefixes = arrayOf("chapter", "chap", "ch", "episode", "ep")
    private val bonusKeywords = arrayOf("extra", "bonus", "omake", "special", "afterword", "interlude")

    /**
     * The volume and chapter number recognized for a chapter, e.g. "10.5" or "19a", `null` when there is none.
     */
    data class ChapterNumbering(val volume: String?, val chapter: String?)

    /**
     * A recognized number, with the letter of a sub-chapter like the a in 19a. Kept apart from the value so that
     * chapters can still be compared and numbered after each other.
     */
    private data class RecognizedNumber(val value: Double, val letter: Char? = null) {
        override fun toString(): String {
            val formatted = formatNumber(value)
            return if (letter != null) formatted + letter else formatted
        }

        fun toDoubleValue(): Double {
            if (letter == null) return value
            val tenths = letter - 'a' + 1
            return if (tenths in 1..9 && value == floor(value)) value + tenths / 10.0 else value
        }
    }

    /**
     * Recognizes the chapter number of a single chapter, keeping [chapterNumber] when the source gave one.
     */
    fun parseChapterNumber(
        mangaTitle: String,
        chapterName: String,
        chapterNumber: Double? = null,
    ): Double {
        if (chapterNumber != null && chapterNumber.isKnown()) return chapterNumber
        val cleaned = cleanName(mangaTitle.lowercase(), chapterName)
        return parseName(cleaned)?.toDoubleValue() ?: chapterNumber ?: -1.0
    }

    /**
     * Recognizes the numbers of [chapters], given from the most to the least recent, using the whole list for what a
     * name alone doesn't tell: numbers every similar name shares aren't the chapter number, and chapters without a
     * number are numbered after the chapters around them. Numbers and volumes the source gave are kept.
     */
    fun parseChapterNumbers(mangaTitle: String, chapters: List<Chapter>): List<ChapterNumbering> {
        val count = chapters.size
        if (count == 0) return emptyList()

        val lowerTitle = mangaTitle.lowercase()
        val names = Array(count) { cleanName(lowerTitle, chapters[it].name) }
        // Taken out before reading the names, so a number like the 2 in "Group 2 Chapter 386" can't be picked
        val sharedNumbers = findSharedNumbers(names, chapters)
        val chapterNumbers = arrayOfNulls<RecognizedNumber>(count)
        val sourceVolumes = Array(count) { chapters[it].volume?.takeIf(Chapter.numberPattern::matches) }
        // Only from the name: newer chapters may not be in a volume yet, so neighbours don't tell
        val volumes = arrayOfNulls<Double>(count)

        for (index in 0 until count) {
            val name = names[index]
            val chapter = chapters[index]
            val sourceVolume = sourceVolumes[index]
            val knownNumber = chapter.takeIf { it.chapterNumber.isKnown() }?.number?.toRecognizedNumber()
            val shared = sharedNumbers?.get(index)
            if (knownNumber != null) {
                chapterNumbers[index] = knownNumber
                volumes[index] = sourceVolume?.let(::toDouble) ?: findFirstVolume(name)
            } else if (shared == null) {
                chapterNumbers[index] = parseNameAndVolume(name, volumes, index)
                if (sourceVolume != null) volumes[index] = toDouble(sourceVolume)
            } else {
                volumes[index] = sourceVolume?.let(::toDouble) ?: findFirstVolume(name)
                chapterNumbers[index] = parseName(maskRangesWithSpaces(name, shared))
            }
        }

        fillChapterNumbers(names, chapterNumbers, volumes)
        return List(count) {
            ChapterNumbering(
                sourceVolumes[it] ?: volumes[it]?.let(::formatNumber),
                chapterNumbers[it]?.toString(),
            )
        }
    }

    /**
     * Returns [number], a number of a [ChapterNumbering], as a double. A letter only counts without decimals, from .1
     * for a up to .9 for i, e.g. 19a -R> 19.1 and 1.5a -R> 1.5.
     */
    fun toDouble(number: String): Double {
        val last = number.last()
        if (last.isLetter()) {
            val value = number.substring(0, number.length - 1).toDouble()
            val tenths = last - 'a' + 1
            return if (tenths in 1..9 && '.' !in number) value + tenths / 10.0 else value
        }
        return number.toDouble()
    }

    /** Reverse of [toDouble] save for letters, `null` for an unknown number. */
    fun fromDouble(chapterNumber: Double): String? {
        if (!chapterNumber.isFinite() || !chapterNumber.isKnown()) return null
        // BigDecimal over the shared formatter, which isn't thread-safe, rounded alike to drop float noise
        return chapterNumber.toBigDecimal().setScale(3, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
    }

    private fun String.toRecognizedNumber(): RecognizedNumber {
        val letter = last().takeIf { it.isLetter() }
        return RecognizedNumber(removeSuffix(letter?.toString() ?: "").toDouble(), letter)
    }

    /**
     * Whether the source gave a number: -1 and below mean it didn't, except -2 which some sources use on purpose.
     */
    private fun Double.isKnown(): Boolean = this == -2.0 || this > -1.0

    private fun cleanName(lowerTitle: String, chapterName: String): String {
        val lowerName = chapterName.lowercase()
        if (lowerTitle.isEmpty()) return lowerName
        val firstHit = lowerName.indexOf(lowerTitle)
        if (firstHit < 0) return lowerName
        val sb = StringBuilder(lowerName.length)
        var start = 0
        var pos = firstHit
        while (pos >= 0) {
            sb.append(lowerName, start, pos)
            start = pos + lowerTitle.length
            pos = lowerName.indexOf(lowerTitle, start)
        }
        sb.append(lowerName, start, lowerName.length)
        return sb.toString()
    }

    /**
     * Replaces non-overlapping ascending [ranges] (packed `[start0, end0, ...]`) with single spaces.
     */
    private fun maskRangesWithSpaces(name: String, ranges: IntArray): String {
        val sb = StringBuilder(name.length)
        var cursor = 0
        var i = 0
        while (i < ranges.size) {
            val start = ranges[i]
            val end = ranges[i + 1]
            if (start > cursor) {
                sb.append(name, cursor, start)
            }
            sb.append(' ')
            cursor = end
            i += 2
        }
        if (cursor < name.length) {
            sb.append(name, cursor, name.length)
        }
        return sb.toString()
    }

    /**
     * Finds the numbers that are the same in every name of a group of at least three names that only differ in their
     * numbers, e.g. the 2 in "Group 2 Chapter 385". Chapters with a number from the source are left out.
     */
    private fun findSharedNumbers(names: Array<String>, chapters: List<Chapter>): Array<IntArray?>? {
        var unknownCount = 0
        for (index in chapters.indices) {
            if (!chapters[index].chapterNumber.isKnown()) unknownCount++
        }
        if (unknownCount < 3) return null

        // Single pass per unknown chapter: extract numeric spans and build the `#`-placeholder template simultaneously.
        val spansByIndex = arrayOfNulls<IntArray>(names.size)
        val groups = HashMap<String, IntList>()
        val templateBuilder = StringBuilder()

        for (index in names.indices) {
            if (chapters[index].chapterNumber.isKnown()) continue
            val name = names[index]
            val spans = scanSimpleNumbers(name, templateBuilder)
            spansByIndex[index] = spans
            val template = templateBuilder.toString()
            groups.getOrPut(template) { IntList() }.add(index)
        }

        var sharedNumbers: Array<IntArray?>? = null
        for (group in groups.values) {
            // Fewer names could share a number by chance
            if (group.size < 3) continue
            val firstIdx = group[0]
            val firstName = names[firstIdx]
            val firstSpans = spansByIndex[firstIdx] ?: continue
            val slotCount = firstSpans.size ushr 1
            if (slotCount == 0) continue

            var sharedMaskCount = 0
            var otherCount = 0
            val sharedSlotFlags = BooleanArray(slotCount)

            for (slot in 0 until slotCount) {
                val start0 = firstSpans[slot shl 1]
                val end0 = firstSpans[(slot shl 1) + 1]
                val len0 = end0 - start0
                var allEqual = true
                for (g in 1 until group.size) {
                    val idx = group[g]
                    val otherSpans = spansByIndex[idx]!!
                    val s = otherSpans[slot shl 1]
                    val e = otherSpans[(slot shl 1) + 1]
                    if (e - s != len0 || !firstName.regionMatches(start0, names[idx], s, len0)) {
                        allEqual = false
                        break
                    }
                }
                if (allEqual) {
                    sharedSlotFlags[slot] = true
                    sharedMaskCount++
                } else {
                    otherCount++
                }
            }

            // Something has to be left to tell the chapters apart
            if (otherCount == 0 || sharedMaskCount == 0) continue

            // Parts of a chapter share its number, e.g. the 5 of "Chapter 5 Part 1" and "Chapter 5 Part 2"
            var removableCount = 0
            for (slot in 0 until slotCount) {
                if (sharedSlotFlags[slot]) {
                    val slotStart = firstSpans[slot shl 1]
                    if (hasChapterPrefixBefore(firstName, slotStart)) {
                        sharedSlotFlags[slot] = false
                    } else {
                        removableCount++
                    }
                }
            }
            if (removableCount == 0) continue

            val out = sharedNumbers ?: arrayOfNulls<IntArray>(names.size).also { sharedNumbers = it }
            for (g in 0 until group.size) {
                val idx = group[g]
                val spans = spansByIndex[idx]!!
                val ranges = IntArray(removableCount shl 1)
                var write = 0
                for (slot in 0 until slotCount) {
                    if (sharedSlotFlags[slot]) {
                        ranges[write++] = spans[slot shl 1]
                        ranges[write++] = spans[(slot shl 1) + 1]
                    }
                }
                out[idx] = ranges
            }
        }
        return sharedNumbers
    }

    /**
     * Scans all `[0-9]+(?:\.[0-9]+)?` spans in [name] in a single pass, writing the `#`-masked template into [templateOut].
     */
    private fun scanSimpleNumbers(name: String, templateOut: StringBuilder): IntArray {
        templateOut.setLength(0)
        val len = name.length
        var spans: IntArray? = null
        var spanCount = 0
        var i = 0
        while (i < len) {
            val ch = name[i]
            if (ch in '0'..'9') {
                val start = i
                i++
                while (i < len && name[i] in '0'..'9') i++
                if (i + 1 < len && name[i] == '.' && name[i + 1] in '0'..'9') {
                    i += 2
                    while (i < len && name[i] in '0'..'9') i++
                }
                val arr = spans?.let {
                    if (spanCount + 2 > it.size) it.copyOf(it.size * 2) else it
                } ?: IntArray(8)
                arr[spanCount++] = start
                arr[spanCount++] = i
                spans = arr
                templateOut.append('#')
            } else {
                templateOut.append(ch)
                i++
            }
        }
        return if (spans == null) {
            IntArray(0)
        } else if (spanCount == spans.size) {
            spans
        } else {
            spans.copyOf(spanCount)
        }
    }

    /**
     * Checks `(?:\b(?:ch|chap|chapter|ep|episode)\.? *|#)$` immediately before [pos] without substring allocation.
     */
    private fun hasChapterPrefixBefore(name: String, pos: Int): Boolean {
        if (pos <= 0) return false
        if (name[pos - 1] == '#') return true
        var end = pos
        while (end > 0 && name[end - 1] == ' ') end--
        if (end > 0 && name[end - 1] == '.') end--
        if (end <= 0) return false
        for (prefix in chapterPrefixes) {
            val start = end - prefix.length
            if (start >= 0 &&
                (start == 0 || !isWordChar(name[start - 1])) &&
                name.regionMatches(start, prefix, 0, prefix.length)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Numbers runs of chapters without a number after the chapters around them, only within a volume since chapter
     * numbers may start over in the next one:
     * - between two chapters, the missing whole numbers when they fit, e.g. 2, ?, 4 -R> 3, or else 10, ?, 11 -R> 10.5
     * - after the newest chapter, only bonus chapters, e.g. 100, Afterword -R> 100.5
     * - before the oldest chapter, only a prologue, which gets 0, and volume 0 when the chapter after it has a volume
     */
    private fun fillChapterNumbers(
        names: Array<String>,
        chapterNumbers: Array<RecognizedNumber?>,
        volumes: Array<Double?>,
    ) {
        var start = 0
        val size = chapterNumbers.size
        while (start < size) {
            if (chapterNumbers[start] != null) {
                start++
                continue
            }
            var end = start + 1
            while (end < size && chapterNumbers[end] == null) end++
            val run = start until end
            start = end

            // A -2 from the source says nothing about where a chapter is, so it can't be numbered after
            val newer = chapterNumbers.getOrNull(run.first - 1)?.takeIf { it.value >= 0 }
            val older = chapterNumbers.getOrNull(run.last + 1)?.takeIf { it.value >= 0 }
            val olderVolume = volumes.getOrNull(run.last + 1)
            var bonuses = 0
            for (idx in run) {
                if (containsBonusKeyword(names[idx])) bonuses++
            }

            when {
                newer != null && older != null -> {
                    val isSameVolume = volumes[run.first - 1] == olderVolume && volumes.isWithinVolume(run, olderVolume)
                    // Out of order chapters tell nothing about the ones between them
                    if (newer.value <= older.value || !isSameVolume) continue
                    val isWhole = newer.letter == null && older.letter == null &&
                        newer.value % 1.0 == 0.0 && older.value % 1.0 == 0.0
                    val runCount = run.last - run.first + 1
                    // Bonus chapters aren't missing chapters even when they would fit, e.g. 2, Bonus, 4 -R> 2.5
                    if (bonuses == 0 && isWhole && newer.value - older.value - 1 == runCount.toDouble()) {
                        for (idx in run) {
                            chapterNumbers[idx] = RecognizedNumber(older.value + (run.last + 1 - idx))
                        }
                    } else {
                        // Never past the next whole number, which may still be a chapter to come
                        chapterNumbers.fillBetween(run, older.value, minOf(newer.value, floor(older.value) + 1))
                    }
                }
                older != null -> {
                    val runCount = run.last - run.first + 1
                    // Newer chapters without a number may as well be announcements
                    if (bonuses < runCount || !volumes.isWithinVolume(run, olderVolume)) continue
                    chapterNumbers.fillBetween(run, older.value, floor(older.value) + 1)
                }
                // When the first chapter is already 0, that's the prologue
                newer != null && newer.value > 0 -> {
                    for (idx in run) {
                        if (containsPrologueKeyword(names[idx])) {
                            chapterNumbers[idx] = RecognizedNumber(0.0)
                            if (volumes[idx] == null && volumes[run.first - 1] != null) volumes[idx] = 0.0
                        }
                    }
                }
            }
        }
    }

    /**
     * Whether the chapters of [run] are in no volume or in [volume], the one of the chapters their numbers come from.
     */
    private fun Array<Double?>.isWithinVolume(run: IntRange, volume: Double?): Boolean {
        for (idx in run) {
            val v = this[idx]
            if (v != null && v != volume) return false
        }
        return true
    }

    /**
     * Numbers [run] between [lower] and [upper], the least recent getting the lowest: .5, .6 and so on after the whole
     * number, e.g. 10, ?, ?, 11 -R> 10.5, 10.6, or evenly spread when those don't fit.
     */
    private fun Array<RecognizedNumber?>.fillBetween(run: IntRange, lower: Double, upper: Double) {
        val runCount = run.last - run.first + 1
        val floorLower = floor(lower)
        val tenths = DoubleArray(5)
        var tenthCount = 0
        for (d in 5..9) {
            val candidate = floorLower + d / 10.0
            if (candidate > lower && candidate < upper) {
                tenths[tenthCount++] = candidate
            }
        }
        if (tenthCount >= runCount) {
            // Rounded since tenths can't be exact doubles, e.g. 10 + 0.6
            var idx = 0
            for (chapter in run.last downTo run.first) {
                this[chapter] = RecognizedNumber(round(tenths[idx++] * 10) / 10)
            }
            return
        }
        // Tenths run out after e.g. a 2.9 or past five chapters, and the chapters still have to fit below upper
        val step = (upper - lower) / (runCount + 1)
        for (chapter in run) {
            this[chapter] = RecognizedNumber(round((lower + step * (run.last + 1 - chapter)) * 1000) / 1000)
        }
    }

    private fun parseNameAndVolume(
        name: String,
        volumes: Array<Double?>,
        index: Int,
    ): RecognizedNumber? {
        val withoutVolume = stripVolumes(name) { firstVolume ->
            volumes[index] = firstVolume
        }
        return parseNameWithoutVolume(withoutVolume)
    }

    /**
     * Returns the chapter number in [name], a chapter name with the manga title removed, or `null` if it has none. A
     * part after the chapter number becomes its letter, e.g. Chapter 1.5 Part I -R> 1.5a.
     */
    private fun parseName(name: String): RecognizedNumber? {
        // The volume can't also be the chapter number
        val withoutVolume = stripVolumes(name, null)
        return parseNameWithoutVolume(withoutVolume)
    }

    private fun parseNameWithoutVolume(withoutVolume: String): RecognizedNumber? {
        val partMatch = findPart(withoutVolume)
        if (partMatch != null) {
            val withoutPart = buildString(withoutVolume.length - (partMatch.end - partMatch.start)) {
                append(withoutVolume, 0, partMatch.start)
                append(withoutVolume, partMatch.end, withoutVolume.length)
            }
            parseNumber(withoutPart)?.let { number ->
                // A letter written in the number is what the source numbers the chapter by
                return if (number.letter == null) number.copy(letter = partMatch.letter) else number
            }
        }
        // Without another number, e.g. "Part 3", the part is the chapter number
        return parseNumber(withoutVolume)
    }

    /**
     * Single-pass scanner for `\b(?:(?:vol(?:ume)?|season)[^a-z0-9]? *|[vs]\.?)([0-9]+(?:\.[0-9]+)?)\b`.
     * Replaces all matches with `" "` and reports the first captured volume number to [onFirstVolume].
     */
    private inline fun stripVolumes(name: String, noinline onFirstVolume: ((Double) -> Unit)?): String {
        val len = name.length
        var sb: StringBuilder? = null
        var copyStart = 0
        var firstReported = false
        var i = 0

        while (i < len) {
            val ch = name[i]
            if ((ch == 'v' || ch == 's') && (i == 0 || !isWordChar(name[i - 1]))) {
                val match = matchVolumeAt(name, i)
                if (match != null) {
                    if (!firstReported) {
                        firstReported = true
                        onFirstVolume?.invoke(parseDecimalSlice(name, match.numStart, match.end))
                    }
                    val out = sb ?: StringBuilder(len).also { sb = it }
                    out.append(name, copyStart, i)
                    out.append(' ')
                    copyStart = match.end
                    i = match.end
                    continue
                }
            }
            i++
        }

        val out = sb ?: return name
        out.append(name, copyStart, len)
        return out.toString()
    }

    private fun findFirstVolume(name: String): Double? {
        val len = name.length
        var i = 0
        while (i < len) {
            val ch = name[i]
            if ((ch == 'v' || ch == 's') && (i == 0 || !isWordChar(name[i - 1]))) {
                val match = matchVolumeAt(name, i)
                if (match != null) {
                    return parseDecimalSlice(name, match.numStart, match.end)
                }
            }
            i++
        }
        return null
    }

    private class VolumeMatch(val numStart: Int, val end: Int)

    private fun matchVolumeAt(s: String, start: Int): VolumeMatch? {
        val len = s.length
        val c = s[start]
        if (c == 'v') {
            if (s.regionMatches(start, "volume", 0, 6)) {
                matchLongVolumeSuffix(s, start + 6)?.let { return it }
            }
            if (s.regionMatches(start, "vol", 0, 3)) {
                matchLongVolumeSuffix(s, start + 3)?.let { return it }
            }
            return matchShortVolumeSuffix(s, start + 1, len)
        }
        if (c == 's') {
            if (s.regionMatches(start, "season", 0, 6)) {
                matchLongVolumeSuffix(s, start + 6)?.let { return it }
            }
            return matchShortVolumeSuffix(s, start + 1, len)
        }
        return null
    }

    /** Matches `[^a-z0-9]? *([0-9]+(?:\.[0-9]+)?)\b` after `vol`, `volume`, or `season`. */
    private fun matchLongVolumeSuffix(s: String, afterKeyword: Int): VolumeMatch? {
        val len = s.length
        if (afterKeyword >= len) return null
        var p = afterKeyword
        val first = s[p]
        if (first !in 'a'..'z' && first !in '0'..'9') {
            p++
        }
        while (p < len && s[p] == ' ') p++
        return matchBoundedDecimalAt(s, p)
    }

    /** Matches `\.?([0-9]+(?:\.[0-9]+)?)\b` after `v` or `s`. */
    private fun matchShortVolumeSuffix(s: String, afterChar: Int, len: Int): VolumeMatch? {
        var p = afterChar
        if (p < len && s[p] == '.') p++
        return matchBoundedDecimalAt(s, p)
    }

    private fun matchBoundedDecimalAt(s: String, start: Int): VolumeMatch? {
        val len = s.length
        if (start >= len || s[start] !in '0'..'9') return null
        var p = start + 1
        while (p < len && s[p] in '0'..'9') p++
        if (p + 1 < len && s[p] == '.' && s[p + 1] in '0'..'9') {
            p += 2
            while (p < len && s[p] in '0'..'9') p++
        }
        if (p < len && isWordChar(s[p])) return null
        return VolumeMatch(start, p)
    }

    private class PartMatch(val start: Int, val end: Int, val letter: Char)

    /** Matches `\bpart\.? *([0-9]+|i{1,3}|iv|vi{0,3}|ix|x)\b` and converts the part number (1..26) to 'a'..'z'. */
    private fun findPart(s: String): PartMatch? {
        val len = s.length
        var i = 0
        while (i + 4 < len) {
            if (s[i] == 'p' &&
                (i == 0 || !isWordChar(s[i - 1])) &&
                s.regionMatches(i, "part", 0, 4)
            ) {
                var p = i + 4
                if (p < len && s[p] == '.') p++
                while (p < len && s[p] == ' ') p++
                if (p < len) {
                    val valueStart = p
                    val ch = s[p]
                    if (ch in '0'..'9') {
                        while (p < len && s[p] in '0'..'9') p++
                        if (p == len || !isWordChar(s[p])) {
                            val num = parseSmallInt(s, valueStart, p)
                            if (num in 1..26) {
                                return PartMatch(i, p, 'a' + num - 1)
                            }
                            // Regex matched a part outside 1..26; stop at first match just like Regex.find.
                            return null
                        }
                    } else if (ch == 'i' || ch == 'v' || ch == 'x') {
                        while (p < len && isWordChar(s[p])) p++
                        val romanVal = matchRomanNumeral(s, valueStart, p)
                        if (romanVal in 1..26) {
                            return PartMatch(i, p, 'a' + romanVal - 1)
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun matchRomanNumeral(s: String, start: Int, end: Int): Int {
        val tokenLen = end - start
        if (tokenLen !in 1..4) return -1
        for (idx in romanNumerals.indices) {
            val numeral = romanNumerals[idx]
            if (numeral.length == tokenLen && s.regionMatches(start, numeral, 0, tokenLen)) {
                return idx + 1
            }
        }
        return -1
    }

    /**
     * Returns the number after "ch." or else the first one, leaving out version tags when there are several.
     */
    private fun parseNumber(name: String): RecognizedNumber? {
        val buf = normalizeForNumberScan(name)
        val len = buf.size
        if (len == 0) return null

        val firstEnd = findNumberTokenEnd(buf, len, 0)
        if (firstEnd == null) return null

        // Fast path: check if a second number exists before stripping unwanted version tags.
        val hasSecond = findNextDigit(buf, len, firstEnd.end) >= 0
        if (!hasSecond) {
            return decodeNumberToken(buf, firstEnd.start, firstEnd.wholeEnd, firstEnd.decEnd, firstEnd.end)
        }

        val cleanedLen = stripUnwantedTagsInPlace(buf, len)
        // Prefer the number immediately following `ch. *` (lookbehind `(?<=ch\.) *`).
        findBasicChapterNumber(buf, cleanedLen)?.let { return it }
        val firstAfterStrip = findNumberTokenEnd(buf, cleanedLen, 0) ?: return null
        return decodeNumberToken(
            buf,
            firstAfterStrip.start,
            firstAfterStrip.wholeEnd,
            firstAfterStrip.decEnd,
            firstAfterStrip.end,
        )
    }

    /**
     * Trims, converts `,` and `-` to `.`, and removes single whitespace before `extra`/`special`/`omake` in one pass.
     */
    private fun normalizeForNumberScan(name: String): CharArray {
        var start = 0
        var end = name.length
        while (start < end && name[start].isWhitespace()) start++
        while (end > start && name[end - 1].isWhitespace()) end--
        val trimmedLen = end - start
        if (trimmedLen == 0) return CharArray(0)

        val out = CharArray(trimmedLen)
        var write = 0
        var i = start
        while (i < end) {
            val raw = name[i]
            val c = when (raw) {
                ',', '-' -> '.'
                else -> raw
            }
            if (isAsciiSpace(c) && startsWithBonusTag(name, i + 1, end)) {
                i++
                continue
            }
            out[write++] = c
            i++
        }
        return if (write == out.size) out else out.copyOf(write)
    }

    private fun startsWithBonusTag(s: String, pos: Int, end: Int): Boolean {
        val rem = end - pos
        if (rem < 5) return false
        return when (s[pos]) {
            'e' -> s.regionMatches(pos, "extra", 0, 5)
            'o' -> s.regionMatches(pos, "omake", 0, 5)
            's' -> rem >= 7 && s.regionMatches(pos, "special", 0, 7)
            else -> false
        }
    }

    /**
     * Removes `\b(?:ver|version)[^a-z]?[0-9]+` matches in-place inside [buf] and returns the compacted length.
     */
    private fun stripUnwantedTagsInPlace(buf: CharArray, len: Int): Int {
        var read = 0
        var write = 0
        while (read < len) {
            if (buf[read] == 'v' && (read == 0 || !isWordChar(buf[read - 1]))) {
                val afterKw = when {
                    matchesChars(buf, len, read, "version") -> read + 7
                    matchesChars(buf, len, read, "ver") -> read + 3
                    else -> -1
                }
                if (afterKw >= 0 && afterKw < len) {
                    var p = afterKw
                    val ch = buf[p]
                    if (ch !in 'a'..'z' && ch !in '0'..'9') {
                        p++
                    }
                    if (p < len && buf[p] in '0'..'9') {
                        while (p < len && buf[p] in '0'..'9') p++
                        read = p
                        continue
                    }
                }
            }
            buf[write++] = buf[read++]
        }
        return write
    }

    /** Matches `(?<=ch\.) *([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?` in [buf]. */
    private fun findBasicChapterNumber(buf: CharArray, len: Int): RecognizedNumber? {
        var i = 0
        while (i + 3 < len) {
            if (buf[i] == 'c' && buf[i + 1] == 'h' && buf[i + 2] == '.') {
                var p = i + 3
                while (p < len && buf[p] == ' ') p++
                if (p < len && buf[p] in '0'..'9') {
                    val tok = parseNumberTokenAt(buf, len, p)
                    return decodeNumberToken(buf, tok.start, tok.wholeEnd, tok.decEnd, tok.end)
                }
            }
            i++
        }
        return null
    }

    private class NumberToken(val start: Int, val wholeEnd: Int, val decEnd: Int, val end: Int)

    private fun findNextDigit(buf: CharArray, len: Int, from: Int): Int {
        var i = from
        while (i < len) {
            if (buf[i] in '0'..'9') return i
            i++
        }
        return -1
    }

    private fun findNumberTokenEnd(buf: CharArray, len: Int, from: Int): NumberToken? {
        val digitPos = findNextDigit(buf, len, from)
        if (digitPos < 0) return null
        return parseNumberTokenAt(buf, len, digitPos)
    }

    /** Parses `([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?` starting at a known digit [start]. */
    private fun parseNumberTokenAt(buf: CharArray, len: Int, start: Int): NumberToken {
        var p = start + 1
        while (p < len && buf[p] in '0'..'9') p++
        val wholeEnd = p

        var decEnd = wholeEnd
        if (p + 1 < len && buf[p] == '.' && buf[p + 1] in '0'..'9') {
            p += 2
            while (p < len && buf[p] in '0'..'9') p++
            decEnd = p
        }

        var end = decEnd
        if (p < len) {
            if (buf[p] in 'a'..'z') {
                p++
                while (p < len && buf[p] in 'a'..'z') p++
                end = p
            } else if (buf[p] == '.' && p + 1 < len && buf[p + 1] in 'a'..'z') {
                p += 2
                while (p < len && buf[p] in 'a'..'z') p++
                end = p
            }
        }
        return NumberToken(start, wholeEnd, decEnd, end)
    }

    /**
     * Example: 12.5 -R> 12.5, 12.extra -R> 12.99, 12.a -R> 12a
     */
    private fun decodeNumberToken(
        buf: CharArray,
        start: Int,
        wholeEnd: Int,
        decEnd: Int,
        end: Int,
    ): RecognizedNumber {
        val whole = parseDoubleDigits(buf, start, wholeEnd)
        val hasDecimal = decEnd > wholeEnd
        val value = if (hasDecimal) whole + parseFractionDigits(buf, wholeEnd + 1, decEnd) else whole
        if (end == decEnd) return RecognizedNumber(value)

        val alphaStart = if (buf[decEnd] == '.') decEnd + 1 else decEnd
        val alphaLen = end - alphaStart
        if (!hasDecimal && alphaLen >= 5) {
            if (containsChars(buf, alphaStart, end, "extra")) return RecognizedNumber(value + 0.99)
            if (containsChars(buf, alphaStart, end, "omake")) return RecognizedNumber(value + 0.98)
            if (containsChars(buf, alphaStart, end, "special")) return RecognizedNumber(value + 0.97)
        }
        // Only up to i, like the decimals they used to stand for, since others are rather words like 5v2
        val letter = if (alphaLen == 1 && buf[alphaStart] in 'a'..'i') buf[alphaStart] else null
        return RecognizedNumber(value, letter)
    }

    /** Matches `\b(?:extra|bonus|omake|special|side ?story|afterword|interlude)`. */
    private fun containsBonusKeyword(s: String): Boolean {
        val len = s.length
        var i = 0
        while (i < len) {
            if (i == 0 || !isWordChar(s[i - 1])) {
                val c = s[i]
                if (c == 's' && s.regionMatches(i, "side", 0, 4)) {
                    var p = i + 4
                    if (p < len && s[p] == ' ') p++
                    if (s.regionMatches(p, "story", 0, 5)) return true
                }
                for (kw in bonusKeywords) {
                    if (c == kw[0] && s.regionMatches(i, kw, 0, kw.length)) return true
                }
            }
            i++
        }
        return false
    }

    /** Matches `\b(?:prologue|one.?shot|pilot)\b`. */
    private fun containsPrologueKeyword(s: String): Boolean {
        val len = s.length
        var i = 0
        while (i < len) {
            if (i == 0 || !isWordChar(s[i - 1])) {
                when (s[i]) {
                    'p' -> {
                        if (s.regionMatches(i, "prologue", 0, 8) && (i + 8 == len || !isWordChar(s[i + 8]))) {
                            return true
                        }
                        if (s.regionMatches(i, "pilot", 0, 5) && (i + 5 == len || !isWordChar(s[i + 5]))) {
                            return true
                        }
                    }
                    'o' -> {
                        if (s.regionMatches(i, "one", 0, 3)) {
                            var p = i + 3
                            if (p < len && s[p] != '\n' && s[p] != '\r' && !s.regionMatches(p, "shot", 0, 4)) {
                                p++
                            }
                            if (s.regionMatches(p, "shot", 0, 4) && (p + 4 == len || !isWordChar(s[p + 4]))) {
                                return true
                            }
                        }
                    }
                }
            }
            i++
        }
        return false
    }

    private fun isWordChar(c: Char): Boolean = c in 'a'..'z' || c in '0'..'9' || c == '_'

    private fun isAsciiSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

    private fun matchesChars(buf: CharArray, len: Int, offset: Int, target: String): Boolean {
        val tLen = target.length
        if (offset + tLen > len) return false
        for (i in 0 until tLen) {
            if (buf[offset + i] != target[i]) return false
        }
        return true
    }

    private fun containsChars(buf: CharArray, start: Int, end: Int, needle: String): Boolean {
        val nLen = needle.length
        val limit = end - nLen
        val first = needle[0]
        var i = start
        while (i <= limit) {
            if (buf[i] == first) {
                var matched = true
                for (j in 1 until nLen) {
                    if (buf[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) return true
            }
            i++
        }
        return false
    }

    private fun parseSmallInt(s: String, start: Int, end: Int): Int {
        var value = 0
        for (i in start until end) {
            value = value * 10 + (s[i] - '0')
            if (value > 100) return -1
        }
        return value
    }

    private fun parseDecimalSlice(s: String, start: Int, end: Int): Double {
        var dot = -1
        for (i in start until end) {
            if (s[i] == '.') {
                dot = i
                break
            }
        }
        if (dot < 0) {
            return parseWholeSlice(s, start, end)
        }
        return parseWholeSlice(s, start, dot) + parseFractionSlice(s, dot + 1, end)
    }

    private fun parseWholeSlice(s: String, start: Int, end: Int): Double {
        val count = end - start
        if (count <= 15) {
            var acc = 0L
            for (i in start until end) {
                acc = acc * 10L + (s[i] - '0')
            }
            return acc.toDouble()
        }
        return s.substring(start, end).toDouble()
    }

    private fun parseFractionSlice(s: String, start: Int, end: Int): Double {
        val count = end - start
        if (count <= 9) {
            var acc = 0L
            var div = 1.0
            for (i in start until end) {
                acc = acc * 10L + (s[i] - '0')
                div *= 10.0
            }
            return acc / div
        }
        return ("0." + s.substring(start, end)).toDouble()
    }

    private fun parseDoubleDigits(buf: CharArray, start: Int, end: Int): Double {
        val count = end - start
        if (count <= 15) {
            var acc = 0L
            for (i in start until end) {
                acc = acc * 10L + (buf[i] - '0')
            }
            return acc.toDouble()
        }
        return String(buf, start, count).toDouble()
    }

    private fun parseFractionDigits(buf: CharArray, start: Int, end: Int): Double {
        val count = end - start
        if (count <= 9) {
            var acc = 0L
            var div = 1.0
            for (i in start until end) {
                acc = acc * 10L + (buf[i] - '0')
                div *= 10.0
            }
            return acc / div
        }
        return String(buf, start - 1, count + 1).toDouble()
    }

    /**
     * Thread-safe equivalent of `DecimalFormat("#.###", ROOT)` without trailing zeros.
     */
    private fun formatNumber(value: Double): String {
        if (!value.isFinite()) return value.toString()
        val absVal = abs(value)
        if (absVal < 1_000_000_000_000.0) {
            val scaled = Math.rint(value * 1000.0).toLong()
            if (scaled == 0L) return "0"
            val negative = scaled < 0L
            val absScaled = if (negative) -scaled else scaled
            val whole = absScaled / 1000L
            val frac = (absScaled % 1000L).toInt()
            if (frac == 0) {
                return if (negative) "-$whole" else whole.toString()
            }
            val sb = StringBuilder(16)
            if (negative) sb.append('-')
            sb.append(whole).append('.')
            val d1 = frac / 100
            val d2 = (frac / 10) % 10
            val d3 = frac % 10
            sb.append(('0'.code + d1).toChar())
            if (d2 != 0 || d3 != 0) {
                sb.append(('0'.code + d2).toChar())
                if (d3 != 0) {
                    sb.append(('0'.code + d3).toChar())
                }
            }
            return sb.toString()
        }
        return value.toString()
    }

    private class IntList(initialCapacity: Int = 4) {
        private var data = IntArray(initialCapacity)
        var size: Int = 0
            private set

        fun add(value: Int) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        operator fun get(index: Int): Int = data[index]
    }
}
