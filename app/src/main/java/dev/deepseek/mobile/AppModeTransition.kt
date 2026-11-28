package dev.deepseek.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex

@Stable
internal class AppModeTransition(initial: String) {
    var displayed by mutableStateOf(initial)
    val visited = mutableStateListOf(initial)
    val chatFraction = Animatable(if (initial == "chat") 1f else 0f)

    fun titleAlpha(work: Boolean): Float = modeTitleAlpha(work, chatFraction.value)

    fun weight(mode: String): Float =
        if (mode == "chat") chatFraction.value else 1f - chatFraction.value
}

internal val LocalAppModeTransition = staticCompositionLocalOf<AppModeTransition?> { null }

/** Titles share one progress value: the old glyphs disappear before the new ones appear. */
internal fun modeTitleAlpha(work: Boolean, chatFraction: Float): Float {
    val phase = if (work) 1f - 2f * chatFraction else 2f * chatFraction - 1f
    val t = phase.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

@Composable
internal fun rememberAppModeTransition(target: String): AppModeTransition {
    val state = remember { AppModeTransition(target) }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(state) {
        val memory =
            context.getSystemService(android.content.Context.ACTIVITY_SERVICE)
                as? android.app.ActivityManager
        if (memory?.isLowRamDevice != true) {
            kotlinx.coroutines.delay(360)
            val other = if (target == "chat") "work" else "chat"
            if (other !in state.visited) state.visited.add(other)
        }
    }
    LaunchedEffect(target) {
        if (target !in state.visited) state.visited.add(target)
        state.displayed = target
        state.chatFraction.animateTo(
            if (target == "chat") 1f else 0f,
            tween(220, easing = FastOutSlowInEasing),
        )
    }
    return state
}

/** Fade between retained scenes; settled hidden pages neither draw nor expose input. */
@Composable
internal fun RetainedModeContent(
    state: AppModeTransition,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(String, Boolean) -> Unit,
) {
    val inheritedAmbient = LocalAmbientMotionAllowed.current
    Box(modifier) {
        state.visited.forEach { mode ->
            key(mode) {
                val active = mode == state.displayed
                Column(
                    Modifier.fillMaxSize()
                        .inactiveIf(!active)
                        .zIndex(if (mode == "chat") 1f else 0f)
                        .graphicsLayer {
                            // Keep Work opaque underneath Chat: fading both layers exposes the
                            // empty window background midway through an otherwise opaque scene.
                            alpha = if (mode == "chat") state.weight(mode) else 1f
                        }
                        .layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            layout(child.width, child.height) {
                                if (active || state.weight(mode) > 0f) child.placeRelative(0, 0)
                            }
                        },
                ) {
                    CompositionLocalProvider(
                        LocalAmbientMotionAllowed provides (inheritedAmbient && active),
                        LocalAppModeTransition provides state,
                    ) {
                        content(mode, active)
                    }
                }
            }
        }
    }
}
