package dev.deepseek.mobile

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

/** Observe completed outside taps without taking scrolls or selection-handle gestures. */
@Composable
internal fun Modifier.dismissPrismSelectionOnTap(): Modifier {
    val view = LocalView.current
    val focus = LocalFocusManager.current
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { coordinates = it }
        .pointerInput(view, focus) {
            awaitEachGesture {
                val down =
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val session = TextSelectionSession.current
                val layout = coordinates
                var outside =
                    session?.selecting == true &&
                        session.active &&
                        session.owner.rootView === view.rootView &&
                        layout?.isAttached == true &&
                        !session.anchor
                            .inflate(24.dp.toPx())
                            .contains(layout.localToScreen(down.position))
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.firstOrNull { it.id == down.id }
                    if (
                        pointer == null ||
                            event.changes.size != 1 ||
                            (pointer.position - down.position).getDistance() >
                                viewConfiguration.touchSlop
                    )
                        outside = false
                    if (event.changes.none { it.pressed }) {
                        if (
                            outside &&
                                session === TextSelectionSession.current &&
                                session?.active == true &&
                                pointer != null &&
                                // ACTION_CANCEL synthesizes consumed up changes; it is not a tap.
                                pointer.changedToUp() &&
                                pointer.uptimeMillis - down.uptimeMillis <
                                    viewConfiguration.longPressTimeoutMillis
                        ) {
                            // Finishing ActionMode alone leaves Compose's selected range focused;
                            // its next update would open the toolbar again.
                            session.finish()
                            focus.clearFocus()
                        }
                        break
                    }
                }
            }
        }
}
