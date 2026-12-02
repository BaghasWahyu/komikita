package eu.kanade.presentation.library.components

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class ScrollDirection {
    IDLE,
    FORWARD,
    BACKWARD,
}

/**
 * Output of a single viewport update in [GridPrefetchPlanner].
 *
 * @property indicesToEnqueue Newly entering item indices ordered nearest-to-viewport first.
 * @property retainRange Active item index range whose in-flight decode/fetch requests should remain alive.
 * @property direction Detected scroll direction for this update.
 * @property smoothedRowsPerSecond EWMA-smoothed scroll speed in rows per second.
 */
internal data class PrefetchPlan(
    val indicesToEnqueue: List<Int>,
    val retainRange: IntRange,
    val direction: ScrollDirection,
    val smoothedRowsPerSecond: Double,
)

/**
 * Velocity-aware directional window planner for grid/list cover prefetching.
 *
 * Tracks scroll velocity via EWMA (exponentially weighted moving average), expands lookahead in
 * the active scroll direction during moderate-to-fast flings, pauses speculative enqueues during
 * ultra-fast scrollbar scrubbing, and deduplicates recently requested keys.
 */
internal class GridPrefetchPlanner(
    private val maxPrefetchItems: Int = DEFAULT_MAX_PREFETCH_ITEMS,
    private val recentCacheSize: Int = DEFAULT_RECENT_CACHE_SIZE,
) {
    private var lastAnchorIndex: Int = -1
    private var lastTimestampMs: Long = -1L
    private var ewmaRowsPerSecond: Double = 0.0
    private var lastDirection: ScrollDirection = ScrollDirection.IDLE

    private val recentlyEnqueued = object : LinkedHashMap<Long, Unit>(recentCacheSize + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Unit>): Boolean {
            return size > recentCacheSize
        }
    }

    fun reset() {
        lastAnchorIndex = -1
        lastTimestampMs = -1L
        ewmaRowsPerSecond = 0.0
        lastDirection = ScrollDirection.IDLE
        recentlyEnqueued.clear()
    }

    fun plan(
        firstVisibleIndex: Int,
        lastVisibleIndex: Int,
        totalItems: Int,
        columnsPerRow: Int,
        timestampMs: Long,
        keyAt: (Int) -> Long,
    ): PrefetchPlan {
        if (totalItems <= 0 || firstVisibleIndex < 0 || lastVisibleIndex < firstVisibleIndex) {
            return PrefetchPlan(
                indicesToEnqueue = emptyList(),
                retainRange = IntRange.EMPTY,
                direction = ScrollDirection.IDLE,
                smoothedRowsPerSecond = 0.0,
            )
        }

        val cols = columnsPerRow.coerceAtLeast(1)
        val clampedFirst = firstVisibleIndex.coerceIn(0, totalItems - 1)
        val clampedLast = lastVisibleIndex.coerceIn(clampedFirst, totalItems - 1)

        val direction = updateVelocityAndDirection(clampedFirst, cols, timestampMs)
        val (aheadRows, behindRows) = windowRowsForVelocity(ewmaRowsPerSecond)

        val aheadItems = aheadRows * cols
        val behindItems = behindRows * cols

        val retainStart: Int
        val retainEnd: Int
        when (direction) {
            ScrollDirection.BACKWARD -> {
                retainStart = max(0, clampedFirst - aheadItems)
                retainEnd = min(totalItems - 1, clampedLast + behindItems)
            }
            ScrollDirection.FORWARD, ScrollDirection.IDLE -> {
                retainStart = max(0, clampedFirst - behindItems)
                retainEnd = min(totalItems - 1, clampedLast + aheadItems)
            }
        }

        if (aheadItems == 0 && behindItems == 0) {
            return PrefetchPlan(
                indicesToEnqueue = emptyList(),
                retainRange = clampedFirst..clampedLast,
                direction = direction,
                smoothedRowsPerSecond = ewmaRowsPerSecond,
            )
        }

        val planned = ArrayList<Int>(min(maxPrefetchItems, aheadItems + behindItems))

        fun tryAdd(index: Int) {
            if (planned.size >= maxPrefetchItems) return
            if (index !in 0 until totalItems) return
            val key = keyAt(index)
            if (!recentlyEnqueued.containsKey(key)) {
                recentlyEnqueued[key] = Unit
                planned.add(index)
            }
        }

        when (direction) {
            ScrollDirection.BACKWARD -> {
                for (offset in 1..aheadItems) {
                    val idx = clampedFirst - offset
                    if (idx < 0) break
                    tryAdd(idx)
                }
                for (offset in 1..behindItems) {
                    val idx = clampedLast + offset
                    if (idx >= totalItems) break
                    tryAdd(idx)
                }
            }
            ScrollDirection.FORWARD, ScrollDirection.IDLE -> {
                for (offset in 1..aheadItems) {
                    val idx = clampedLast + offset
                    if (idx >= totalItems) break
                    tryAdd(idx)
                }
                for (offset in 1..behindItems) {
                    val idx = clampedFirst - offset
                    if (idx < 0) break
                    tryAdd(idx)
                }
            }
        }

        return PrefetchPlan(
            indicesToEnqueue = planned,
            retainRange = retainStart..retainEnd,
            direction = direction,
            smoothedRowsPerSecond = ewmaRowsPerSecond,
        )
    }

    private fun updateVelocityAndDirection(
        anchorIndex: Int,
        columnsPerRow: Int,
        timestampMs: Long,
    ): ScrollDirection {
        if (lastAnchorIndex < 0 || lastTimestampMs < 0L) {
            lastAnchorIndex = anchorIndex
            lastTimestampMs = timestampMs
            ewmaRowsPerSecond = 0.0
            lastDirection = ScrollDirection.IDLE
            return ScrollDirection.IDLE
        }

        val deltaItems = anchorIndex - lastAnchorIndex
        val deltaMs = (timestampMs - lastTimestampMs).coerceAtLeast(MIN_DELTA_MS)

        if (deltaItems == 0) {
            // Decay velocity smoothly when the viewport settles.
            if (deltaMs >= IDLE_DECAY_MS) {
                ewmaRowsPerSecond = 0.0
                lastDirection = ScrollDirection.IDLE
            } else {
                ewmaRowsPerSecond *= (1.0 - EWMA_ALPHA)
            }
            lastTimestampMs = timestampMs
            return lastDirection
        }

        val direction = if (deltaItems > 0) ScrollDirection.FORWARD else ScrollDirection.BACKWARD
        val instantRowsPerSec = (abs(deltaItems).toDouble() / columnsPerRow) * (1000.0 / deltaMs)

        // Reset momentum on direction reversal so backward scrolling responds immediately.
        ewmaRowsPerSecond = if (lastDirection != ScrollDirection.IDLE && direction != lastDirection) {
            instantRowsPerSec
        } else {
            EWMA_ALPHA * instantRowsPerSec + (1.0 - EWMA_ALPHA) * ewmaRowsPerSecond
        }

        lastAnchorIndex = anchorIndex
        lastTimestampMs = timestampMs
        lastDirection = direction
        return direction
    }

    private fun windowRowsForVelocity(rowsPerSecond: Double): Pair<Int, Int> = when {
        rowsPerSecond > SCRUB_PAUSE_ROWS_PER_SEC -> 0 to 0
        rowsPerSecond >= FAST_FLING_ROWS_PER_SEC -> FAST_AHEAD_ROWS to 0
        rowsPerSecond >= MODERATE_SCROLL_ROWS_PER_SEC -> MODERATE_AHEAD_ROWS to 1
        else -> IDLE_AHEAD_ROWS to 1
    }

    companion object {
        private const val EWMA_ALPHA = 0.35
        private const val MIN_DELTA_MS = 16L
        private const val IDLE_DECAY_MS = 250L

        private const val MODERATE_SCROLL_ROWS_PER_SEC = 4.0
        private const val FAST_FLING_ROWS_PER_SEC = 12.0
        private const val SCRUB_PAUSE_ROWS_PER_SEC = 45.0

        private const val IDLE_AHEAD_ROWS = 2
        private const val MODERATE_AHEAD_ROWS = 4
        private const val FAST_AHEAD_ROWS = 6

        private const val DEFAULT_MAX_PREFETCH_ITEMS = 24
        private const val DEFAULT_RECENT_CACHE_SIZE = 96
    }
}
