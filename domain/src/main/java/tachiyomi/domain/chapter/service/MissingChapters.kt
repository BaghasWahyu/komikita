package tachiyomi.domain.chapter.service

import app.komikita.core.nativecore.NativeChapterEngine
import tachiyomi.domain.chapter.model.Chapter
import kotlin.math.floor

private const val NATIVE_THRESHOLD = 512
private const val MAX_CHAPTER_DOUBLE = Int.MAX_VALUE.toDouble()
private const val MAX_BITSET_WORDS = 65_536 // up to chapter 4,194,303 (512 KiB max)

fun List<Double>.missingChaptersCount(): Int {
    if (size >= NATIVE_THRESHOLD) {
        NativeChapterEngine.missingChaptersCount(this)?.let { return it }
    }
    return missingChaptersCountKotlin()
}

fun DoubleArray.missingChaptersCount(): Int {
    if (size >= NATIVE_THRESHOLD) {
        NativeChapterEngine.missingChaptersCount(this)?.let { return it }
    }
    return missingChaptersCountKotlin()
}

fun List<Double>.missingChaptersCountKotlin(): Int {
    if (isEmpty()) return 0
    if (this !is RandomAccess) {
        return toDoubleArray().missingChaptersCountKotlin()
    }
    return countMissingChapters(size) { this[it] }
}

fun DoubleArray.missingChaptersCountKotlin(): Int {
    if (isEmpty()) return 0
    return countMissingChapters(size) { this[it] }
}

private inline fun countMissingChapters(size: Int, get: (Int) -> Double): Int {
    // Missing chapters from 1..=max form a telescoping sum: max - distinctPositiveCount.
    var maxChapter = 0
    var validCount = 0
    for (index in 0 until size) {
        val number = get(index)
        if (number >= 1.0 && number <= MAX_CHAPTER_DOUBLE) {
            val chapter = number.toInt()
            if (chapter > maxChapter) maxChapter = chapter
            validCount++
        }
    }
    if (validCount == 0) return 0
    if (validCount == 1) return maxChapter - 1

    val wordCount = (maxChapter ushr 6) + 1
    if (wordCount <= MAX_BITSET_WORDS && wordCount.toLong() <= maxOf(validCount.toLong(), 128L) * 2L) {
        val bits = LongArray(wordCount)
        for (index in 0 until size) {
            val number = get(index)
            if (number >= 1.0 && number <= MAX_CHAPTER_DOUBLE) {
                val chapter = number.toInt()
                val wordIndex = chapter ushr 6
                bits[wordIndex] = bits[wordIndex] or (1L shl (chapter and 63))
            }
        }
        return maxChapter - countSetBits(bits)
    }

    val chapters = IntArray(validCount)
    var count = 0
    for (index in 0 until size) {
        val number = get(index)
        if (number >= 1.0 && number <= MAX_CHAPTER_DOUBLE) {
            chapters[count++] = number.toInt()
        }
    }
    return maxChapter - countDistinctSorted(chapters, count)
}

private fun countSetBits(bits: LongArray): Int {
    var unique = 0
    for (word in bits) {
        unique += java.lang.Long.bitCount(word)
    }
    return unique
}

private fun countDistinctSorted(chapters: IntArray, count: Int): Int {
    java.util.Arrays.sort(chapters, 0, count)
    var unique = 0
    var previous = 0
    for (index in 0 until count) {
        val current = chapters[index]
        if (current != previous) {
            unique++
            previous = current
        }
    }
    return unique
}

fun calculateChapterGap(higherChapter: Chapter?, lowerChapter: Chapter?): Int {
    if (higherChapter == null || lowerChapter == null) return 0
    if (!higherChapter.isRecognizedNumber || !lowerChapter.isRecognizedNumber) return 0
    return calculateChapterGap(higherChapter.chapterNumber, lowerChapter.chapterNumber)
}

fun calculateChapterGap(higherChapterNumber: Double, lowerChapterNumber: Double): Int {
    if (higherChapterNumber < 0.0 || lowerChapterNumber < 0.0) return 0
    return floor(higherChapterNumber).toInt() - floor(lowerChapterNumber).toInt() - 1
}
