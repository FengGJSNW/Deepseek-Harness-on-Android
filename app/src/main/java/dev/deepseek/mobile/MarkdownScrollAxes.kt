package dev.deepseek.mobile

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs

internal enum class MarkdownDragAxis {
    Pending,
    Horizontal,
    Vertical,
}

internal fun markdownDragAxis(dx: Float, dy: Float, slop: Float): MarkdownDragAxis =
    when {
        maxOf(abs(dx), abs(dy)) <= slop -> MarkdownDragAxis.Pending
        abs(dx) > abs(dy) -> MarkdownDragAxis.Horizontal
        else -> MarkdownDragAxis.Vertical
    }

/** Decide once per gesture, leave native scrolling/fling/selection intact. No per-move jobs. */
@Composable
internal fun Modifier.markdownScrollAxes(horizontal: ScrollState, vertical: ScrollState): Modifier {
    var axis by remember(horizontal, vertical) { mutableStateOf(MarkdownDragAxis.Pending) }
    val connection =
        remember(horizontal, vertical) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (axis == MarkdownDragAxis.Horizontal || horizontal.isScrollInProgress)
                        Offset(0f, available.y)
                    else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity =
                    if (axis == MarkdownDragAxis.Horizontal || horizontal.isScrollInProgress)
                        Velocity(0f, available.y)
                    else Velocity.Zero
            }
        }
    return pointerInput(horizontal, vertical) {
            awaitEachGesture {
                val down =
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val point = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.size != 1) break
                        if (axis == MarkdownDragAxis.Pending && point.pressed) {
                            val delta = point.position - down.position
                            val decision =
                                markdownDragAxis(delta.x, delta.y, viewConfiguration.touchSlop)
                            if (decision != MarkdownDragAxis.Horizontal || horizontal.maxValue > 0)
                                axis = decision
                        }
                    } while (point.pressed)
                } finally {
                    axis = MarkdownDragAxis.Pending
                }
            }
        }
        .verticalScroll(vertical, enabled = axis != MarkdownDragAxis.Horizontal)
        .nestedScroll(connection)
        .horizontalScroll(horizontal, enabled = axis != MarkdownDragAxis.Vertical)
}
