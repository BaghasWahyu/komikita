package eu.kanade.presentation.library.components

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AdaptiveGridCellsTest {

    @Test
    fun scalesTargetCardWidthSmoothlyAcrossPhoneFoldableAndTabletBreakpoints() {
        val phoneCard = AdaptiveGridCells.targetCardWidthDp(availableWidthDp = 360f, baseMinCardWidthDp = 104f)
        val foldableCard = AdaptiveGridCells.targetCardWidthDp(availableWidthDp = 640f, baseMinCardWidthDp = 104f)
        val tabletCard = AdaptiveGridCells.targetCardWidthDp(availableWidthDp = 1000f, baseMinCardWidthDp = 104f)

        phoneCard shouldBe 104f
        foldableCard shouldBeGreaterThan phoneCard
        tabletCard shouldBeGreaterThan foldableCard
    }

    @Test
    fun computesErgonomicColumnCountsAcrossDeviceWidths() {
        // 360dp phone with 24dp horizontal padding -> 336dp available
        AdaptiveGridCells.computeColumnCount(336f, spacingDp = 8f, baseMinCardWidthDp = 104f) shouldBe 3
        // 640dp foldable -> 4-5 columns instead of cramped 6
        AdaptiveGridCells.computeColumnCount(616f, spacingDp = 8f, baseMinCardWidthDp = 104f) shouldBeInRange 4..5
        // 900dp tablet -> capped ergonomically instead of 8+ tiny columns
        AdaptiveGridCells.computeColumnCount(876f, spacingDp = 8f, baseMinCardWidthDp = 104f) shouldBeInRange 5..7
        // Ultra-wide desktop -> respects maxColumns cap
        AdaptiveGridCells.computeColumnCount(1800f, spacingDp = 8f, baseMinCardWidthDp = 104f) shouldBe
            AdaptiveGridCells.DEFAULT_MAX_COLUMNS
    }

    @Test
    fun distributesRemainderPixelsEvenlyToMatchExactAvailableSize() {
        val density = Density(density = 2f)
        val cells = AdaptiveGridCells(104.dp)

        for (availablePx in listOf(720, 823, 1080, 1441, 2205)) {
            val spacingPx = 16
            val widths = with(cells) {
                density.calculateCrossAxisCellSizes(availableSize = availablePx, spacing = spacingPx)
            }
            val totalUsed = widths.sum() + spacingPx * (widths.size - 1)
            totalUsed shouldBe availablePx
            (widths.max() - widths.min()) shouldBeLessThanOrEqual 1
        }
    }

    @Test
    fun equalityAndHashCodeMatchConfiguration() {
        AdaptiveGridCells(104.dp) shouldBe AdaptiveGridCells(104.dp)
        AdaptiveGridCells(104.dp).hashCode() shouldBe AdaptiveGridCells(104.dp).hashCode()
    }
}
