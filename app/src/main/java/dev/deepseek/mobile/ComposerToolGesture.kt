package dev.deepseek.mobile

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates

internal const val ToolOrganizeDwellMillis = 580L

/**
 * The original toolbar node owns the pointer until UP, including while a popup window is visible.
 */
internal fun Modifier.composerToolGesture(
    id: String,
    shelf: ToolShelf,
    tracking: PressMenuTracking,
    coordinates: () -> LayoutCoordinates?,
    canOpen: () -> Boolean,
    menu: (Boolean) -> Unit,
    lift: () -> Unit,
): Modifier =
    pointerInput(id, shelf, tracking) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val plane = coordinates()?.takeIf { it.isAttached } ?: return@awaitEachGesture
            held.consume()
            var local = held.position
            fun pickUp() {
                tracking.cancel()
                menu(false)
                shelf.start(
                    id,
                    plane.localToRoot(local),
                    plane.localToRoot(Offset(plane.size.width / 2f, plane.size.height / 2f)),
                    viewConfiguration.touchSlop,
                )
                lift()
            }
            var released = false
            try {
                if (shelf.open || !canOpen()) pickUp()
                else {
                    tracking.begin(plane.localToScreen(local))
                    menu(true)
                    // Crossing any part of the card permanently commits this press to its options.
                    val finished =
                        withTimeoutOrNull(ToolOrganizeDwellMillis) {
                            while (!tracking.enteredCard && !released) {
                                val change =
                                    awaitPointerEvent(PointerEventPass.Initial).changes.first {
                                        it.id == down.id
                                    }
                                local = change.position
                                if (change.isConsumed || !plane.isAttached)
                                    return@withTimeoutOrNull true
                                change.consume()
                                val screen = plane.localToScreen(local)
                                tracking.move(screen, viewConfiguration.touchSlop)
                                if (!change.pressed) {
                                    tracking.release(screen)
                                    released = true
                                }
                            }
                            released
                        }
                    if (finished == true) return@awaitEachGesture
                    if (finished == null && !tracking.enteredCard && plane.isAttached) pickUp()
                }
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    // Compose represents Android CANCEL as an already-consumed final change.
                    if (
                        !plane.isAttached ||
                            (change.isConsumed && (!change.pressed || shelf.carrying != id))
                    )
                        break
                    change.consume()
                    local = change.position
                    if (shelf.carrying == id) {
                        shelf.finger = plane.localToRoot(local)
                        if (!change.pressed) shelf.release()
                    } else {
                        val point = plane.localToScreen(local)
                        tracking.move(point, viewConfiguration.touchSlop)
                        if (!change.pressed) tracking.release(point)
                    }
                    if (!change.pressed) break
                }
            } finally {
                tracking.cancel()
                if (shelf.carrying == id) shelf.finishDrag()
            }
        }
    }
