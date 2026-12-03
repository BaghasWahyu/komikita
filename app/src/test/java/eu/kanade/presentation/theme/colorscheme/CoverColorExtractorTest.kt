package eu.kanade.presentation.theme.colorscheme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CoverColorExtractorTest {

    @Test
    fun returnsNullForEmptyOrFullyTransparentInput() {
        CoverColorExtractor.extract(intArrayOf(), width = 0, height = 0).shouldBeNull()
        CoverColorExtractor.extract(IntArray(16) { 0x00FF0000 }, width = 4, height = 4).shouldBeNull()
    }

    @Test
    fun extractsVibrantArtworkSeedDespiteLargeWhiteAndBlackMargins() {
        val width = 40
        val height = 40
        val pixels = IntArray(width * height) { idx ->
            when {
                idx < 500 -> 0xFFFFFFFF.toInt() // white margin
                idx < 1000 -> 0xFF0A0A0A.toInt() // dark border
                else -> 0xFFD93848.toInt() // crimson artwork
            }
        }

        val palette = CoverColorExtractor.extract(pixels, width, height).shouldNotBeNull()
        palette.isChromatic.shouldBeTrue()

        val argb = palette.seedColor.toArgb()
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        r shouldBeGreaterThan 180
        (r - g) shouldBeGreaterThan 100
        (r - b) shouldBeGreaterThan 100
    }

    @Test
    fun detectsMonochromeCoversAsNonChromaticWhilePreservingLuminance() {
        val width = 32
        val height = 32
        val pixels = IntArray(width * height) { idx ->
            if (idx % 2 == 0) 0xFF202020.toInt() else 0xFFE0E0E0.toInt()
        }

        val palette = CoverColorExtractor.extract(pixels, width, height).shouldNotBeNull()
        palette.isChromatic.shouldBeFalse()
        val expectedAvg = (
            ColorContrast.relativeLuminanceArgb(0xFF202020.toInt()) +
                ColorContrast.relativeLuminanceArgb(0xFFE0E0E0.toInt())
            ) * 0.5
        palette.averageLuminance shouldBe (expectedAvg plusOrMinus 1e-4)
    }

    @Test
    fun separatesBottomThirdLuminanceFromTopArtwork() {
        val width = 12
        val height = 12
        val pixels = IntArray(width * height) { idx ->
            val row = idx / width
            if (row < 8) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        }

        val palette = CoverColorExtractor.extract(pixels, width, height).shouldNotBeNull()
        palette.bottomLuminance shouldBe (0.0 plusOrMinus 1e-4)
        palette.averageLuminance shouldBe ((8.0 / 12.0) plusOrMinus 1e-4)
    }

    @Test
    fun quantizesHighColorCountGradientWithMedianCut() {
        val width = 64
        val height = 64
        val pixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            if (x < 40) {
                val r = 10 + (x % 20)
                val g = 140 + (y % 60)
                val b = 155 + ((x + y) % 60)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            } else {
                val gray = 20 + (y % 30)
                (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
            }
        }

        val palette = CoverColorExtractor.extract(pixels, width, height, maxColors = 16).shouldNotBeNull()
        palette.isChromatic.shouldBeTrue()

        val argb = palette.seedColor.toArgb()
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        g shouldBeGreaterThan r + 80
        b shouldBeGreaterThan r + 80
    }

    @Test
    fun coverPaletteCacheEvictsLeastFrequentlyUsedEntry() {
        val cache = CoverPaletteCache(maxEntries = 2)
        val p1 = CoverPalette(Color.Red, true, 0.2, 0.2)
        val p2 = CoverPalette(Color.Green, true, 0.5, 0.5)
        val p3 = CoverPalette(Color.Blue, true, 0.1, 0.1)

        cache.put("a", p1)
        cache.put("b", p2)
        repeat(2) { cache.get("a") shouldBe p1 }
        cache.get("b") shouldBe p2
        cache.put("c", p3)

        cache.get("a") shouldBe p1
        cache.get("b").shouldBeNull()
        cache.get("c") shouldBe p3
        cache.size() shouldBe 2
    }

    @Test
    fun coverPaletteCacheBreaksFrequencyTiesByRecency() {
        val cache = CoverPaletteCache(maxEntries = 2)
        val palette = CoverPalette(Color.Red, true, 0.2, 0.2)

        cache.put("a", palette)
        cache.put("b", palette)
        cache.get("b") shouldBe palette
        cache.get("a") shouldBe palette
        cache.put("c", palette)

        cache.get("a") shouldBe palette
        cache.get("b").shouldBeNull()
    }
}
