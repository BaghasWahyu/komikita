package eu.kanade.tachiyomi.ui.reader.loader

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Velocity-aware prefetch controller using an Exponentially Weighted Moving Average (EWMA)
 * of page-turn speed to adapt retention windows, chunk concurrency, and prefetch direction.
 */
internal class AdaptivePrefetchPolicy(
    private val nanoTimeProvider: () -> Long = System::nanoTime,
) {
    internal data class Plan(
        val retainWindow: IntRange,
        val direction: Int,
        val chunkEndSize: Int,
        val keepChunksCount: Int,
    )

    private var lastIndex: Int = -1
    private var lastTimestampNanos: Long = 0L
    private var ewmaPagesPerSec: Double = 0.0
    private var direction: Int = 1

    fun currentPlan(index: Int): Plan = buildPlan(index)

    fun onPageSelected(index: Int): Plan {
        val now = nanoTimeProvider()
        val prevIndex = lastIndex
        val prevTime = lastTimestampNanos
        lastIndex = index
        lastTimestampNanos = now

        if (prevIndex >= 0 && prevTime > 0L) {
            val delta = index - prevIndex
            val absDelta = abs(delta)
            if (absDelta in 1..MAX_CONTINUOUS_STEP) {
                direction = if (delta > 0) 1 else -1
                val dtSec = ((now - prevTime).coerceAtLeast(MIN_DT_NANOS)) / 1_000_000_000.0
                val instantSpeed = (absDelta / dtSec).coerceAtMost(MAX_SPEED_PAGES_PER_SEC)
                ewmaPagesPerSec = if (ewmaPagesPerSec == 0.0) {
                    instantSpeed
                } else {
                    EWMA_ALPHA * instantSpeed + (1.0 - EWMA_ALPHA) * ewmaPagesPerSec
                }
            } else if (absDelta > MAX_CONTINUOUS_STEP) {
                // Seek jump (e.g. page slider): reset velocity while defaulting to forward reading.
                ewmaPagesPerSec = 0.0
                direction = 1
            }
        }
        return buildPlan(index)
    }

    /**
     * Orders [items] starting at [index], preferring the active reading [direction] before the
     * opposite side while keeping [index] first so the visible page gets priority bandwidth.
     */
    fun <T> orderPages(items: List<T>, index: Int, direction: Int = this.direction): List<T> {
        if (items.isEmpty()) return emptyList()
        val ordered = ArrayList<T>(items.size)
        items.getOrNull(index)?.let(ordered::add)

        val ahead = index + direction
        val behind = index - direction
        items.getOrNull(ahead)?.let(ordered::add)
        items.getOrNull(behind)?.let(ordered::add)

        if (direction >= 0) {
            if (index < items.lastIndex - 1) {
                for (i in (index + 2)..items.lastIndex) ordered.add(items[i])
            }
            if (index > 1) {
                for (i in (index - 2) downTo 0) ordered.add(items[i])
            }
        } else {
            if (index > 1) {
                for (i in (index - 2) downTo 0) ordered.add(items[i])
            }
            if (index < items.lastIndex - 1) {
                for (i in (index + 2)..items.lastIndex) ordered.add(items[i])
            }
        }
        return ordered
    }

    private fun buildPlan(index: Int): Plan {
        val speed = ewmaPagesPerSec
        val retainAhead = when {
            speed <= SLOW_SPEED_THRESHOLD -> BASE_RETAIN_AHEAD
            speed >= FAST_SPEED_THRESHOLD -> MAX_RETAIN_AHEAD
            else -> {
                val t = (speed - SLOW_SPEED_THRESHOLD) / (FAST_SPEED_THRESHOLD - SLOW_SPEED_THRESHOLD)
                (BASE_RETAIN_AHEAD + t * (MAX_RETAIN_AHEAD - BASE_RETAIN_AHEAD)).roundToInt()
            }
        }
        val chunkEndSize = when {
            speed >= FAST_SPEED_THRESHOLD -> FAST_CHUNK_END_SIZE
            speed <= VERY_SLOW_SPEED_THRESHOLD && speed > 0.0 -> SLOW_CHUNK_END_SIZE
            else -> DEFAULT_CHUNK_END_SIZE
        }
        val keepChunksCount = if (speed >= FAST_SPEED_THRESHOLD) FAST_KEEP_CHUNKS else DEFAULT_KEEP_CHUNKS
        val window = if (direction >= 0) {
            (index - BASE_RETAIN_BEHIND)..(index + retainAhead)
        } else {
            (index - retainAhead)..(index + BASE_RETAIN_BEHIND)
        }
        return Plan(
            retainWindow = window,
            direction = direction,
            chunkEndSize = chunkEndSize,
            keepChunksCount = keepChunksCount,
        )
    }

    companion object {
        private const val EWMA_ALPHA = 0.35
        private const val MAX_CONTINUOUS_STEP = 10
        private const val MIN_DT_NANOS = 50_000_000L // 50 ms floor
        private const val MAX_SPEED_PAGES_PER_SEC = 10.0

        private const val VERY_SLOW_SPEED_THRESHOLD = 0.25
        private const val SLOW_SPEED_THRESHOLD = 0.5
        private const val FAST_SPEED_THRESHOLD = 2.0

        internal const val BASE_RETAIN_BEHIND = 3
        internal const val BASE_RETAIN_AHEAD = 8
        internal const val MAX_RETAIN_AHEAD = 16

        private const val SLOW_CHUNK_END_SIZE = 3
        private const val DEFAULT_CHUNK_END_SIZE = 5
        private const val FAST_CHUNK_END_SIZE = 6

        private const val DEFAULT_KEEP_CHUNKS = 3
        private const val FAST_KEEP_CHUNKS = 4
    }
}
