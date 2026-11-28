package dev.deepseek.mobile

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize

/** Only explicitly registered controls in one composer can switch its active pane. */
internal class MenuAnchorGroup {
    private data class Target(val bounds: () -> Rect, val activate: () -> Boolean)

    private val targets = linkedMapOf<Any, Target>()

    fun register(id: Any, bounds: () -> Rect, activate: () -> Boolean) {
        targets[id] = Target(bounds, activate)
    }

    fun remove(id: Any) {
        targets.remove(id)
    }

    fun activateAt(point: Offset, except: Any): Boolean =
        targets.entries
            .lastOrNull { (id, target) ->
                id !== except && target.bounds().contains(point)
            }
            ?.value
            ?.activate
            ?.invoke() == true
}

internal val LocalMenuAnchorGroup = staticCompositionLocalOf<MenuAnchorGroup?> { null }

/** One modal hit surface covers the window; the small optical surface keeps its own bounds. */
@Composable
internal fun MenuDismissSurface(
    window: IntSize,
    expanded: Boolean,
    card: () -> Rect,
    canClose: () -> Boolean,
    close: () -> Unit,
    onAnchorPress: (Offset) -> Boolean = { false },
    content: @Composable () -> Unit,
) {
    val currentCard by rememberUpdatedState(card)
    val currentClose by rememberUpdatedState(close)
    val currentAnchorPress by rememberUpdatedState(onAnchorPress)
    val currentCanClose by rememberUpdatedState(canClose)
    val isExpanded by rememberUpdatedState(expanded)
    val density = LocalDensity.current
    Box(
        Modifier.requiredSize(
                with(density) { window.width.toDp() },
                with(density) { window.height.toDp() },
            )
            .testTag("menu-dismiss-layer")
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(false, PointerEventPass.Initial)
                    // Clamping near the IME can overlap the card and its source button.
                    // Registered controls take precedence over that optical card rectangle.
                    val handled = currentAnchorPress(down.position)
                    if (handled || !isExpanded || !currentCard().contains(down.position)) {
                        down.consume()
                        val dismiss = !handled && isExpanded && currentCanClose()
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        if (dismiss) currentClose()
                    }
                }
            },
    ) {
        content()
    }
}
