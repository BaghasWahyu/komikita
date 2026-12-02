package eu.kanade.tachiyomi.ui.reader.viewer

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

class PageImageAnalyzerTest {

    @Test
    fun detectsContentBoundsInsideWhiteMarginsWithSinglePixelNoiseTolerance() {
        val width = 100
        val height = 120
        val pixels = IntArray(width * height) { 0xFFFFFF }

        // Artwork occupies x in 15..84, y in 20..99
        for (y in 20 until 100) {
            for (x in 15 until 85) {
                pixels[y * width + x] = if ((x + y) % 2 == 0) 0x202020 else 0xC04040
            }
        }
        // Stray single-pixel dust speck inside the top white margin should be ignored.
        pixels[5 * width + 50] = 0x101010

        val bounds = PageImageAnalyzer.detectContentBounds(width, height, arrayReader(pixels, width))
        bounds shouldBe ContentBounds(left = 15, top = 20, right = 85, bottom = 100)
        bounds.isCropped(width, height).shouldBeTrue()
    }

    @Test
    fun detectsContentBoundsInsideBlackAndColoredMargins() {
        val width = 80
        val height = 100
        val marginColor = 0x101216
        val pixels = IntArray(width * height) { marginColor }

        for (y in 12 until 88) {
            for (x in 10 until 70) {
                pixels[y * width + x] = 0xE8D8C8
            }
        }

        val bounds = PageImageAnalyzer.detectContentBounds(width, height, arrayReader(pixels, width))
        bounds shouldBe ContentBounds(left = 10, top = 12, right = 70, bottom = 88)
    }

    @Test
    fun preservesFullBoundsForBlankOrUniformPages() {
        val width = 64
        val height = 64
        val blank = IntArray(width * height) { 0xFFFFFF }

        val bounds = PageImageAnalyzer.detectContentBounds(width, height, arrayReader(blank, width))
        bounds shouldBe ContentBounds(left = 0, top = 0, right = width, bottom = height)
        bounds.isCropped(width, height).shouldBeFalse()
    }

    @Test
    fun snapsStripSplitToInterPanelGutterInsteadOfSlicingArtwork() {
        val width = 80
        val height = 300
        val pixels = IntArray(width * height)

        // Fill with high-contrast panel artwork everywhere except a white inter-panel gutter at y in 160..179.
        for (y in 0 until height) {
            val isGutter = y in 160..179
            for (x in 0 until width) {
                pixels[y * width + x] = if (isGutter) {
                    0xFFFFFF
                } else {
                    if ((x / 4 + y / 4) % 2 == 0) 0x181818 else 0xE07030
                }
            }
        }

        val splits = PageImageAnalyzer.planStripSplits(
            startY = 0,
            endY = height,
            maxBandRows = 200,
            contentLeft = 0,
            contentRight = width,
            reader = arrayReader(pixels, width),
        )

        splits.size shouldBe 2
        // First strip cut should snap cleanly inside the 160..179 gutter (near center ~170).
        val cutY = splits[0].last + 1
        cutY shouldBeInRange 160..180
        splits[1].first shouldBe cutY
        splits[1].last shouldBe height - 1
    }

    @Test
    fun partitionsDenseContinuousArtworkCleanlyWithinBandBudget() {
        val width = 64
        val height = 520
        val maxBand = 150
        val pixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            if ((x * 3 + y * 5) % 2 == 0) 0x102030 else 0xD0B090
        }

        val splits = PageImageAnalyzer.planStripSplits(
            startY = 20,
            endY = 500,
            maxBandRows = maxBand,
            contentLeft = 4,
            contentRight = 60,
            reader = arrayReader(pixels, width),
        )

        // Verify strict contiguous partition invariant over [20, 500) with every strip <= maxBand.
        splits.first().first shouldBe 20
        splits.last().last shouldBe 499
        for (i in splits.indices) {
            val stripHeight = splits[i].last - splits[i].first + 1
            stripHeight shouldBeInRange 1..maxBand
            if (i > 0) {
                splits[i].first shouldBe splits[i - 1].last + 1
            }
        }
    }

    @Test
    fun rgbaByteBufferReaderUnpacksRgbChannelsAccurately() {
        val width = 2
        val height = 2
        val buffer = ByteBuffer.allocate(width * height * 4)
        // (0,0) = #FF1020, (1,0) = #0080C0, (0,1) = #123456, (1,1) = #ABCDEF
        buffer.put(byteArrayOf(0xFF.toByte(), 0x10, 0x20, 0xFF.toByte()))
        buffer.put(byteArrayOf(0x00, 0x80.toByte(), 0xC0.toByte(), 0xFF.toByte()))
        buffer.put(byteArrayOf(0x12, 0x34, 0x56, 0xFF.toByte()))
        buffer.put(byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte(), 0xFF.toByte()))
        buffer.flip()

        val reader = RgbaByteBufferReader(buffer, width)
        reader.readRgb(0, 0) shouldBe 0xFF1020
        reader.readRgb(1, 0) shouldBe 0x0080C0
        reader.readRgb(0, 1) shouldBe 0x123456
        reader.readRgb(1, 1) shouldBe 0xABCDEF
    }

    private fun arrayReader(pixels: IntArray, width: Int): PixelRgbReader =
        PixelRgbReader { x, y -> pixels[y * width + x] and 0xFFFFFF }
}
