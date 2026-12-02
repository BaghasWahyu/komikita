package eu.kanade.tachiyomi.ui.reader.viewer

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Axis-aligned content rectangle `[left, right) x [top, bottom)` in pixel coordinates.
 */
internal data class ContentBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun isCropped(imageWidth: Int, imageHeight: Int): Boolean =
        left > 0 || top > 0 || right < imageWidth || bottom < imageHeight
}

/**
 * Packed RGB reader decoupling image analysis algorithms from Android [android.graphics.Bitmap]
 * or native [ByteBuffer] layouts so they run directly on decoded buffers and in JVM unit tests.
 */
internal fun interface PixelRgbReader {
    /** Returns packed `0x00RRGGBB` at pixel `(x, y)`. */
    fun readRgb(x: Int, y: Int): Int
}

internal class RgbaByteBufferReader(
    private val buffer: ByteBuffer,
    private val width: Int,
) : PixelRgbReader {
    override fun readRgb(x: Int, y: Int): Int {
        val offset = (y * width + x) * 4
        val r = buffer.get(offset).toInt() and 0xFF
        val g = buffer.get(offset + 1).toInt() and 0xFF
        val b = buffer.get(offset + 2).toInt() and 0xFF
        return (r shl 16) or (g shl 8) or b
    }
}

/**
 * Reader image-processing algorithms for decoded comic pages:
 * - Adaptive margin/border auto-cropping (`detectContentBounds`) tolerant to JPEG artifacts.
 * - Horizontal projection-profile gutter detection (`planStripSplits`) so tall webtoon strip
 *   splits land inside inter-panel gaps instead of slicing through artwork or speech bubbles.
 */
internal object PageImageAnalyzer {

    private const val BORDER_COLOR_TOLERANCE = 24
    private const val CONTENT_PIXEL_RATIO = 0.015
    private const val MIN_RETAINED_DIMENSION_RATIO = 0.25
    private const val MAX_SAMPLE_POINTS = 96

    private const val GUTTER_ENERGY_THRESHOLD = 10.0
    private const val MIN_STRIP_FRACTION = 0.55
    private const val GUTTER_SEARCH_FRACTION = 0.35

