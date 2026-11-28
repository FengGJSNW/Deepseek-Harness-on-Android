package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.graphics.*
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassMaterialTest {
    private val tint = androidx.compose.ui.graphics.Color(0x8AFDFDFD)

    @Test
    fun gaussianModeDoesNotInheritLiquidClarityOrRefractionParameters() {
        for (clarity in listOf(0f, .5f, 1f, Float.NaN)) assertEquals(
            GlassMaterial(tint, 12f),
            glassMaterial(false, clarity, 12f, tint, GlassFinish.Menu),
        )
        assertEquals(0f, glassMaterial(false, 1f, -1f, tint, GlassFinish.Menu).blur, 0f)
    }

    @Test
    fun clarityControlsVeilAndScatteringWithoutBecomingAnOpaqueCard() {
        val samples = (0..20).map { glassMaterial(true, it / 20f, 24f, tint, GlassFinish.Regular) }
        samples.zipWithNext().forEach { (low, high) ->
            assertTrue(low.blur > high.blur)
            assertTrue(low.tint.alpha > high.tint.alpha)
        }
        assertTrue(samples.first().tint.alpha < .7f)
        assertTrue(samples.last().tint.alpha > 0f)
        assertEquals(
            glassMaterial(true, .45f, 0f, tint, GlassFinish.Regular),
            glassMaterial(true, Float.NaN, 24f, tint, GlassFinish.Regular),
        )
    }

    @Test
    fun photographRemainsVisibleAcrossClarityRange() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val photo = BitmapFactory.decodeResource(ctx.resources, R.drawable.glass_preview_rainbow)
        try {
            for (clarity in listOf(1f, .5f, 0f)) {
                val image =
                    renderGlass(
                        photo,
                        clarity,
                        720,
                        360,
                        listOf(RectF(120f, 24f, 184f, 88f), RectF(200f, 24f, 694f, 88f)),
                    )
                saveGlassFrame(image, "090-liquid-photo-${(clarity*100).toInt()}")
                val center = image.getPixel(365, 56)
                assertTrue(
                    "low clarity must still transmit background color",
                    minOf(Color.red(center), Color.green(center), Color.blue(center)) < 235,
                )
                image.recycle()
            }
        } finally {
            photo.recycle()
        }
    }

    @Test
    fun suppliedColorBarsRemainVisibleThroughPillAndCircularButtonEdges() {
        val reference =
            javaClass.getResourceAsStream("/glass-reference-bars.jpg")!!.use {
                BitmapFactory.decodeStream(it)
            }
        try {
            for (clarity in listOf(1f, 0f)) {
                val image =
                    renderGlass(
                        reference,
                        clarity,
                        390,
                        630,
                        listOf(RectF(38f, 150f, 352f, 214f), RectF(128f, 365f, 230f, 467f)),
                    )
                saveGlassFrame(image, "090-liquid-reference-${(clarity*100).toInt()}")
                val red = image.getPixel(125, 180)
                val blue = image.getPixel(245, 180)
                assertTrue(
                    "red stripe must not turn opaque white",
                    Color.red(red) > Color.blue(red) + 15,
                )
                assertTrue(
                    "blue stripe must not turn opaque white",
                    Color.blue(blue) > Color.red(blue) + 15,
                )
                image.recycle()
            }
        } finally {
            reference.recycle()
        }
    }

    private fun renderGlass(
        photo: Bitmap,
        clarity: Float,
        width: Int,
        height: Int,
        controls: List<RectF>,
    ): Bitmap {
        val material = glassMaterial(true, clarity, 16f, tint, GlassFinish.Regular)
        val scene = RenderNode("glass-material-preview")
        scene.setPosition(0, 0, width, height)
        val canvas = scene.beginRecording(width, height)
        val photoBounds = Rect(0, 0, width, height)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(photo, null, photoBounds, paint)
        for (rect in controls) {
            val corner = rect.height() / 2
            val gutter = kotlin.math.ceil(maxOf(20f, material.blur * 3 + 2)).toInt()
            val paneWidth = rect.width().toInt() + 2 * gutter
            val paneHeight = rect.height().toInt() + 2 * gutter
            val lens = GlassLens()
            lens.resize(
                rect.width(),
                rect.height(),
                corner,
                gutter = gutter.toFloat(),
                tint = material.tint,
                blur = material.blur,
            )
            val pane = RenderNode("glass")
            pane.setPosition(0, 0, paneWidth, paneHeight)
            pane.setRenderEffect(lens.androidEffect)
            val inner = pane.beginRecording(paneWidth, paneHeight)
            inner.translate(gutter - rect.left, gutter - rect.top)
            inner.drawBitmap(photo, null, photoBounds, paint)
            pane.endRecording()
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(rect, corner, corner, Path.Direction.CW) })
            canvas.translate(rect.left - gutter, rect.top - gutter)
            canvas.drawRenderNode(pane)
            canvas.restore()
        }
        scene.endRecording()
        return renderHardware(scene, width, height)
    }
}
