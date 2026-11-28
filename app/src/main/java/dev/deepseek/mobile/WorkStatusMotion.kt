package dev.deepseek.mobile

import android.animation.ValueAnimator
import android.icu.text.BreakIterator
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext

// User-selected fast preset from the v3 demo (standard .72, fast .55).
internal const val WORK_STATUS_PACE = .55f

internal enum class WorkStatusKind {
    TERMINAL,
    THINK,
    COMPACT,
    READ,
    SEARCH,
    EDIT,
    CREATE,
    WEB,
    MCP,
    TOOL,
    AGENT,
    WAIT,
    UPLOAD,
    DOWNLOAD,
    RESPONSE,
}

internal enum class WorkStatusPhase {
    ACTIVE,
    COMPLETED,
    FAILED,
    CANCELLED,
    QUEUED,
    IDLE,
}

internal fun workStatusPhase(status: String) =
    when (status) {
        "running",
        "reviewing",
        "thinking",
        "streaming" -> WorkStatusPhase.ACTIVE
        "done",
        "completed",
        "success" -> WorkStatusPhase.COMPLETED
        "error",
        "failed",
        "denied" -> WorkStatusPhase.FAILED
        "cancelled",
        "interrupted",
        "stopped",
        "stopping" -> WorkStatusPhase.CANCELLED
        "queued",
        "waiting",
        "paused" -> WorkStatusPhase.QUEUED
        else -> WorkStatusPhase.IDLE
    }

/** Classify actual tool names, never turn a finished animation into a task outcome. */
internal fun workStatusKind(action: String): WorkStatusKind = workActivityOperation(action).kind

/** A stopped parent cannot leave an unfinished child animating or imply that it succeeded. */
internal fun workActivityStatus(status: String, parent: String): String =
    if (
        workStatusPhase(parent) in
            setOf(WorkStatusPhase.COMPLETED, WorkStatusPhase.FAILED, WorkStatusPhase.CANCELLED) &&
            (workStatusPhase(status) == WorkStatusPhase.ACTIVE ||
                status in setOf("waiting", "queued"))
    )
        if (parent == "stopping") "stopping" else "interrupted"
    else status

internal fun workStatusKind(phase: AvatarPhase) =
    when (phase) {
        AvatarPhase.THINKING -> WorkStatusKind.THINK
        AvatarPhase.WRITING -> WorkStatusKind.RESPONSE
        AvatarPhase.WAITING -> WorkStatusKind.WAIT
        else -> WorkStatusKind.TOOL
    }

