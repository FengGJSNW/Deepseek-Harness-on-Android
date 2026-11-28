package dev.deepseek.mobile

import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

// The ripple reaches 35 dp; reserve its stroke and the outward cloud fragments as well.
internal val WhaleBubbleDrawingOutset = 40.dp

/** Enlarge only the animation layer; its anchor, measured footprint and hit region stay put. */
internal fun Modifier.whaleBubbleDrawingRoom(): Modifier = layout { measurable, constraints ->
    val gutter = WhaleBubbleDrawingOutset.roundToPx()
    val child =
        measurable.measure(constraints.offset(horizontal = gutter * 2, vertical = gutter * 2))
    layout(
        (child.width - gutter * 2).coerceAtLeast(0),
        (child.height - gutter * 2).coerceAtLeast(0),
    ) {
        child.place(-gutter, -gutter)
    }
}

/** All control points, including the formerly overflowing lobe, stay inside the stroke inset. */
internal fun whaleThoughtShape(onRight: Boolean, inset: Float): Shape = GenericShape { size, _ ->
    val edge = inset.coerceIn(0f, minOf(size.width, size.height) / 2f)
    val w = (size.width - edge * 2f).coerceAtLeast(0f)
    val h = (size.height - edge * 2f).coerceAtLeast(0f)
    fun x(fraction: Float): Float {
        val safe = (fraction + .02f) / 1.06f
        return edge + w * if (onRight) safe else 1f - safe
    }
    fun y(fraction: Float) = edge + h * (fraction + .02f) / 1.03f
    moveTo(x(.10f), y(.72f))
    cubicTo(x(-.02f), y(.64f), x(.01f), y(.35f), x(.12f), y(.30f))
    cubicTo(x(.08f), y(.10f), x(.28f), y(-.01f), x(.43f), y(.10f))
    cubicTo(x(.58f), y(-.02f), x(.80f), y(.03f), x(.83f), y(.20f))
    cubicTo(x(1.03f), y(.18f), x(1.04f), y(.49f), x(.95f), y(.56f))
    cubicTo(x(1.02f), y(.82f), x(.78f), y(.97f), x(.60f), y(.90f))
    cubicTo(x(.52f), y(1.01f), x(.30f), y(.98f), x(.26f), y(.89f))
    cubicTo(x(.17f), y(.94f), x(.05f), y(.87f), x(.10f), y(.72f))
    close()
}
