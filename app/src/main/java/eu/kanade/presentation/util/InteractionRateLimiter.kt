package eu.kanade.presentation.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Leading + trailing throttler that caps high-frequency UI callbacks (such as page slider drags)
 * to at most one dispatch per [intervalMs] while guaranteeing that the final emitted value is
 * always delivered either after the interval expires or immediately on [flush].
 *
 * Consecutive duplicate values are suppressed to avoid redundant seeks when continuous float
 * slider moves round to the same discrete index.
 */
internal class TrailingThrottle<T>(
    private val intervalMs: Long,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onEmit: (T) -> Unit,
) {
    private var lastEmitTimeMs: Long = Long.MIN_VALUE
    private var hasLastDispatched: Boolean = false
    private var lastDispatchedValue: T? = null

    private var hasPending: Boolean = false
    private var pendingValue: T? = null
    private var trailingJob: Job? = null

    fun submit(value: T) {
        if (hasPending && pendingValue == value) return
        if (!hasPending && hasLastDispatched && lastDispatchedValue == value) return

        val now = clockMs()
        val elapsed = if (lastEmitTimeMs == Long.MIN_VALUE) intervalMs else now - lastEmitTimeMs

        if (elapsed >= intervalMs) {
            trailingJob?.cancel()
            trailingJob = null
            hasPending = false
            pendingValue = null
            emitNow(value, now)
        } else {
            pendingValue = value
            hasPending = true
            if (trailingJob?.isActive != true) {
                val waitMs = (intervalMs - elapsed).coerceAtLeast(1L)
                trailingJob = scope.launch {
                    delay(waitMs)
                    flush()
                }
            }
        }
    }

    /** Immediately dispatches any buffered trailing value and cancels the pending timer. */
    fun flush() {
        trailingJob?.cancel()
        trailingJob = null
        if (!hasPending) return
        @Suppress("UNCHECKED_CAST")
        val value = pendingValue as T
        hasPending = false
        pendingValue = null
        if (!hasLastDispatched || lastDispatchedValue != value) {
            emitNow(value, clockMs())
        }
    }

    fun cancel() {
        trailingJob?.cancel()
        trailingJob = null
        hasPending = false
        pendingValue = null
    }

    private fun emitNow(value: T, nowMs: Long) {
        lastEmitTimeMs = nowMs
        lastDispatchedValue = value
        hasLastDispatched = true
        onEmit(value)
    }
}

/**
 * Debounces rapid [value] changes (e.g. search box typing) by [delayMs] before propagating to
 * expensive filtering/highlighting computations. When [immediateWhenBlank] is true, clearing the
 * query propagates immediately with zero delay.
 */
@Composable
fun rememberDebouncedQuery(
    value: String,
    delayMs: Long = DEFAULT_SEARCH_DEBOUNCE_MS,
    immediateWhenBlank: Boolean = true,
): State<String> {
    val debounced = remember { mutableStateOf(value) }
    LaunchedEffect(value, delayMs, immediateWhenBlank) {
        if (immediateWhenBlank && value.isBlank()) {
            debounced.value = value
        } else if (debounced.value != value) {
            delay(delayMs)
            debounced.value = value
        }
    }
    return debounced
}

private const val DEFAULT_SEARCH_DEBOUNCE_MS = 180L
