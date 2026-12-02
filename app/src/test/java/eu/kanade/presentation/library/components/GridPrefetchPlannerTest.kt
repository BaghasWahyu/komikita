package eu.kanade.presentation.library.components

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GridPrefetchPlannerTest {

    @Test
    fun initialViewportPrefetchesNearestAheadThenBehindSymmetricCushion() {
        val planner = GridPrefetchPlanner(maxPrefetchItems = 24)

        // 3-column grid, rows 2..4 visible (indices 6..14)
        val plan = planner.plan(
            firstVisibleIndex = 6,
            lastVisibleIndex = 14,
            totalItems = 100,
            columnsPerRow = 3,
            timestampMs = 1_000L,
            keyAt = { it.toLong() },
        )

        plan.direction shouldBe ScrollDirection.IDLE
        // Idle window: 2 rows ahead (6 items: 15..20) + 1 row behind (3 items: 5, 4, 3)
        plan.indicesToEnqueue shouldContainExactly listOf(15, 16, 17, 18, 19, 20, 5, 4, 3)
        plan.retainRange shouldBe 3..20
    }

    @Test
    fun expandsForwardLookaheadDuringFastFlingAndDropsBehindCushion() {
        val planner = GridPrefetchPlanner(maxPrefetchItems = 24)
        var t = 1_000L

        // Establish initial anchor
        planner.plan(0, 8, totalItems = 300, columnsPerRow = 3, timestampMs = t) { it.toLong() }

        // Ramp up EWMA speed via repeated fast forward scroll ticks (~25 rows/sec)
        var anchor = 0
        var lastPlan: PrefetchPlan? = null
        repeat(8) {
            t += 80L
            anchor += 6 // 2 rows per 80ms = 25 rows/s
            lastPlan = planner.plan(
                firstVisibleIndex = anchor,
                lastVisibleIndex = anchor + 8,
                totalItems = 300,
                columnsPerRow = 3,
                timestampMs = t,
                keyAt = { it.toLong() },
            )
        }

        val fastPlan = lastPlan!!
        fastPlan.direction shouldBe ScrollDirection.FORWARD
        // Fast fling: 6 rows ahead (18 items), 0 rows behind -> retainRange starts at firstVisible
        fastPlan.retainRange.first shouldBe anchor
        (fastPlan.retainRange.last - (anchor + 8)) shouldBe 18
    }

    @Test
    fun reversesDirectionImmediatelyWhenScrollingBackward() {
        val planner = GridPrefetchPlanner(maxPrefetchItems = 24)

        planner.plan(30, 38, totalItems = 100, columnsPerRow = 3, timestampMs = 1_000L) { it.toLong() }
        planner.plan(33, 41, totalItems = 100, columnsPerRow = 3, timestampMs = 1_200L) { it.toLong() }

        val backward = planner.plan(
            firstVisibleIndex = 24,
            lastVisibleIndex = 32,
            totalItems = 100,
            columnsPerRow = 3,
            timestampMs = 1_400L,
            keyAt = { it.toLong() },
        )

        backward.direction shouldBe ScrollDirection.BACKWARD
        // Backward lookahead starts right before firstVisibleIndex (23, 22, 21, ...)
        backward.indicesToEnqueue.first() shouldBe 23
        backward.indicesToEnqueue.size shouldBeGreaterThan 0
    }

    @Test
    fun pausesSpeculativePrefetchDuringHyperFastScrollbarScrubAndResumesOnSettle() {
        val planner = GridPrefetchPlanner(maxPrefetchItems = 24)

        planner.plan(0, 8, totalItems = 500, columnsPerRow = 3, timestampMs = 1_000L) { it.toLong() }

        // Hyper-fast jump: 300 items (100 rows) in 50ms -> 2000 rows/s (> 45 rows/s threshold)
        val scrubPlan = planner.plan(
            firstVisibleIndex = 300,
            lastVisibleIndex = 308,
            totalItems = 500,
            columnsPerRow = 3,
            timestampMs = 1_050L,
            keyAt = { it.toLong() },
        )
        scrubPlan.indicesToEnqueue.shouldBeEmpty()
        scrubPlan.retainRange shouldBe 300..308

        // After settling for > 250ms at the landing spot, prefetching resumes immediately.
        val settledPlan = planner.plan(
            firstVisibleIndex = 300,
            lastVisibleIndex = 308,
            totalItems = 500,
            columnsPerRow = 3,
            timestampMs = 1_400L,
            keyAt = { it.toLong() },
        )
        settledPlan.direction shouldBe ScrollDirection.IDLE
        settledPlan.indicesToEnqueue shouldContainExactly listOf(309, 310, 311, 312, 313, 314, 299, 298, 297)
    }

    @Test
    fun deduplicatesRecentlyPrefetchedKeysAcrossConsecutiveViewportUpdates() {
        val planner = GridPrefetchPlanner(maxPrefetchItems = 24)

        val first = planner.plan(0, 5, totalItems = 50, columnsPerRow = 3, timestampMs = 1_000L) { it.toLong() }
        first.indicesToEnqueue shouldContainExactly listOf(6, 7, 8, 9, 10, 11)

        // Small advance by 1 row: items 9, 10, 11 were already enqueued, so only 12, 13, 14 are new.
        val second = planner.plan(3, 8, totalItems = 50, columnsPerRow = 3, timestampMs = 1_500L) { it.toLong() }
        second.indicesToEnqueue shouldContainExactly listOf(12, 13, 14, 2, 1, 0)
    }
}
