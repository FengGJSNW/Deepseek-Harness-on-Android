package dev.deepseek.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

internal fun nextApiSpeed(current: ApiSpeed, supported: List<ApiSpeed>): ApiSpeed {
    val available = ApiSpeed.entries.filter { it == ApiSpeed.STANDARD || it in supported }
    return available[(available.indexOf(current).coerceAtLeast(0) + 1) % available.size]
}

internal fun apiSpeedMultiplier(speed: ApiSpeed): Float =
    when (speed) {
        ApiSpeed.STANDARD -> 1f
        ApiSpeed.FAST -> 1.5f
        ApiSpeed.ULTRAFAST -> 6f
    }

internal fun apiSpeedHint(speed: ApiSpeed): String =
    when (speed) {
        ApiSpeed.STANDARD -> "Standard · 1×"
        ApiSpeed.FAST -> "Fast · 1.5×"
        ApiSpeed.ULTRAFAST -> "Ultra Fast · 6×"
    }

@Composable
internal fun ModelSpeedButton(
    speed: ApiSpeed,
    supported: List<ApiSpeed>,
    accent: Color,
    tracking: PressMenuTracking?,
    enabled: Boolean = true,
    cycle: () -> ApiSpeed,
) {
    var hint by remember { mutableStateOf<ApiSpeed?>(null) }
    var request by remember { mutableIntStateOf(0) }
    val opacity = remember { Animatable(0f) }
    val active = LocalAmbientMotionAllowed.current
    val motion = active && android.animation.ValueAnimator.areAnimatorsEnabled()
    val activate = {
        if (enabled) {
            hint = cycle()
            request++
        }
    }
    LaunchedEffect(request, active) {
        if (!active) {
            hint = null
            return@LaunchedEffect
        }
        if (request == 0 || hint == null) return@LaunchedEffect
        opacity.animateTo(1f, tween(if (motion) 90 else 0))
        delay(1300)
        opacity.animateTo(0f, tween(if (motion) 120 else 0))
        hint = null
    }
    Box {
        DshaIconButton(
            label = "切换模型速度",
            onClick = activate,
            enabled = enabled,
            size = 44.dp,
            modifier =
                Modifier.menuPickTarget(
                        tracking.takeIf { enabled },
                        remember { Any() },
                        onPick = activate,
                    )
                    .semantics { stateDescription = apiSpeedHint(speed) }
                    .testTag("model-speed"),
        ) {
            ModelSpeedGlyph(speed, if (speed == ApiSpeed.STANDARD) WhaleMuted else accent)
        }
        hint?.let { value ->
            ModelSpeedHint(value, supported.size > 1, opacity::value)
        }
    }
}

/** SVG-equivalent vector: outline, filled, then a rear-left outline plus a front-right fill. */
internal const val ModelSpeedBoltPath =
    "M9.1 1.15 2.5 8.05c-.56.59-.14 1.56.67 1.56h3.42L5.8 14.2c-.13.75.79 1.2 1.3.64l6.4-7c.54-.59.12-1.54-.68-1.54H9.5l.9-4.57c.15-.75-.77-1.19-1.3-.58Z"

@Composable
internal fun ModelSpeedGlyph(
    speed: ApiSpeed,
    color: Color,
    modifier: Modifier = Modifier.size(23.dp),
) {
    val bolt = remember { PathParser().parsePathString(ModelSpeedBoltPath).toPath() }
    Canvas(modifier) {
        val unit = minOf(size.width, size.height) / 16f
        scale(unit, unit, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            if (speed == ApiSpeed.ULTRAFAST) {
                translate(-1f, -2f / 3f) {
                    drawPath(
                        bolt,
                        color.copy(alpha = .75f),
                        style = Stroke(1f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
                translate(1f, 2f / 3f) { drawPath(bolt, color) }
            } else if (speed == ApiSpeed.FAST) drawPath(bolt, color)
            else
                drawPath(
                    bolt,
                    color,
                    style = Stroke(1.1f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
        }
    }
}

internal class ModelSpeedHintPosition(private val margin: Int, private val gap: Int) :
    PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x =
            if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left
            else anchorBounds.right - popupContentSize.width
        val above = anchorBounds.top - gap - popupContentSize.height
        val y = if (above >= margin) above else anchorBounds.bottom + gap
        return IntOffset(
            x.coerceIn(
                margin,
                (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin),
            ),
            y.coerceIn(
                margin,
                (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin),
            ),
        )
    }
}

@Composable
private fun ModelSpeedHint(speed: ApiSpeed, canAccelerate: Boolean, opacity: () -> Float) {
    val density = LocalDensity.current
    val position =
        remember(density) {
            with(density) { ModelSpeedHintPosition(8.dp.roundToPx(), 16.dp.roundToPx()) }
        }
    val windows = LocalGlassWindows.current
    val source = windows.firstOrNull() ?: LocalGlassBackdrop.current
    val overlays = (windows.drop(1) + LocalGlassBackdropOverlays.current).distinct()
    Popup(
        popupPositionProvider = position,
        properties =
            PopupProperties(
                focusable = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
            ),
    ) {
        // Sample the windows below this popup, never the hint's own glass render node.
        CompositionLocalProvider(
            LocalGlassBackdrop provides source,
            LocalGlassBackdropOverlays provides overlays,
            LocalHideGlassPane provides false,
            LocalGlassPress provides null,
        ) {
            GlassCard(
                Modifier.padding(3.dp)
                    .graphicsLayer { alpha = opacity() }
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("model-speed-hint"),
            ) {
                Column(Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                    Text(apiSpeedHint(speed), style = PrismTypography.callout)
                    if (!canAccelerate)
                        Text("当前模型仅支持标准速度", style = PrismTypography.caption, color = WhaleMuted)
                }
            }
        }
    }
}
