package eu.kanade.tachiyomi.ui.reader.loader

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AdaptivePrefetchPolicyTest {

    @Test
    fun `scales prefetch window and parallelism with EWMA reading speed`() {
        var nowNanos = 1_000_000_000L
        val policy = AdaptivePrefetchPolicy { nowNanos }

        // Initial selection uses baseline window (index-3..index+8) and default concurrency.
        val initial = policy.onPageSelected(5)
        initial.retainWindow shouldBe (2..13)
        initial.direction shouldBe 1
        initial.parallelism shouldBe 5
        initial.keepPageCount shouldBe 6

        // Rapid scrolling (~4 pages/sec) expands ahead window toward MAX_RETAIN_AHEAD and bumps concurrency.
        var fastPlan = initial
        for (page in 6..12) {
            nowNanos += 250_000_000L
            fastPlan = policy.onPageSelected(page)
        }
        fastPlan.direction shouldBe 1
        (fastPlan.retainWindow.last - 12) shouldBeGreaterThan AdaptivePrefetchPolicy.BASE_RETAIN_AHEAD
        fastPlan.parallelism shouldBe 6
        fastPlan.keepPageCount shouldBe 10

        // Large slider jump resets velocity back to baseline.
        nowNanos += 100_000_000L
        val afterJump = policy.onPageSelected(40)
        afterJump.retainWindow shouldBe (37..48)
        afterJump.direction shouldBe 1
        afterJump.parallelism shouldBe 5
        afterJump.keepPageCount shouldBe 6
    }

    @Test
    fun `adapts retention window and page order when reading backward`() {
        var nowNanos = 1_000_000_000L
        val policy = AdaptivePrefetchPolicy { nowNanos }
        policy.onPageSelected(10)

        nowNanos += 500_000_000L
        val backPlan = policy.onPageSelected(9)
        backPlan.direction shouldBe -1
        // Ahead is now toward lower page indices; behind is toward higher page indices.
        (9 - backPlan.retainWindow.first) shouldBeGreaterThan (backPlan.retainWindow.last - 9)

        val pages = (0..6).toList()
        policy.orderPages(pages, index = 3, direction = 1) shouldContainExactly listOf(3, 4, 2, 5, 6, 1, 0)
        policy.orderPages(pages, index = 3, direction = -1) shouldContainExactly listOf(3, 2, 4, 1, 0, 5, 6)
    }

    @Test
    fun `reduces parallelism during slow reading`() {
        var nowNanos = 1_000_000_000L
        val policy = AdaptivePrefetchPolicy { nowNanos }
        policy.onPageSelected(0)

        nowNanos += 10_000_000_000L // 0.1 pages/sec
        val slow = policy.onPageSelected(1)
        slow.parallelism shouldBe 3
        slow.keepPageCount shouldBe 6
        slow.retainWindow shouldBe (-2..9)
    }
}
