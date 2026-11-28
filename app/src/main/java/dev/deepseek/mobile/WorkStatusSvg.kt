package dev.deepseek.mobile

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

/** Native paths and per-property curves from the supplied SVG demo. No WebView or frame assets. */
internal class StatusCurve(private vararg val points: Float) {
    init {
        require(points.size >= 2 && points.size % 2 == 0)
    }

    fun at(progress: Float): Float {
        if (progress <= points[0]) return points[1]
        for (i in 2 until points.size step 2) {
            if (progress <= points[i]) {
                val t = (progress - points[i - 2]) / (points[i] - points[i - 2])
                return points[i - 1] + (points[i + 1] - points[i - 1]) * t
            }
        }
        return points.last()
    }
}

internal data class StatusSvgTrack(
    val alpha: StatusCurve? = null,
    val x: StatusCurve? = null,
    val y: StatusCurve? = null,
    val sx: StatusCurve? = null,
    val sy: StatusCurve? = null,
    val rotation: StatusCurve? = null,
    val reveal: StatusCurve? = null,
)

internal class StatusSvgNode(
    data: String = "",
    val track: String = "",
    val fill: Boolean = false,
    val width: Float = 1.5f,
    val alpha: Float = 1f,
    val viewCenter: Boolean = false,
    // x, y, width, height, viewBox width, viewBox height; only the terminal's clipped interior.
    val viewport: FloatArray? = null,
    val children: List<StatusSvgNode> = emptyList(),
) {
    val path: Path? =
        data
            .takeIf { it.isNotEmpty() }
            ?.let {
                androidx.core.graphics.PathParser.createPathFromPathData(it)
            }
    val bounds: RectF =
        RectF().apply {
            if (path != null) path.computeBounds(this, true)
            else if (viewport != null)
                set(viewport[0], viewport[1], viewport[0] + viewport[2], viewport[1] + viewport[3])
            else if (children.isNotEmpty()) {
                set(children.first().bounds)
                children.drop(1).forEach {
                    left = minOf(left, it.bounds.left)
                    top = minOf(top, it.bounds.top)
                    right = maxOf(right, it.bounds.right)
                    bottom = maxOf(bottom, it.bounds.bottom)
                }
            }
        }
    val contours: List<PathMeasure> =
        if (path == null || WorkStatusTracks.values[track]?.reveal == null) emptyList()
        else
            buildList {
                val measure = PathMeasure(path, false)
                do {
                    val contour = Path()
                    measure.getSegment(0f, measure.length, contour, true)
                    add(PathMeasure(contour, false))
                } while (measure.nextContour())
            }
    val length = contours.sumOf { it.length.toDouble() }.toFloat()
}

internal data class StatusSvgScene(val seconds: Float, val nodes: List<StatusSvgNode>)

private class StatusSvgPainter {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val segment = Path()

    fun draw(
        canvas: Canvas,
        node: StatusSvgNode,
        progress: Float,
        color: Int,
        parentAlpha: Float = 1f,
    ) {
        val track = WorkStatusTracks.values[node.track]
        val alpha = parentAlpha * (track?.alpha?.at(progress) ?: node.alpha)
        if (alpha <= 0f) return
        val save = canvas.save()
        val cx = if (node.viewCenter) 12f else node.bounds.centerX()
        val cy = if (node.viewCenter) 12f else node.bounds.centerY()
        canvas.translate(track?.x?.at(progress) ?: 0f, track?.y?.at(progress) ?: 0f)
        canvas.translate(cx, cy)
        canvas.rotate(track?.rotation?.at(progress) ?: 0f)
        canvas.scale(track?.sx?.at(progress) ?: 1f, track?.sy?.at(progress) ?: 1f)
        canvas.translate(-cx, -cy)
        node.viewport?.let { v ->
            canvas.translate(v[0], v[1])
            canvas.clipRect(0f, 0f, v[2], v[3])
            val scale = minOf(v[2] / v[4], v[3] / v[5])
            canvas.translate((v[2] - v[4] * scale) / 2f, (v[3] - v[5] * scale) / 2f)
            canvas.scale(scale, scale)
        }
        node.path?.let { path ->
            paint.color = color
            paint.alpha = (android.graphics.Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt()
            paint.style = if (node.fill) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = node.width
            val reveal = track?.reveal?.at(progress)?.coerceIn(0f, 1f) ?: 1f
            if (reveal >= 1f) canvas.drawPath(path, paint)
            else if (reveal > 0f) {
                segment.rewind()
                var remaining = node.length * reveal
                node.contours.forEach { contour ->
                    if (remaining > 0f)
                        contour.getSegment(0f, minOf(remaining, contour.length), segment, true)
                    remaining -= contour.length
                }
                canvas.drawPath(segment, paint)
            }
        }
        node.children.forEach { draw(canvas, it, progress, color, alpha) }
        canvas.restoreToCount(save)
    }
}

@Composable
internal fun WorkStatusIcon(
    kind: WorkStatusKind,
    status: String,
    modifier: Modifier = Modifier,
    color: Color = WhaleMuted,
) {
    val phase = workStatusPhase(status)
    var previous by remember(kind) { mutableStateOf(phase) }
    val settling =
        remember(kind, phase) {
            kind == WorkStatusKind.TERMINAL &&
                previous == WorkStatusPhase.ACTIVE &&
                phase in setOf(WorkStatusPhase.COMPLETED, WorkStatusPhase.FAILED)
        }
    SideEffect { previous = phase }
    val clock =
        rememberWorkStatusClock(
            kind to phase,
            phase == WorkStatusPhase.ACTIVE || settling,
            if (settling) .82f * WORK_STATUS_PACE else null,
        )
    val painter = remember { StatusSvgPainter() }
    val moving =
        remember(kind, phase) {
            if (phase == WorkStatusPhase.ACTIVE) WorkStatusArtwork.motion(kind) else null
        }
    val ink = if (phase == WorkStatusPhase.FAILED) Color(0xFFB14940) else color
    val still = remember(kind, phase) { WorkStatusArtwork.still(kind, phase) }
    Canvas(modifier) {
        val seconds = clock.value
        val animated = seconds.isFinite() && phase == WorkStatusPhase.ACTIVE
        val scene = if (animated && moving != null) moving else still
        val progress =
            when {
                animated -> (seconds / (scene.seconds * WORK_STATUS_PACE)) % 1f
                settling && seconds.isFinite() ->
                    (seconds / (.82f * WORK_STATUS_PACE)).coerceIn(0f, 1f)
                else -> 1f
            }
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        val scale = minOf(size.width, size.height) / 24f
        canvas.translate((size.width - 24f * scale) / 2f, (size.height - 24f * scale) / 2f)
        canvas.scale(scale, scale)
        scene.nodes.forEach { painter.draw(canvas, it, progress, ink.toArgb()) }
        canvas.restoreToCount(save)
    }
}
