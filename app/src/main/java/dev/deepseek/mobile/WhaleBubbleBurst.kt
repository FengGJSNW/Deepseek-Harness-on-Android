package dev.deepseek.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal const val WhaleBubbleBurstDurationMs = 360

internal data class WhaleBubbleBurstFrame(
    val scaleX: Float,
    val scaleY: Float,
    val bodyAlpha: Float,
    val spread: Float,
    val debrisAlpha: Float,
)

/** Short indentation, elastic opening, then an outward puff with no retained frame loop. */
internal fun whaleBubbleBurstFrame(progress: Float): WhaleBubbleBurstFrame {
    val t = progress.coerceIn(0f, 1f)
    fun smooth(value: Float): Float {
        val v = value.coerceIn(0f, 1f)
        return v * v * (3f - 2f * v)
    }
    val press = smooth(t / .14f)
    val release = smooth((t - .14f) / .12f)
    val flight = ((t - .24f) / .76f).coerceIn(0f, 1f)
    return WhaleBubbleBurstFrame(
        scaleX = 1f - .06f * press + .14f * release,
        scaleY = 1f - .10f * press + .17f * release,
        bodyAlpha = 1f - smooth((t - .24f) / .14f),
        spread = 1f - (1f - flight) * (1f - flight) * (1f - flight),
        debrisAlpha = smooth(flight / .12f) * (1f - smooth((flight - .14f) / .86f)),
    )
}

@Composable
internal fun WhaleBubbleBurst(
    progress: () -> Float,
    origin: () -> Offset,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val frame = whaleBubbleBurstFrame(progress())
        if (frame.debrisAlpha <= 0f) return@Canvas
        val point = origin()
        val hit = Offset(size.width * point.x, size.height * point.y)
        val ink = Color(0xFF536BA9).copy(alpha = frame.debrisAlpha * .7f)
        drawCircle(
            ink.copy(alpha = ink.alpha * (1f - frame.spread)),
            radius = (5f + 30f * frame.spread).dp.toPx(),
            center = hit,
            style = Stroke(1.2.dp.toPx()),
        )
        repeat(8) { index ->
            val angle = (index + .25f) * PI.toFloat() / 4f
            val start =
                Offset(
                    size.width * (.5f + .40f * cos(angle)),
                    size.height * (.43f + .32f * sin(angle)),
                )
            val delta = start - hit
            val direction = delta / delta.getDistance().coerceAtLeast(1f)
            val center = start + direction * ((18f + index % 3 * 5f) * frame.spread).dp.toPx()
            val radius = ((5f + index % 3) * (1f - frame.spread * .65f)).dp.toPx()
            drawCircle(Color.White.copy(alpha = frame.debrisAlpha * .9f), radius, center)
            drawArc(
                color = ink,
                startAngle = index * 45f - 65f,
                sweepAngle = 135f,
                useCenter = false,
                topLeft = center - Offset(radius, radius),
                size = Size(radius * 2f, radius * 2f),
                style = Stroke(1.3.dp.toPx(), cap = StrokeCap.Round),
            )
            drawCircle(
                ink,
                radius = (1.5f * (1f - frame.spread * .7f)).dp.toPx(),
                center = center + direction * (8f * frame.spread).dp.toPx(),
            )
        }
    }
}
