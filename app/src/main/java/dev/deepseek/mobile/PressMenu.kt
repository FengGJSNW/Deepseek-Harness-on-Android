package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** The original window retains the finger; popup rows contribute bounds in screen coordinates. */
internal class PressMenuTracking {
    private data class Target(val bounds: () -> Rect?, val depth: Int, val choose: () -> Unit)

    private val targets = linkedMapOf<Any, Target>()
    var hovered by mutableStateOf<Any?>(null)
        private set

    var origin = Offset.Zero
        private set
    private var point = Offset.Zero
    private val layers = mutableMapOf<Any, Int>()
    private var landed: Offset? = null
    var dragging by mutableStateOf(false)
        private set

    var finger by mutableStateOf(Offset.Zero)
        private set

    fun layer(token: Any, depth: Int?) {
        if (depth == null) layers.remove(token) else layers[token] = depth
        refresh()
    }

    private fun hit(): Any? {
        val depth = layers.values.maxOrNull() ?: targets.values.maxOfOrNull { it.depth } ?: 0
        return targets.entries
            .lastOrNull { it.value.depth == depth && it.value.bounds()?.contains(point) == true }
            ?.key
    }

    fun refresh() {
        if (!held || !dragging) return
        if (!enteredCard && cards.values.any { it()?.contains(point) == true }) enteredCard = true
        if (landed == null) hovered = hit()
    }

    fun land(id: Any): Boolean {
        if (!held || hovered != id) return false
        landed = point
        hovered = null
        return true
    }

    private val cards = mutableMapOf<Any, () -> Rect?>()
    var enteredCard = false
        private set

    fun card(token: Any, bounds: (() -> Rect?)?) {
        if (bounds == null) cards.remove(token) else cards[token] = bounds
    }

    private var held = false

    fun begin(position: Offset) {
        enteredCard = false
        origin = position
        point = position
        finger = position
        landed = null
        dragging = false
        held = true
        hovered = null
    }

    fun move(position: Offset, slop: Float) {
        point = position
        finger = position
        if (landed != null && (position - landed!!).getDistance() > slop) landed = null
        dragging = dragging || (position - origin).getDistance() > slop
        refresh()
    }

    fun register(id: Any, bounds: () -> Rect?, depth: Int = 0, choose: () -> Unit) {
        targets[id] = Target(bounds, depth, choose)
        refresh()
    }

    fun remove(id: Any) {
        targets.remove(id)
        refresh()
    }

    fun release(position: Offset) {
        point = position
        val target = if (dragging && held && landed == null) targets[hit()] else null
        cancel()
        target?.choose?.invoke()
    }

    fun cancel() {
        held = false
        landed = null
        dragging = false
        hovered = null
    }
}

/** A non-scrolling PopupAnchor opens on down. A stationary release leaves it open. */
internal fun Modifier.openMenuOnDown(
    tracking: PressMenuTracking,
    screenPosition: (Offset) -> Offset,
    start: () -> Boolean,
) =
    pointerInput(tracking) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            down.consume()
            val carry = start()
            if (carry) tracking.begin(screenPosition(down.position))
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val point = screenPosition(change.position)
                    if (change.isConsumed) break
                    change.consume()
                    if (carry) tracking.move(point, viewConfiguration.touchSlop)
                    if (!change.pressed) {
                        if (carry) tracking.release(point)
                        break
                    }
                }
            } finally {
                tracking.cancel()
            }
        }
    }

internal val LocalMenuDepth = staticCompositionLocalOf { 0 }

internal val LocalCarriedMenu = staticCompositionLocalOf<PressMenuTracking?> { null }

@Composable
internal fun Modifier.menuPickTarget(
    tracking: PressMenuTracking?,
    id: Any,
    dwell: Boolean = false,
    onPick: () -> Unit,
): Modifier {
    if (tracking == null) return this
    val action by rememberUpdatedState(onPick)
    val depth = LocalMenuDepth.current
    val haptics = rememberUiHaptics()
    val hovered = tracking.hovered == id
    LaunchedEffect(tracking, id, hovered, dwell) {
        if (hovered) {
            haptics.perform(UiHaptic.Step)
            if (dwell) {
                delay(400)
                if (tracking.land(id)) {
                    action()
                    haptics.perform(UiHaptic.Selection)
                }
            }
        }
    }
    DisposableEffect(tracking, id) { onDispose { tracking.remove(id) } }
    return onGloballyPositioned { coordinates ->
            tracking.register(
                id,
                {
                    if (!coordinates.isAttached) null
                    else {
                        val start = coordinates.localToScreen(Offset.Zero)
                        val end =
                            coordinates.localToScreen(
                                Offset(
                                    coordinates.size.width.toFloat(),
                                    coordinates.size.height.toFloat(),
                                ),
                            )
                        if (!start.isFinite || !end.isFinite) null else Rect(start, end)
                    }
                },
                depth,
            ) {
                action()
            }
        }
        .then(if (hovered) Modifier.background(WhaleTint, ContinuousShape(16.dp)) else Modifier)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun Modifier.pressMenuGesture(
    tracking: PressMenuTracking,
    screenOrigin: () -> Offset,
    enabled: Boolean,
    onHold: () -> Boolean,
): Modifier =
    pointerInput(tracking, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            held.consume()
            val selecting = onHold()
            if (selecting) tracking.begin(screenOrigin() + held.position)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    val position = screenOrigin() + change.position
                    if (!change.pressed) {
                        if (selecting) tracking.release(position)
                        break
                    }
                    if (selecting) tracking.move(position, viewConfiguration.touchSlop)
                }
            } finally {
                tracking.cancel()
            }
        }
    }

@Composable
internal fun PressMenuRow(
    tracking: PressMenuTracking,
    id: String,
    icon: ImageVector,
    title: String,
    onHover: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val action by rememberUpdatedState(onClick)
    val hover by rememberUpdatedState(onHover)
    LaunchedEffect(tracking.hovered == id) {
        if (tracking.hovered == id && hover != null) {
            delay(400)
            hover?.invoke()
        }
    }
    Box(Modifier.menuPickTarget(tracking, id) { action() }) {
        GlassMenuRow(icon, title, iconBeforeText = true, onClick = { action() })
    }
}
