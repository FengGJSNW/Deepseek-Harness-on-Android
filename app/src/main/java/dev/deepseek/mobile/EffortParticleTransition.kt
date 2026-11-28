package dev.deepseek.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import kotlinx.coroutines.launch

// Timings and displacements from 模型强度组件-动效样本.html. Distances use its 36px rail.
internal val EffortParticleEaseIn = CubicBezierEasing(.42f, 0f, 1f, 1f)
internal val EffortParticleEaseOut = CubicBezierEasing(0f, 0f, .58f, 1f)
internal val EffortParticleEaseInOut = CubicBezierEasing(.42f, 0f, .58f, 1f)

@Stable
internal class EffortParticleTransition(fast: Boolean, maximum: Boolean) {
    val streamAlpha = Animatable(if (fast) 1f else 0f)
    val floatingAlpha = Animatable(if (!fast && maximum) 1f else 0f)
    val floatingShift = Animatable(0f)
    val tickAlpha = Animatable(if (fast) 0f else 1f)
    val tickScale = Animatable(if (fast) .75f else 1f)
    val tickShift = Animatable(if (fast) -127.5f else 0f)
}

@Composable
internal fun rememberEffortParticleTransition(
    speed: ApiSpeed,
    maximum: Boolean,
    animate: Boolean,
): EffortParticleTransition {
    val fast = speed != ApiSpeed.STANDARD
    val state = remember { EffortParticleTransition(fast, maximum) }
    var previousFast by remember { mutableStateOf(fast) }
    var previousMaximum by remember { mutableStateOf(maximum) }
    // Fast -> Ultra Fast changes velocity without restarting the departure choreography.
    LaunchedEffect(fast, maximum, animate) {
        val wasFast = previousFast
        val wasMaximum = previousMaximum
        previousFast = fast
        previousMaximum = maximum
        if (!animate) {
            state.streamAlpha.snapTo(if (fast) 1f else 0f)
            state.floatingAlpha.snapTo(if (!fast && maximum) 1f else 0f)
            state.floatingShift.snapTo(0f)
            return@LaunchedEffect
        }
        launch {
            state.streamAlpha.animateTo(
                if (fast) 1f else 0f,
                tween(
                    if (fast) {
                        if (maximum) 250 else 80
                    } else if (maximum) 300 else 250,
                    delayMillis = if (!fast && wasFast && maximum) 100 else 0,
                    easing = if (fast) EffortParticleEaseIn else EffortParticleEaseInOut,
                ),
            )
        }
        if (fast && !wasFast && wasMaximum) {
            // Keep the old floating layer visible while it accelerates away to the left.
            launch {
                state.floatingAlpha.animateTo(0f, tween(550, 1000, EffortParticleEaseIn))
            }
            state.floatingShift.animateTo(-165f, tween(1350, 200, EffortParticleEaseIn))
        } else if (!fast && maximum) {
            if (state.floatingAlpha.value < .01f)
                state.floatingShift.snapTo(if (wasFast) 42f else 0f)
            launch {
                state.floatingAlpha.animateTo(1f, tween(500, if (wasFast) 50 else 0, LinearEasing))
            }
            state.floatingShift.animateTo(
                0f,
                tween(500, if (wasFast) 50 else 0, EffortParticleEaseOut),
            )
        } else {
            state.floatingAlpha.animateTo(0f, tween(250))
            state.floatingShift.snapTo(0f)
        }
    }
    LaunchedEffect(fast, animate) {
        if (!animate) {
            state.tickAlpha.snapTo(if (fast) 0f else 1f)
            state.tickScale.snapTo(if (fast) .75f else 1f)
            state.tickShift.snapTo(if (fast) -127.5f else 0f)
        } else if (fast) {
            launch {
                state.tickScale.animateTo(
                    .75f,
                    tween(800, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)),
                )
            }
            launch { state.tickAlpha.animateTo(0f, tween(500, 700, EffortParticleEaseInOut)) }
            state.tickShift.animateTo(-127.5f, tween(1150, 50, EffortParticleEaseInOut))
        } else {
            // Hidden dots return from the right; rapid reversals retain visible positions.
            if (state.tickAlpha.value < .01f) state.tickShift.snapTo(15f)
            launch { state.tickScale.animateTo(1f, tween(350, easing = EffortParticleEaseInOut)) }
            launch { state.tickAlpha.animateTo(1f, tween(350, easing = EffortParticleEaseInOut)) }
            state.tickShift.animateTo(0f, tween(350, easing = EffortParticleEaseOut))
        }
    }
    return state
}
