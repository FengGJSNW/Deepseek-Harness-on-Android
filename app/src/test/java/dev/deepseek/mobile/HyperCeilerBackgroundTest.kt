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
class HyperCeilerBackgroundTest {
    private fun clock(dark: Boolean = false) =
        HyperCeilerClock(
            HyperCeilerPalette()
                .getData(
                    HyperCeilerPalette.DeviceType.PHONE,
                    if (dark) HyperCeilerPalette.ThemeMode.DARK
                    else HyperCeilerPalette.ThemeMode.LIGHT,
                ),
        )

    @Test
    fun paletteChangesOnUpstreamHalfPeriodAndClockReversesWithoutReset() {
        val clock = clock()
        val initial = clock.colors.clone()
        repeat(120) { clock.advance(1f / 60f) }
        assertEquals(0, clock.cycle)
        repeat(120) { clock.advance(1f / 60f) }
        assertTrue(clock.cycle > 0)
        assertTrue(initial.indices.any { kotlin.math.abs(initial[it] - clock.colors[it]) > .05f })
        repeat(7200) { clock.advance(1f / 60f) }
        assertEquals(-1f, clock.direction, 0f)
        val time = clock.animationTime
        clock.advance(.1f)
        assertTrue(clock.animationTime < time)
    }

    @Test
    fun headerIsTransparentAtRestAndBecomesOpaqueAsContentMovesUnderIt() {
        assertEquals(0f, settingsHeaderOpacity(0f, 64f), 0f)
        assertEquals(.5f, settingsHeaderOpacity(32f, 64f), 0f)
        assertEquals(1f, settingsHeaderOpacity(1000f, 64f), 0f)
        assertEquals(0f, settingsHeaderOpacity(-30f, 64f), 0f)
    }

    @Test
    fun originalShaderRendersMovingColorAtTopAndFadesOutWithScroll() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (dark in listOf(false, true)) {
            val renderer = HyperCeilerRenderer(context)
            val clock = clock(dark)
            fun render(scroll: Float): Bitmap {
                renderer.update(360f, 800f, 344f, scroll, clock)
                val node = RenderNode("hyperceiler")
                node.setPosition(0, 0, 360, 800)
                node.setRenderEffect(RenderEffect.createShaderEffect(renderer.shader))
                node.beginRecording(360, 800).drawColor(Color.TRANSPARENT)
                node.endRecording()
                return renderHardware(node, 360, 800)
            }
            val first = render(0f)
            repeat(240) { clock.advance(1f / 60f) }
            val next = render(0f)
            val scrolled = render(600f)
            saveGlassFrame(first, "090-hyperceiler-start-$dark")
            saveGlassFrame(next, "090-hyperceiler-4s-$dark")
            saveGlassFrame(scrolled, "090-hyperceiler-scrolled-$dark")
            assertTrue(Color.alpha(first.getPixel(180, 60)) > 50)
            assertTrue(Color.alpha(first.getPixel(180, 760)) < 8)
            assertTrue(Color.alpha(scrolled.getPixel(180, 60)) < 8)
            var changed = 0
            for (x in 10..350 step 10) for (y in 10..300 step 10) if (
                first.getPixel(x, y) != next.getPixel(x, y)
            )
                changed++
            assertTrue("upstream motion must be visible after 4 seconds", changed > 600)
            first.recycle()
            next.recycle()
            scrolled.recycle()
        }
    }
}
