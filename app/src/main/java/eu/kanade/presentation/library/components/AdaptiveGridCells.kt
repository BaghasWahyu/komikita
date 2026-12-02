package eu.kanade.presentation.library.components

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor

/**
 * Responsive [GridCells] strategy that scales target card width smoothly across phone, foldable,
 * and tablet breakpoints instead of keeping a fixed small threshold that overcrowds wide screens.
 */
class AdaptiveGridCells(
    private val minCardWidth: Dp,
    private val minColumns: Int = DEFAULT_MIN_COLUMNS,
    private val maxColumns: Int = DEFAULT_MAX_COLUMNS,
) : GridCells {

    init {
        require(minCardWidth > 0.dp) { "minCardWidth must be > 0.dp" }
        require(minColumns >= 1) { "minColumns must be >= 1" }
        require(maxColumns >= minColumns) { "maxColumns must be >= minColumns" }
    }

    override fun Density.calculateCrossAxisCellSizes(
        availableSize: Int,
        spacing: Int,
    ): List<Int> {
        if (availableSize <= 0) return emptyList()
        val availableWidthDp = availableSize.toDp().value
        val spacingDp = spacing.toDp().value
        val count = computeColumnCount(
            availableWidthDp = availableWidthDp,
            spacingDp = spacingDp,
            baseMinCardWidthDp = minCardWidth.value,
            minColumns = minColumns,
            maxColumns = maxColumns,
        )
        return distributeColumnWidths(
            availableSize = availableSize,
            spacing = spacing,
            columnCount = count,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdaptiveGridCells) return false
        return minCardWidth == other.minCardWidth &&
            minColumns == other.minColumns &&
            maxColumns == other.maxColumns
    }

    override fun hashCode(): Int {
        var result = minCardWidth.hashCode()
        result = 31 * result + minColumns
        result = 31 * result + maxColumns
        return result
    }

    companion object {
        const val DEFAULT_MIN_COLUMNS = 2
        const val DEFAULT_MAX_COLUMNS = 8

        private const val COMPACT_BREAKPOINT_DP = 420f
        private const val EXPANDED_BREAKPOINT_DP = 840f
        private const val LARGE_BREAKPOINT_DP = 1280f
        private const val MEDIUM_WIDTH_BOOST_DP = 24f
        private const val EXPANDED_WIDTH_BOOST_DP = 44f

        internal fun targetCardWidthDp(
            availableWidthDp: Float,
            baseMinCardWidthDp: Float,
        ): Float {
            if (availableWidthDp <= COMPACT_BREAKPOINT_DP) {
                return baseMinCardWidthDp
            }
            if (availableWidthDp <= EXPANDED_BREAKPOINT_DP) {
                val fraction = (availableWidthDp - COMPACT_BREAKPOINT_DP) /
                    (EXPANDED_BREAKPOINT_DP - COMPACT_BREAKPOINT_DP)
                return baseMinCardWidthDp + MEDIUM_WIDTH_BOOST_DP * fraction
            }
            val extraFraction = (
                (availableWidthDp - EXPANDED_BREAKPOINT_DP) /
                    (LARGE_BREAKPOINT_DP - EXPANDED_BREAKPOINT_DP)
                ).coerceIn(0f, 1f)
            return baseMinCardWidthDp + MEDIUM_WIDTH_BOOST_DP +
                (EXPANDED_WIDTH_BOOST_DP - MEDIUM_WIDTH_BOOST_DP) * extraFraction
        }

        internal fun computeColumnCount(
            availableWidthDp: Float,
            spacingDp: Float,
            baseMinCardWidthDp: Float,
            minColumns: Int = DEFAULT_MIN_COLUMNS,
            maxColumns: Int = DEFAULT_MAX_COLUMNS,
        ): Int {
            if (availableWidthDp <= 0f) return 1
            val effectiveCardWidth = targetCardWidthDp(availableWidthDp, baseMinCardWidthDp)
            val rawCount = floor((availableWidthDp + spacingDp) / (effectiveCardWidth + spacingDp)).toInt()
            val maxFitting = if (availableWidthDp < baseMinCardWidthDp * 2 + spacingDp) 1 else maxColumns
            return rawCount.coerceIn(minOf(minColumns, maxFitting), maxFitting)
        }

        internal fun distributeColumnWidths(
            availableSize: Int,
            spacing: Int,
            columnCount: Int,
        ): List<Int> {
            if (columnCount <= 0) return emptyList()
            val totalSpacing = spacing * (columnCount - 1)
            val usableWidth = (availableSize - totalSpacing).coerceAtLeast(0)
            val baseWidth = usableWidth / columnCount
            val remainder = usableWidth % columnCount
            return List(columnCount) { index ->
                baseWidth + if (index < remainder) 1 else 0
            }
        }
    }
}
