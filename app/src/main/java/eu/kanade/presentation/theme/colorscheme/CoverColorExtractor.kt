package eu.kanade.presentation.theme.colorscheme

import androidx.compose.ui.graphics.Color
import java.util.PriorityQueue

/**
 * Extracted color summary for a manga cover image.
 *
 * @property seedColor Dominant accent color suitable for generating a Material 3 scheme.
 * @property isChromatic False when the cover is mostly grayscale/monochrome.
 * @property averageLuminance Mean WCAG 2.1 relative luminance across opaque pixels (`0.0..1.0`).
 * @property bottomLuminance Mean WCAG 2.1 relative luminance across the bottom third of the cover.
 */
internal data class CoverPalette(
    val seedColor: Color,
    val isChromatic: Boolean,
    val averageLuminance: Double,
    val bottomLuminance: Double,
)

/**
 * Extracts a representative seed color and luminance statistics from a downsampled ARGB image
 * using 5-bit RGB histogram binning, median-cut color quantization, and chroma-population scoring.
 */
internal object CoverColorExtractor {

    private const val CHANNEL_BITS = 5
    private const val CHANNEL_SHIFT = 8 - CHANNEL_BITS
    private const val CHANNEL_MASK = (1 shl CHANNEL_BITS) - 1
    private const val HISTOGRAM_SIZE = 1 shl (CHANNEL_BITS * 3)
    private const val MIN_OPAQUE_ALPHA = 128

    private const val DEFAULT_MAX_COLORS = 16
    private const val MIN_CHROMA = 0.14f
    private const val MIN_SATURATION = 0.18f
    private const val MIN_VALUE = 0.14f
    private const val MAX_WHITE_VALUE = 0.96f
    private const val MAX_WHITE_SATURATION = 0.15f

    fun extract(
        pixels: IntArray,
        width: Int,
        height: Int,
        maxColors: Int = DEFAULT_MAX_COLORS,
    ): CoverPalette? {
        if (pixels.isEmpty() || width <= 0 || height <= 0 || maxColors <= 0) return null

        val pixelCount = minOf(pixels.size, width * height)
        val bottomStartRow = (height * 2) / 3
        val bottomStartIndex = bottomStartRow * width

        val histogram = IntArray(HISTOGRAM_SIZE)
        val uniqueKeys = IntArray(minOf(pixelCount, HISTOGRAM_SIZE))
        var uniqueCount = 0
        var opaqueCount = 0
        var totalLum = 0.0
        var bottomCount = 0
        var bottomLum = 0.0

        for (index in 0 until pixelCount) {
            val argb = pixels[index]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < MIN_OPAQUE_ALPHA) continue

            val lum = ColorContrast.relativeLuminanceArgb(argb)
            totalLum += lum
            opaqueCount++
            if (index >= bottomStartIndex) {
                bottomLum += lum
                bottomCount++
            }

            val r = ((argb ushr 16) and 0xFF) ushr CHANNEL_SHIFT
            val g = ((argb ushr 8) and 0xFF) ushr CHANNEL_SHIFT
            val b = (argb and 0xFF) ushr CHANNEL_SHIFT
            val key = packKey(r, g, b)
            if (histogram[key] == 0) {
                uniqueKeys[uniqueCount++] = key
            }
            histogram[key]++
        }

        if (opaqueCount == 0 || uniqueCount == 0) return null

        val avgLuminance = totalLum / opaqueCount
        val avgBottomLuminance = if (bottomCount > 0) bottomLum / bottomCount else avgLuminance

        val clusters = if (uniqueCount <= maxColors) {
            ArrayList<ColorCluster>(uniqueCount).apply {
                for (i in 0 until uniqueCount) {
                    val key = uniqueKeys[i]
                    add(
                        ColorCluster(
                            r = expandChannel(unpackR(key)),
                            g = expandChannel(unpackG(key)),
                            b = expandChannel(unpackB(key)),
                            population = histogram[key],
                        ),
                    )
                }
            }
        } else {
            quantizeMedianCut(uniqueKeys, uniqueCount, histogram, maxColors)
        }