/** State is consumed only during drawing. Background/retained pages own no running frame loop. */
@Composable
internal fun rememberWorkStatusClock(
    key: Any,
    active: Boolean,
    finishAfter: Float? = null,
): State<Float> {
    if (!active) return remember { mutableFloatStateOf(Float.NaN) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ambient = LocalAmbientMotionAllowed.current
    var resumed by
        remember(lifecycle) {
            mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val enabled = active && ambient && resumed && ValueAnimator.areAnimatorsEnabled()
    val clock = remember(key) { mutableFloatStateOf(if (enabled) 0f else Float.NaN) }
    val elapsedHolder = remember(key) { floatArrayOf(0f) }
    LaunchedEffect(key, enabled, finishAfter) {
        clock.floatValue = if (enabled) elapsedHolder[0] else Float.NaN
        if (!enabled) return@LaunchedEffect
        suspend fun frame(): Long =
            if (finishAfter == null) withInfiniteAnimationFrameNanos { it }
            else withFrameNanos { it }
        try {
            var previous = frame()
            var elapsed = elapsedHolder[0]
            while (true) {
                val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
                if (scale <= 0f || !ValueAnimator.areAnimatorsEnabled()) {
                    clock.floatValue = Float.NaN
                    break
                }
                clock.floatValue = elapsed
                if (finishAfter != null && elapsed >= finishAfter) break
                val now = frame()
                elapsed += (now - previous) / (1_000_000_000f * scale)
                elapsedHolder[0] = elapsed
                previous = now
            }
        } catch (cancelled: CancellationException) {
            // Animation policy cancellation restores the complete static label, while still
            // propagating cancellation to the owner of this frame loop.
            clock.floatValue = Float.NaN
            throw cancelled
        }
    }
    return clock
}

internal fun workStatusGraphemes(text: String): List<IntRange> {
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    return buildList {
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            add(start until end)
            start = end
            end = iterator.next()
        }
    }
}

private val StatusEntryEasing = CubicBezierEasing(.2f, .65f, .35f, 1f)

@Composable
internal fun WorkStatusText(
    text: String,
    status: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 12.sp,
    fontWeight: FontWeight = FontWeight.Medium,
    fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
) {
    val phase = workStatusPhase(status)
    val active = phase == WorkStatusPhase.ACTIVE
    val ink =
        when (phase) {
            WorkStatusPhase.ACTIVE -> ReadingStyle.ink
            WorkStatusPhase.FAILED -> Color(0xFFB14940)
            else -> WhaleMuted
        }
    val sweep = if (isSystemInDarkTheme()) Color(0xFFB5BBC5) else Color(0xFF9299A4)
    val clock = rememberWorkStatusClock(text to phase, active)
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text,
        modifier.drawWithCache {
            val result = layout
            val visibleEnd =
                if (result == null || result.lineCount == 0) 0
                else result.getLineEnd(0, visibleEnd = true)
            val graphemes = workStatusGraphemes(text.take(visibleEnd))
            val boxes =
                if (result == null) emptyList()
                else
                    graphemes.map { range ->
                        var box = result.getBoundingBox(range.first)
                        range.drop(1).forEach { offset ->
                            val next = result.getBoundingBox(offset)
                            box =
                                Rect(
                                    minOf(box.left, next.left),
                                    minOf(box.top, next.top),
                                    maxOf(box.right, next.right),
                                    maxOf(box.bottom, next.bottom),
                                )
                        }
                        box
                    }
            // Cache glyph edges in visual order (including RTL); only colors change per frame.
            // A single shader draw preserves shaping and avoids one text draw per character.
            val edges =
                boxes
                    .flatMapIndexed { index, box ->
                        if (box.right <= 0f || box.left >= size.width) emptyList()
                        else
                            listOf(
                                (box.left / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f) to index,
                                (box.right / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f) to
                                    index,
                            )
                    }
                    .sortedBy { it.first }
            val step = minOf(.052f, 1f / (graphemes.size - 1).coerceAtLeast(1))
            val entryEnd = (.36f + step * (graphemes.size - 1).coerceAtLeast(0)) * WORK_STATUS_PACE
            onDrawWithContent {
                val seconds = clock.value
                if (!active || !seconds.isFinite() || result == null) drawContent()
                else if (seconds < entryEnd) {
                    val colors =
                        Array(boxes.size) { index ->
                            val fraction =
                                StatusEntryEasing.transform(
                                    ((seconds / WORK_STATUS_PACE - index * step) / .36f).coerceIn(
                                        0f,
                                        1f,
                                    ),
                                )
                            val alpha =
                                when {
                                    fraction < .38f -> fraction / .38f * .48f
                                    fraction < .72f -> .48f + (fraction - .38f) / .34f * .38f
                                    else -> .86f + (fraction - .72f) / .28f * .14f
                                }
                            lerp(sweep, ink, ((fraction - .38f) / .34f).coerceIn(0f, 1f))
                                .copy(alpha = alpha)
                        }
                    if (edges.size >= 2) {
                        val stops =
                            Array(edges.size) { i -> edges[i].first to colors[edges[i].second] }
                        drawText(
                            result,
                            brush =
                                Brush.linearGradient(
                                    *stops,
                                    start = Offset.Zero,
                                    end = Offset(size.width.coerceAtLeast(1f), 0f),
                                ),
                        )
                    } else drawContent()
                } else {
                    drawContent()
                    val travel = ((seconds - entryEnd) / (2.1f * WORK_STATUS_PACE)) % 1f
                    val width = size.width.coerceAtLeast(1f) * 2.2f
                    val center = -width / 2f + travel * (size.width + width)
                    val brush =
                        Brush.linearGradient(
                            0f to sweep.copy(alpha = 0f),
                            .3f to sweep.copy(alpha = .08f),
                            .5f to sweep,
                            .7f to sweep.copy(alpha = .08f),
                            1f to sweep.copy(alpha = 0f),
                            start = Offset(center - width / 2, 0f),
                            end = Offset(center + width / 2, 0f),
                        )
                    drawText(result, brush = brush)
                }
            }
        },
        color = ink,
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it },
    )
}
