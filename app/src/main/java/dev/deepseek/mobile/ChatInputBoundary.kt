package dev.deepseek.mobile

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates

@Stable
internal class ChatInputBoundary {
    var root: LayoutCoordinates? = null
    var composer = Rect.Zero
    var open by mutableStateOf(false)
    var dismissal by mutableIntStateOf(0)
        private set

    fun dismiss() {
        if (open) dismissal++
    }
}

/** Observe taps on the parent without consuming the child message/toolbar gesture. */
internal fun Modifier.dismissChatPanelOutside(boundary: ChatInputBoundary) =
    pointerInput(boundary) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val coordinates = boundary.root
            var outside =
                boundary.open &&
                    coordinates?.isAttached == true &&
                    !boundary.composer.contains(coordinates.localToWindow(down.position))
            var event = awaitPointerEvent(PointerEventPass.Initial)
            while (true) {
                val pointer = event.changes.firstOrNull { it.id == down.id }
                if (
                    pointer == null ||
                        event.changes.size > 1 ||
                        (pointer.position - down.position).getDistance() >
                            viewConfiguration.touchSlop
                )
                    outside = false
                if (event.changes.none { it.pressed }) {
                    if (outside) boundary.dismiss()
                    break
                }
                event = awaitPointerEvent(PointerEventPass.Initial)
            }
        }
    }
