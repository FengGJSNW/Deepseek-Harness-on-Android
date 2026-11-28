package dev.deepseek.mobile

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext

internal fun effortFlowVelocity(speed: ApiSpeed): Float =
    // Visual flow is intentionally gentler than the model's service-speed multiplier.
    when (speed) {
        ApiSpeed.STANDARD -> 0f
        ApiSpeed.FAST -> 1f / 1.9f
        ApiSpeed.ULTRAFAST -> 1.6f / 1.9f
    }

/**
 * Velocity is itself spring-driven; travel remains continuous through starts, stops and reversals.
 */
@Stable
internal class EffortFlowMotion {
    var travel by mutableFloatStateOf(0f)
        private set

    var velocity by mutableFloatStateOf(0f)
        private set

    private var acceleration = 0f
    val moving
        get() = velocity > 0f || acceleration != 0f

    val visibility
        get() = (velocity / effortFlowVelocity(ApiSpeed.FAST)).coerceIn(0f, 1f)

    fun halt() {
        velocity = 0f
        acceleration = 0f
    }

    fun advance(seconds: Float, target: Float) {
        if (seconds <= 0f) return
        val dt = seconds.toDouble()
        val rate = 12.0
        val difference = velocity.toDouble() - target
        val tangent = acceleration + rate * difference
        val decay = exp(-rate * dt)
        val distance =
            target * dt +
                difference * (1.0 - decay) / rate +
                tangent * (1.0 - (1.0 + rate * dt) * decay) / (rate * rate)
        travel += distance.coerceAtLeast(0.0).toFloat()
        velocity = (target + (difference + tangent * dt) * decay).toFloat().coerceAtLeast(0f)
        acceleration = ((acceleration - rate * tangent * dt) * decay).toFloat()
        if (abs(velocity - target) < .0005f && abs(acceleration) < .003f) {
            velocity = target
            acceleration = 0f
        }
        if (velocity == 0f && acceleration < 0f) acceleration = 0f
    }
}

@Composable
internal fun rememberEffortSpeedFlow(speed: ApiSpeed, animate: Boolean): EffortFlowMotion {
    val motion = remember { EffortFlowMotion() }
    LaunchedEffect(speed, animate) {
        if (!animate) {
            motion.halt()
            return@LaunchedEffect
        }
        val target = effortFlowVelocity(speed)
        if (target == 0f && !motion.moving) return@LaunchedEffect
        val context = currentCoroutineContext()
        var previous = withInfiniteAnimationFrameNanos { it }
        while (target > 0f || motion.moving) {
            val now = withInfiniteAnimationFrameNanos { it }
            val scale = context[MotionDurationScale]?.scaleFactor ?: 1f
            if (scale <= 0f || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                motion.halt()
                break
            }
            val delta = ((now - previous) / 1_000_000_000f).coerceAtMost(.05f)
            motion.advance((delta / scale).coerceAtMost(.05f), target)
            previous = now
        }
    }
    return motion
}

internal data class EffortSpeedBubble(
    val x: Float,
    val y: Float,
    val radius: Float,
    val alpha: Float,
)

internal fun effortSpeedBubble(index: Int, travel: Float): EffortSpeedBubble {
    // HTML travel: 14 staggered paths, 1.9s with seeded +/-20% speed variation.
    val variation = 1f + (effortParticleRandom(index, 21).toFloat() - .5f) * .4f
    val raw = (travel - index / 14f) * variation
    val phase = raw - floor(raw)
    val x = 1f - phase
    val fade = (min(phase, 1f - phase) / .08f).coerceIn(0f, 1f)
    return EffortSpeedBubble(
        x,
        .12f + .76f * effortParticleRandom(index, 23).toFloat(),
        1.5f * (.5f + .45f * effortParticleRandom(index, 12).toFloat()),
        fade * (.4f + .6f * effortParticleRandom(index, 11).toFloat()),
    )
}

internal fun DrawScope.drawEffortSpeedBubbles(
    bounds: Rect,
    travel: Float,
    alpha: Float,
) {
    repeat(14) { index ->
        val bubble = effortSpeedBubble(index, travel)
        val opacity = bubble.alpha * alpha
        if (opacity <= 0f) return@repeat
        val point =
            Offset(bounds.left + bounds.width * bubble.x, bounds.top + bounds.height * bubble.y)
        val radius = bubble.radius.dp.toPx()
        val glow = radius + 2.33.dp.toPx()
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = opacity * .34f), Color.Transparent),
                point,
                glow,
            ),
            glow,
            point,
        )
        drawCircle(Color.White.copy(alpha = opacity * .72f), radius, point)
    }
}
