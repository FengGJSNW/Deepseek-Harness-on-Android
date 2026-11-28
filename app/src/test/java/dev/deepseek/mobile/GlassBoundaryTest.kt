package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderNode
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassBoundaryTest {
    @Test
    fun opticalPassesKeepOverscanTransparentWithoutAnExternalClip() {
        for (density in listOf(1f, 2f, 3.75f)) {
            for ((w, h, radius) in
                listOf(Triple(44, 44, 22), Triple(180, 44, 22), Triple(180, 80, 24))) {
                for (blur in listOf(0f, 5f)) {
                    val continuous = h == 80
                    val gutter = 24 * density
                    val width = ceil((w + 48) * density).toInt()
                    val height = ceil((h + 48) * density).toInt()
                    val lens = GlassLens()
                    lens.resize(
                        w * density,
                        h * density,
                        radius * density,
                        density = density,
                        gutter = gutter,
                        blur = blur,
                        continuous = continuous,
                    )
                    val node = RenderNode("unclipped-glass-boundary")
                    node.setPosition(0, 0, width, height)
                    node.setRenderEffect(lens.androidEffect)
                    val canvas = node.beginRecording(width, height)
                    canvas.drawColor(Color.WHITE)
                    val ink = Paint().apply { color = Color.rgb(20, 40, 160) }
                    for (x in 0 until width step 8) {
                        canvas.drawRect(x.toFloat(), 0f, x + 4f, height.toFloat(), ink)
                    }
                    node.endRecording()
                    val output = renderHardware(node, width, height)
                    val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        val shape: Shape =
                            if (continuous) ContinuousShape(radius.dp)
                            else RoundedCornerShape(radius.dp)
                        val outline =
                            shape.createOutline(
                                Size(w * density, h * density),
                                LayoutDirection.Ltr,
                                Density(density),
                            )
                        CanvasDrawScope().draw(
                            Density(density),
                            LayoutDirection.Ltr,
                            Canvas(mask.asImageBitmap()),
                            Size(width.toFloat(), height.toFloat()),
                        ) {
                            translate(gutter, gutter) {
                                drawOutline(outline, androidx.compose.ui.graphics.Color.White)
                            }
                        }
                        // Ignore only the one physical pixel of contour antialiasing.
                        var transparentSamples = 0
                        var opaqueSamples = 0
                        for (y in 1 until height - 1) for (x in 1 until width - 1) {
                            var minimum = 255
                            var maximum = 0
                            for (dy in -1..1) for (dx in -1..1) {
                                val alpha = Color.alpha(mask.getPixel(x + dx, y + dy))
                                minimum = minOf(minimum, alpha)
                                maximum = maxOf(maximum, alpha)
                            }
                            val actual = Color.alpha(output.getPixel(x, y))
                            if (maximum == 0) {
                                assertEquals(
                                    "overscan leaked at $x,$y / $w,$h / $density / $blur",
                                    0,
                                    actual,
                                )
                                transparentSamples++
                            } else if (minimum == 255) {
                                assertEquals(
                                    "interior was cut at $x,$y / $w,$h / $density / $blur",
                                    255,
                                    actual,
                                )
                                opaqueSamples++
                            }
                        }
                        assertTrue(transparentSamples > 100)
                        assertTrue(opaqueSamples > 100)
                    } finally {
                        output.recycle()
                        mask.recycle()
                    }
                }
            }
        }
    }
}
