package eu.kanade.presentation.util

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Shared physics-based animation specs and analytical gesture-kinematics utilities:
 * - Interruptible critically-damped / snappy spring specs for Compose transitions.
 * - Analytical exponential-decay fling displacement & snap-target prediction under continuous
 *   viscous friction `v(t) = v0 * exp(-friction * t)`.
 * - 1D damped harmonic oscillator solver (`stepSpring`) for velocity-preserving physics interactions.
 */
object InteractionPhysics {

    const val DEFAULT_FLING_FRICTION = 4.2f
    const val MIN_FLING_VELOCITY_PX_PER_SEC = 10f

    fun <T> snappySpring(
        dampingRatio: Float = Spring.DampingRatioNoBouncy,
        stiffness: Float = Spring.StiffnessMediumLow,
        visibilityThreshold: T? = null,
    ): SpringSpec<T> = spring(
        dampingRatio = dampingRatio,
        stiffness = stiffness,
        visibilityThreshold = visibilityThreshold,
    )

    val ReaderBarsSlideSpring: SpringSpec<IntOffset> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntOffset(1, 1),
    )

    val ReaderBarsFadeSpring: SpringSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    /**
     * Predicts the resting position after a fling with initial [velocityPxPerSec] under continuous
     * exponential decay `v(t) = v0 * exp(-friction * t)` stopping at [minVelocityPxPerSec].
     */
    fun predictDecayTarget(
        initialPositionPx: Float,
        velocityPxPerSec: Float,
        friction: Float = DEFAULT_FLING_FRICTION,
        minVelocityPxPerSec: Float = MIN_FLING_VELOCITY_PX_PER_SEC,
    ): Float {
        require(friction > 0f) { "friction must be > 0" }
        val absVelocity = abs(velocityPxPerSec)
        if (absVelocity <= minVelocityPxPerSec) return initialPositionPx

        val effectiveVelocity = absVelocity - minVelocityPxPerSec
        val displacement = sign(velocityPxPerSec) * (effectiveVelocity / friction)
        return initialPositionPx + displacement
    }

    /**
     * Computes the duration in seconds until a fling with [velocityPxPerSec] decays to [minVelocityPxPerSec].
     */
    fun predictDecayDurationSec(
        velocityPxPerSec: Float,
        friction: Float = DEFAULT_FLING_FRICTION,
        minVelocityPxPerSec: Float = MIN_FLING_VELOCITY_PX_PER_SEC,
    ): Float {
        require(friction > 0f) { "friction must be > 0" }
        val absVelocity = abs(velocityPxPerSec)
        if (absVelocity <= minVelocityPxPerSec) return 0f
        return ln(absVelocity / minVelocityPxPerSec) / friction
    }

    /**
     * Predicts the clamped item index `[0, itemCount - 1]` where a fling will settle using
     * exponential-decay target projection.
     */
    fun predictSnapIndex(
        currentOffsetPx: Float,
        velocityPxPerSec: Float,
        itemSpanPx: Float,
        itemCount: Int,
        friction: Float = DEFAULT_FLING_FRICTION,
    ): Int {
        if (itemCount <= 1 || itemSpanPx <= 0f) return 0
        val targetOffset = predictDecayTarget(
            initialPositionPx = currentOffsetPx,
            velocityPxPerSec = velocityPxPerSec,
            friction = friction,
        )
        return (targetOffset / itemSpanPx).roundToInt().coerceIn(0, itemCount - 1)
    }

    /**
     * Advances a 1D damped harmonic oscillator (`x'' + 2*zeta*w*x' + w^2*(x - target) = 0`)
     * by [dtSec] using symplectic Euler integration, returning `(nextPosition, nextVelocity)`.
     */
    fun stepSpring(
        position: Float,
        velocity: Float,
        target: Float,
        dtSec: Float,
        stiffness: Float = Spring.StiffnessMediumLow,
        dampingRatio: Float = Spring.DampingRatioNoBouncy,
    ): Pair<Float, Float> {
        if (dtSec <= 0f) return position to velocity
        val displacement = position - target
        val damping = 2f * dampingRatio * kotlin.math.sqrt(stiffness)
        val acceleration = -stiffness * displacement - damping * velocity
        val nextVelocity = velocity + acceleration * dtSec
        val nextPosition = position + nextVelocity * dtSec
        return nextPosition to nextVelocity
    }
}