        return selectBestSeed(
            clusters = clusters,
            totalPopulation = opaqueCount,
            averageLuminance = avgLuminance,
            bottomLuminance = avgBottomLuminance,
        )
    }

    private fun quantizeMedianCut(
        keys: IntArray,
        uniqueCount: Int,
        histogram: IntArray,
        maxColors: Int,
    ): List<ColorCluster> {
        val queue = PriorityQueue<ColorBox>(maxColors) { a, b ->
            b.priority.compareTo(a.priority)
        }
        queue.add(ColorBox(keys, histogram, lower = 0, upper = uniqueCount - 1))

        while (queue.size < maxColors) {
            val box = queue.poll() ?: break
            if (!box.canSplit()) {
                queue.add(box)
                break
            }
            val splitIndex = box.findSplitPoint()
            if (splitIndex <= box.lower || splitIndex > box.upper) {
                queue.add(box)
                break
            }
            queue.add(ColorBox(keys, histogram, box.lower, splitIndex - 1))
            queue.add(ColorBox(keys, histogram, splitIndex, box.upper))
        }

        return queue.map { it.toCluster() }
    }

    private fun selectBestSeed(
        clusters: List<ColorCluster>,
        totalPopulation: Int,
        averageLuminance: Double,
        bottomLuminance: Double,
    ): CoverPalette {
        var bestChromaticCluster: ColorCluster? = null
        var bestChromaticScore = Float.NEGATIVE_INFINITY
        var mostPopulousCluster = clusters.first()

        for (cluster in clusters) {
            if (cluster.population > mostPopulousCluster.population) {
                mostPopulousCluster = cluster
            }

            val r = cluster.r / 255f
            val g = cluster.g / 255f
            val b = cluster.b / 255f
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val chroma = max - min
            val saturation = if (max > 0f) chroma / max else 0f

            if (chroma < MIN_CHROMA || saturation < MIN_SATURATION) continue
            if (max < MIN_VALUE) continue
            if (max > MAX_WHITE_VALUE && saturation < MAX_WHITE_SATURATION) continue

            val proportion = cluster.population.toFloat() / totalPopulation.toFloat()
            // Favor mid-lightness saturated accents while keeping population influence.
            val lightness = (max + min) * 0.5f
            val lightnessBalance = 1f - kotlin.math.abs(lightness - 0.5f) * 2f
            val score = (proportion * 0.45f) + (chroma * 0.30f) + (saturation * 0.15f) + (lightnessBalance * 0.10f)
            if (score > bestChromaticScore) {
                bestChromaticScore = score
                bestChromaticCluster = cluster
            }
        }

        val chosen = bestChromaticCluster ?: mostPopulousCluster
        return CoverPalette(
            seedColor = Color(red = chosen.r, green = chosen.g, blue = chosen.b),
            isChromatic = bestChromaticCluster != null,
            averageLuminance = averageLuminance,
            bottomLuminance = bottomLuminance,
        )
    }

    private class ColorBox(
        private val keys: IntArray,
        private val histogram: IntArray,
        val lower: Int,
        val upper: Int,
    ) {
        private var minR = Int.MAX_VALUE
        private var maxR = Int.MIN_VALUE
        private var minG = Int.MAX_VALUE
        private var maxG = Int.MIN_VALUE
        private var minB = Int.MAX_VALUE
        private var maxB = Int.MIN_VALUE
        private var population = 0

        val priority: Long

        init {
            for (i in lower..upper) {
                val key = keys[i]
                population += histogram[key]
                val r = unpackR(key)
                val g = unpackG(key)
                val b = unpackB(key)
                if (r < minR) minR = r
                if (r > maxR) maxR = r
                if (g < minG) minG = g
                if (g > maxG) maxG = g
                if (b < minB) minB = b
                if (b > maxB) maxB = b
            }
            val volume = (maxR - minR + 1).toLong() * (maxG - minG + 1).toLong() * (maxB - minB + 1).toLong()
            priority = if (canSplit()) volume * population.toLong() else 0L
        }

        fun canSplit(): Boolean = upper > lower

        fun findSplitPoint(): Int {
            val channel = longestChannel()
            rotateChannelToTop(keys, lower, upper, channel)
            keys.sort(fromIndex = lower, toIndex = upper + 1)
            restoreChannelOrder(keys, lower, upper, channel)

            val halfPopulation = population / 2
            var accumulated = 0
            for (i in lower until upper) {
                accumulated += histogram[keys[i]]
                if (accumulated >= halfPopulation) {
                    return i + 1
                }
            }
            return lower + 1
        }

        fun toCluster(): ColorCluster {
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var total = 0
            for (i in lower..upper) {
                val key = keys[i]
                val count = histogram[key]
                total += count
                rSum += count.toLong() * expandChannel(unpackR(key))
                gSum += count.toLong() * expandChannel(unpackG(key))
                bSum += count.toLong() * expandChannel(unpackB(key))
            }
            val safeTotal = total.coerceAtLeast(1)
            return ColorCluster(
                r = (rSum / safeTotal).toInt().coerceIn(0, 255),
                g = (gSum / safeTotal).toInt().coerceIn(0, 255),
                b = (bSum / safeTotal).toInt().coerceIn(0, 255),
                population = total,
            )
        }

        private fun longestChannel(): Int {
            val rSpan = maxR - minR
            val gSpan = maxG - minG
            val bSpan = maxB - minB
            return when {
                rSpan >= gSpan && rSpan >= bSpan -> 0
                gSpan >= rSpan && gSpan >= bSpan -> 1
                else -> 2
            }
        }
    }

    private data class ColorCluster(
        val r: Int,
        val g: Int,
        val b: Int,
        val population: Int,
    )

    private fun packKey(r: Int, g: Int, b: Int): Int {
        return (r shl (CHANNEL_BITS * 2)) or (g shl CHANNEL_BITS) or b
    }

    private fun unpackR(key: Int): Int = (key ushr (CHANNEL_BITS * 2)) and CHANNEL_MASK
    private fun unpackG(key: Int): Int = (key ushr CHANNEL_BITS) and CHANNEL_MASK
    private fun unpackB(key: Int): Int = key and CHANNEL_MASK

    private fun expandChannel(fiveBit: Int): Int =
        (fiveBit shl CHANNEL_SHIFT) or (fiveBit ushr (CHANNEL_BITS - CHANNEL_SHIFT))

    private fun rotateChannelToTop(keys: IntArray, lower: Int, upper: Int, channel: Int) {
        if (channel == 0) return
        for (i in lower..upper) {
            val key = keys[i]
            val r = unpackR(key)
            val g = unpackG(key)
            val b = unpackB(key)
            keys[i] = if (channel == 1) packKey(g, r, b) else packKey(b, g, r)
        }
    }

    private fun restoreChannelOrder(keys: IntArray, lower: Int, upper: Int, channel: Int) {
        if (channel == 0) return
        for (i in lower..upper) {
            val key = keys[i]
            val c0 = unpackR(key)
            val c1 = unpackG(key)
            val c2 = unpackB(key)
            keys[i] = if (channel == 1) packKey(c1, c0, c2) else packKey(c2, c1, c0)
        }
    }
}

/**
 * Bounded LFU cache for [CoverPalette] results, breaking ties by recency.
 */
internal class CoverPaletteCache(
    private val maxEntries: Int = DEFAULT_CAPACITY,
) {
    private class Entry(var palette: CoverPalette, var hits: Long = 1)

    private val cache = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

    @Synchronized
    fun get(key: String): CoverPalette? = cache[key]?.let {
        it.hits++
        it.palette
    }

    @Synchronized
    fun put(key: String, palette: CoverPalette) {
        if (maxEntries == 0) return
        val existing = cache[key]
        if (existing != null) {
            existing.palette = palette
            return
        }
        if (cache.size == maxEntries) {
            val oldestLeastUsed = cache.entries.minBy { it.value.hits }
            cache.remove(oldestLeastUsed.key)
        }
        cache[key] = Entry(palette)
    }

    @Synchronized
    fun size(): Int = cache.size

    companion object {
        private const val DEFAULT_CAPACITY = 128
        val Shared = CoverPaletteCache()
    }
}