    /**
     * Detects non-margin artwork bounds by estimating the dominant border color from the image
     * perimeter and scanning inward from all four sides using strided sampling.
     *
     * Returns full image bounds if the page is blank/uniform or if cropping would remove too much area.
     */
    fun detectContentBounds(
        width: Int,
        height: Int,
        reader: PixelRgbReader,
    ): ContentBounds {
        val full = ContentBounds(0, 0, width, height)
        if (width < 8 || height < 8) return full

        val borderRgb = estimateBorderColor(width, height, reader)
        val xStep = max(1, width / MAX_SAMPLE_POINTS)
        val yStep = max(1, height / MAX_SAMPLE_POINTS)

        var top = 0
        while (top < height && isMarginRow(top, 0, width, xStep, borderRgb, reader)) {
            top++
        }
        if (top >= height) return full

        var bottom = height
        while (bottom > top && isMarginRow(bottom - 1, 0, width, xStep, borderRgb, reader)) {
            bottom--
        }

        var left = 0
        while (left < width && isMarginColumn(left, top, bottom, yStep, borderRgb, reader)) {
            left++
        }

        var right = width
        while (right > left && isMarginColumn(right - 1, top, bottom, yStep, borderRgb, reader)) {
            right--
        }

        val croppedWidth = right - left
        val croppedHeight = bottom - top
        if (
            croppedWidth < (width * MIN_RETAINED_DIMENSION_RATIO).toInt().coerceAtLeast(4) ||
            croppedHeight < (height * MIN_RETAINED_DIMENSION_RATIO).toInt().coerceAtLeast(4)
        ) {
            return full
        }

        return ContentBounds(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Partitions vertical rows `[startY, endY)` into contiguous strip ranges of height at most
     * [maxBandRows], snapping each cut to the center of the flattest inter-panel gutter within a
     * lookback window whenever a gutter exists.
     */
    fun planStripSplits(
        startY: Int,
        endY: Int,
        maxBandRows: Int,
        contentLeft: Int,
        contentRight: Int,
        reader: PixelRgbReader,
    ): List<IntRange> {
        if (endY <= startY || maxBandRows <= 0) return emptyList()
        if (endY - startY <= maxBandRows) return listOf(startY until endY)

        val contentWidth = contentRight - contentLeft
        if (contentWidth <= 0) return emptyList()

        val xStep = max(1, contentWidth / MAX_SAMPLE_POINTS)
        val minStripRows = max(1, (maxBandRows * MIN_STRIP_FRACTION).toInt())
        val searchSpan = max(1, (maxBandRows * GUTTER_SEARCH_FRACTION).toInt())

        val ranges = ArrayList<IntRange>(((endY - startY) / maxBandRows) + 2)
        var currentTop = startY

        while (currentTop < endY) {
            val remaining = endY - currentTop
            if (remaining <= maxBandRows) {
                ranges.add(currentTop until endY)
                break
            }

            val hardLimit = currentTop + maxBandRows
            val searchStart = max(currentTop + minStripRows, hardLimit - searchSpan)
            val splitY = findBestGutterRow(
                searchStart = searchStart,
                searchEnd = hardLimit,
                contentLeft = contentLeft,
                contentRight = contentRight,
                xStep = xStep,
                reader = reader,
            )

            ranges.add(currentTop until splitY)
            currentTop = splitY
        }

        return ranges
    }

    private fun findBestGutterRow(
        searchStart: Int,
        searchEnd: Int,
        contentLeft: Int,
        contentRight: Int,
        xStep: Int,
        reader: PixelRgbReader,
    ): Int {
        if (searchStart >= searchEnd) return searchEnd

        // Scan at a coarse row stride first to identify flat inter-panel gutter runs quickly.
        val rowCount = searchEnd - searchStart + 1
        val coarseStep = if (rowCount > 64) 2 else 1

        var bestGutterRunStart = -1
        var bestGutterRunLength = 0
        var bestGutterEnergy = Double.POSITIVE_INFINITY

        var currentRunStart = -1
        var currentRunLength = 0
        var currentRunEnergySum = 0.0

        var lowestEnergyRow = searchEnd
        var lowestEnergy = Double.POSITIVE_INFINITY

        var y = searchStart
        while (y <= searchEnd) {
            val energy = rowGradientEnergy(y, contentLeft, contentRight, xStep, reader)
            if (energy < lowestEnergy || (energy == lowestEnergy && y > lowestEnergyRow)) {
                lowestEnergy = energy
                lowestEnergyRow = y
            }

            if (energy <= GUTTER_ENERGY_THRESHOLD) {
                if (currentRunStart < 0) {
                    currentRunStart = y
                    currentRunLength = coarseStep
                    currentRunEnergySum = energy
                } else {
                    currentRunLength += coarseStep
                    currentRunEnergySum += energy
                }
            } else if (currentRunStart >= 0) {
                val samples = max(1, currentRunLength / coarseStep)
                val avgEnergy = currentRunEnergySum / samples
                if (
                    currentRunLength > bestGutterRunLength ||
                    (currentRunLength == bestGutterRunLength && avgEnergy < bestGutterEnergy)
                ) {
                    bestGutterRunStart = currentRunStart
                    bestGutterRunLength = currentRunLength
                    bestGutterEnergy = avgEnergy
                }
                currentRunStart = -1
                currentRunLength = 0
                currentRunEnergySum = 0.0
            }
            y += coarseStep
        }

        if (currentRunStart >= 0) {
            val samples = max(1, currentRunLength / coarseStep)
            val avgEnergy = currentRunEnergySum / samples
            if (
                currentRunLength > bestGutterRunLength ||
                (currentRunLength == bestGutterRunLength && avgEnergy < bestGutterEnergy)
            ) {
                bestGutterRunStart = currentRunStart
                bestGutterRunLength = currentRunLength
                bestGutterEnergy = avgEnergy
            }
        }

        if (bestGutterRunStart >= 0) {
            val runCenter = bestGutterRunStart + bestGutterRunLength / 2
            return runCenter.coerceIn(searchStart, searchEnd)
        }

        // No clean gutter found: fall back to the hard budget boundary unless an almost-flat seam exists.
        return if (lowestEnergy <= GUTTER_ENERGY_THRESHOLD * 2.0) lowestEnergyRow else searchEnd
    }

    /**
     * Measures horizontal edge + cross-row color variation for row [y]; flat panel gutters score near 0.
     */
    private fun rowGradientEnergy(
        y: Int,
        contentLeft: Int,
        contentRight: Int,
        xStep: Int,
        reader: PixelRgbReader,
    ): Double {
        var prevRgb = reader.readRgb(contentLeft, y)
        val anchorRgb = prevRgb
        var diffSum = 0L
        var samples = 0

        var x = contentLeft + xStep
        while (x < contentRight) {
            val rgb = reader.readRgb(x, y)
            diffSum += colorDistanceL1(rgb, prevRgb) + colorDistanceL1(rgb, anchorRgb) / 2
            prevRgb = rgb
            samples++
            x += xStep
        }
        return if (samples == 0) 0.0 else diffSum.toDouble() / (samples * 3.0)
    }

    private fun estimateBorderColor(
        width: Int,
        height: Int,
        reader: PixelRgbReader,
    ): Int {
        // Sample the 4 corners plus edge midpoints and pick the medoid (minimum total L1 distance).
        val samples = intArrayOf(
            reader.readRgb(0, 0),
            reader.readRgb(width - 1, 0),
            reader.readRgb(0, height - 1),
            reader.readRgb(width - 1, height - 1),
            reader.readRgb(width / 2, 0),
            reader.readRgb(width / 2, height - 1),
            reader.readRgb(0, height / 2),
            reader.readRgb(width - 1, height / 2),
        )

        var bestColor = samples[0]
        var bestDist = Long.MAX_VALUE
        for (i in samples.indices) {
            var total = 0L
            for (j in samples.indices) {
                total += colorDistanceL1(samples[i], samples[j])
            }
            if (total < bestDist) {
                bestDist = total
                bestColor = samples[i]
            }
        }
        return bestColor
    }

    private fun isMarginRow(
        y: Int,
        startX: Int,
        endX: Int,
        xStep: Int,
        borderRgb: Int,
        reader: PixelRgbReader,
    ): Boolean {
        var total = 0
        var nonMargin = 0
        var x = startX
        while (x < endX) {
            total++
            if (maxChannelDiff(reader.readRgb(x, y), borderRgb) > BORDER_COLOR_TOLERANCE) {
                nonMargin++
            }
            x += xStep
        }
        val minHits = if (total >= 16) 2 else 1
        val threshold = max(minHits, (total * CONTENT_PIXEL_RATIO).toInt())
        return nonMargin < threshold
    }

    private fun isMarginColumn(
        x: Int,
        startY: Int,
        endY: Int,
        yStep: Int,
        borderRgb: Int,
        reader: PixelRgbReader,
    ): Boolean {
        var total = 0
        var nonMargin = 0
        var y = startY
        while (y < endY) {
            total++
            if (maxChannelDiff(reader.readRgb(x, y), borderRgb) > BORDER_COLOR_TOLERANCE) {
                nonMargin++
            }
            y += yStep
        }
        val minHits = if (total >= 16) 2 else 1
        val threshold = max(minHits, (total * CONTENT_PIXEL_RATIO).toInt())
        return nonMargin < threshold
    }

    private fun maxChannelDiff(rgb1: Int, rgb2: Int): Int {
        val dr = abs(((rgb1 ushr 16) and 0xFF) - ((rgb2 ushr 16) and 0xFF))
        val dg = abs(((rgb1 ushr 8) and 0xFF) - ((rgb2 ushr 8) and 0xFF))
        val db = abs((rgb1 and 0xFF) - (rgb2 and 0xFF))
        return max(dr, max(dg, db))
    }

    private fun colorDistanceL1(rgb1: Int, rgb2: Int): Int {
        val dr = abs(((rgb1 ushr 16) and 0xFF) - ((rgb2 ushr 16) and 0xFF))
        val dg = abs(((rgb1 ushr 8) and 0xFF) - ((rgb2 ushr 8) and 0xFF))
        val db = abs((rgb1 and 0xFF) - (rgb2 and 0xFF))
        return dr + dg + db
    }
}
