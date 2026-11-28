package dev.deepseek.mobile

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/** Popup's visible window may already exclude the IME; never subtract it a second time. */
internal fun menuViewportBottom(visibleHeight: Int, rootHeight: Int, inset: Int): Int =
    minOf(visibleHeight, (rootHeight - inset).coerceAtLeast(0))

internal fun editMenuPosition(
    selection: Rect,
    menu: IntSize,
    windowWidth: Int,
    top: Int,
    bottom: Int,
    margin: Int,
    gap: Int,
): IntOffset {
    val above = selection.top.toInt() - gap - menu.height
    val below = selection.bottom.toInt() + gap
    val y = if (above >= top || below + menu.height > bottom) above else below
    return IntOffset(
        (selection.center.x.toInt() - menu.width / 2).coerceIn(
            margin,
            (windowWidth - margin - menu.width).coerceAtLeast(margin),
        ),
        y.coerceIn(top, (bottom - menu.height).coerceAtLeast(top)),
    )
}

internal fun heldMenuPosition(
    finger: Offset,
    menu: IntSize,
    windowWidth: Int,
    top: Int,
    bottom: Int,
    margin: Int,
    gap: Int,
): IntOffset {
    val below = finger.y.toInt() + gap
    val above = finger.y.toInt() - gap - menu.height
    val y = if (below + menu.height <= bottom) below else above
    return IntOffset(
        (finger.x.toInt() - menu.width).coerceIn(
            margin,
            (windowWidth - margin - menu.width).coerceAtLeast(margin),
        ),
        y.coerceIn(top, (bottom - menu.height).coerceAtLeast(top)),
    )
}
