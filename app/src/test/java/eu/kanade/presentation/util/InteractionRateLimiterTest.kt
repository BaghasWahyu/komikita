package eu.kanade.presentation.util

import io.kotest.matchers.collections.shouldContainExactly
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InteractionRateLimiterTest {

    @Test
    fun emitsLeadingValueImmediatelyAndCoalescesIntermediateBurstsIntoTrailingValue() = runTest {
        val emitted = mutableListOf<Int>()
        val throttle = TrailingThrottle<Int>(
            intervalMs = 50L,
            scope = this,
            clockMs = { testScheduler.currentTime },
            onEmit = { emitted.add(it) },
        )

        // Leading edge fires immediately
        throttle.submit(1)
        emitted shouldContainExactly listOf(1)

        // Burst within the 50ms window is coalesced so only the latest value (5) fires on trailing edge
        advanceTimeBy(10L)
        throttle.submit(2)
        advanceTimeBy(10L)
        throttle.submit(3)
        advanceTimeBy(10L)
        throttle.submit(5)
        runCurrent()
        emitted shouldContainExactly listOf(1)

        // Reaching 50ms from leading emit dispatches the latest buffered value (5)
        advanceTimeBy(25L)
        runCurrent()
        emitted shouldContainExactly listOf(1, 5)
    }

    @Test
    fun suppressesConsecutiveDuplicateSubmissions() = runTest {
        val emitted = mutableListOf<Int>()
        val throttle = TrailingThrottle<Int>(
            intervalMs = 50L,
            scope = this,
            clockMs = { testScheduler.currentTime },
            onEmit = { emitted.add(it) },
        )

        throttle.submit(7)
        throttle.submit(7)
        advanceTimeBy(100L)
        throttle.submit(7)
        runCurrent()

        emitted shouldContainExactly listOf(7)
    }

    @Test
    fun flushDeliversPendingFinalValueImmediatelyAndCancelsTimer() = runTest {
        val emitted = mutableListOf<Int>()
        val throttle = TrailingThrottle<Int>(
            intervalMs = 50L,
            scope = this,
            clockMs = { testScheduler.currentTime },
            onEmit = { emitted.add(it) },
        )

        throttle.submit(1)
        advanceTimeBy(15L)
        throttle.submit(9)
        emitted shouldContainExactly listOf(1)

        // User lifts finger before window expires: flush delivers final page immediately
        throttle.flush()
        emitted shouldContainExactly listOf(1, 9)

        // No duplicate emission when the original interval elapses
        advanceTimeBy(100L)
        runCurrent()
        emitted shouldContainExactly listOf(1, 9)
    }
}
