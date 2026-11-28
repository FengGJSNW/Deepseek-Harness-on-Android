/* Adapted from HyperCeiler, commit 79ddb292acc29007705d0e08bb047443c49ca66f.
 * Copyright HyperCeiler contributors. SPDX-License-Identifier: AGPL-3.0-only
 * See assets/licenses/HyperCeiler-AGPL-3.0.txt and docs/LIQUID-GLASS-090.md.
 */
package dev.deepseek.mobile

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun FluidSettingsBackground(
    modifier: Modifier = Modifier,
    effectHeight: Dp = 360.dp,
    scroll: () -> Int = { 0 },
) {
    val dark = settingsPageColor.luminance() < .5f
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val data =
        remember(dark, tablet) {
            HyperCeilerPalette()
                .getData(
                    if (tablet) HyperCeilerPalette.DeviceType.TABLET
                    else HyperCeilerPalette.DeviceType.PHONE,
                    if (dark) HyperCeilerPalette.ThemeMode.DARK
                    else HyperCeilerPalette.ThemeMode.LIGHT,
                )
        }
    val clock = remember(data) { HyperCeilerClock(data) }
    val frame = remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    val areaPx = with(LocalDensity.current) { effectHeight.toPx() }
    val visible by remember(scroll, areaPx) { derivedStateOf { scroll() < areaPx * 2f } }
    val animate = LocalAmbientMotionAllowed.current
    LaunchedEffect(clock, owner, visible, animate) {
        if (!visible || !animate) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (ValueAnimator.areAnimatorsEnabled()) {
                var last = withInfiniteAnimationFrameNanos { it }
                while (true) withInfiniteAnimationFrameNanos { now ->
                    clock.advance(((now - last) * 1e-9).toFloat().coerceAtMost(.05f))
                    last = now
                    frame.intValue++
                }
            }
        }
    }
    val context = LocalContext.current
    val renderer = remember {
        if (Build.VERSION.SDK_INT >= 33) runCatching { HyperCeilerRenderer(context) }.getOrNull()
        else null
    }
    Canvas(modifier) {
        frame.intValue
        val area = effectHeight.toPx()
        val moved = scroll().toFloat().coerceAtLeast(0f)
        if (moved >= area * 2f) return@Canvas
        if (
            renderer != null &&
                Build.VERSION.SDK_INT >= 33 &&
                drawContext.canvas.nativeCanvas.isHardwareAccelerated
        ) {
            renderer.update(size.width, size.height, area, moved, clock)
            drawRect(renderer.brush)
        } else {
            // API 29–32 retains the original palettes, timing, point movement and scroll.
            for (i in 0..3) {
                val p = i * 3
                val c = i * 4
                val x =
                    data.uPoints[p] +
                        sin(clock.animationTime + data.uPoints[p + 1]) * data.uPointOffset
                val y = data.uPoints[p + 1] + cos(clock.animationTime + x) * data.uPointOffset
                val color =
                    Color(
                        clock.colors[c],
                        clock.colors[c + 1],
                        clock.colors[c + 2],
                        clock.colors[c + 3],
                    )
                drawRect(
                    Brush.radialGradient(
                        listOf(color, Color.Transparent),
                        Offset(size.width * x, area * (1f - y) - moved),
                        area,
                    ),
                )
            }
        }
    }
}
