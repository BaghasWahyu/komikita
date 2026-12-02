package eu.kanade.presentation.util

import androidx.compose.animation.core.Spring
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InteractionPhysicsTest {

    @Test
    fun decayTargetMatchesAnalyticalIntegralAndRespectsStopThreshold() {
        val belowThreshold = InteractionPhysics.predictDecayTarget(
            initialPositionPx = 100f,
            velocityPxPerSec = 5f,
            friction = 4f,
            minVelocityPxPerSec = 10f,
        )
        belowThreshold shouldBe 100f

        // (410 - 10) / 4 = 100px forward displacement
        val forward = InteractionPhysics.predictDecayTarget(
            initialPositionPx = 50f,
            velocityPxPerSec = 410f,
            friction = 4f,
            minVelocityPxPerSec = 10f,
        )
        forward shouldBe (150f plusOrMinus 1e-3f)

        val backward = InteractionPhysics.predictDecayTarget(
            initialPositionPx = 500f,
            velocityPxPerSec = -410f,
            friction = 4f,
            minVelocityPxPerSec = 10f,
        )
        backward shouldBe (400f plusOrMinus 1e-3f)
    }

    @Test
    fun decayDurationScalesLogarithmicallyWithInitialVelocity() {
        InteractionPhysics.predictDecayDurationSec(velocityPxPerSec = 5f) shouldBe 0f

        val slowDuration = InteractionPhysics.predictDecayDurationSec(velocityPxPerSec = 200f, friction = 4f)
        val fastDuration = InteractionPhysics.predictDecayDurationSec(velocityPxPerSec = 2000f, friction = 4f)
        fastDuration shouldBeGreaterThan slowDuration
    }

    @Test
    fun predictSnapIndexClampsToValidItemRange() {
        // Current offset 200px (index 2 of 100px items), fling +810px/s with friction 4 -> +200px -> index 4
        val forwardSnap = InteractionPhysics.predictSnapIndex(
            currentOffsetPx = 200f,
            velocityPxPerSec = 810f,
            itemSpanPx = 100f,
            itemCount = 10,
            friction = 4f,
        )
        forwardSnap shouldBe 4

        val clampedMax = InteractionPhysics.predictSnapIndex(
            currentOffsetPx = 800f,
            velocityPxPerSec = 5000f,
            itemSpanPx = 100f,
            itemCount = 10,
            friction = 4f,
        )
        clampedMax shouldBe 9

        val clampedMin = InteractionPhysics.predictSnapIndex(
            currentOffsetPx = 100f,
            velocityPxPerSec = -5000f,
            itemSpanPx = 100f,
            itemCount = 10,
            friction = 4f,
        )
        clampedMin shouldBe 0
    }

    @Test
    fun criticallyDampedSpringConvergesSmoothlyWithoutOvershoot() {
        var pos = 0f
        var vel = 0f
        val target = 100f
        val dt = 1f / 120f

        repeat(180) {
            val (nextPos, nextVel) = InteractionPhysics.stepSpring(
                position = pos,
                velocity = vel,
                target = target,
                dtSec = dt,
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
            )
            nextPos shouldBeLessThan (target + 0.5f)
            pos = nextPos
            vel = nextVel
        }

        pos shouldBe (target plusOrMinus 0.5f)
    }
}
