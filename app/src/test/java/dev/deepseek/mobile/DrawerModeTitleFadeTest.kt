package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawerModeTitleFadeTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun titlesNeverOverlapEvenWhenTheProgressReverses() {
        val forward = (0..1000).map { it / 1000f }
        val progress = forward + forward.reversed() + listOf(.3f, .7f, .48f, .51f)
        for (fraction in progress) {
            val work = modeTitleAlpha(true, fraction)
            val chat = modeTitleAlpha(false, fraction)
            assertTrue(work in 0f..1f && chat in 0f..1f)
            assertTrue("No shared visible frame at $fraction", work == 0f || chat == 0f)
        }
        assertEquals(1f, modeTitleAlpha(true, 0f), 0f)
        assertEquals(1f, modeTitleAlpha(false, 1f), 0f)
        assertEquals(0f, modeTitleAlpha(true, .5f), 0f)
        assertEquals(0f, modeTitleAlpha(false, .5f), 0f)
        assertTrue(modeTitleAlpha(true, .25f) > 0f && modeTitleAlpha(true, .25f) < 1f)
        assertTrue(modeTitleAlpha(false, .75f) > 0f && modeTitleAlpha(false, .75f) < 1f)
    }

    @Test
    fun actualRetainedHeadersFadeTheirGlyphsAndArrowWithoutMovingTheButton() {
        ui.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        val state = AppModeTransition("work").apply { visited.add("chat") }
        ui.setContent {
            MaterialTheme {
                RetainedModeContent(
                    state,
                    Modifier.width(320.dp).height(56.dp).background(Color.White).testTag("headers"),
                ) { mode, _ ->
                    Box(Modifier.fillMaxSize().background(Color.White)) {
                        DrawerSearchHeader(mode == "work", false, {}, onMode = {})
                    }
                }
            }
        }
        fun inkPixels(): Int {
            val bounds = ui.onNodeWithTag("headers").fetchSemanticsNode().boundsInWindow
            return ui.runOnIdle {
                val bitmap =
                    Bitmap.createBitmap(
                        ceil(bounds.width).toInt(),
                        ceil(bounds.height).toInt(),
                        Bitmap.Config.ARGB_8888,
                    )
                try {
                    // Robolectric has no render thread for captureToImage's forced redraw.
                    // Draw the real retained view tree, including its graphics-layer alpha.
                    val canvas = Canvas(bitmap)
                    canvas.translate(-bounds.left, -bounds.top)
                    ui.activity.window.decorView.draw(canvas)
                    var count = 0
                    // Search sits at the far right; include the whole title and chevron.
                    for (x in 0 until 160) for (y in 0 until bitmap.height) {
                        val pixel = bitmap.getPixel(x, y)
                        if (
                            minOf(
                                android.graphics.Color.red(pixel),
                                android.graphics.Color.green(pixel),
                                android.graphics.Color.blue(pixel),
                            ) < 248
                        )
                            count++
                    }
                    count
                } finally {
                    bitmap.recycle()
                }
            }
        }
        assertTrue(inkPixels() > 20)
        val initialBounds = ui.onNodeWithTag("drawer-mode").fetchSemanticsNode().boundsInRoot
        for (fraction in listOf(.25f, .5f, .75f, 1f, .75f, .5f, .25f, 0f)) {
            ui.runOnIdle {
                state.displayed = if (fraction >= .5f) "chat" else "work"
                runBlocking { state.chatFraction.snapTo(fraction) }
            }
            ui.waitForIdle()
            if (fraction == .5f) assertEquals("No old or new glyph at the handoff", 0, inkPixels())
            else assertTrue("Visible title at $fraction", inkPixels() > 0)
            val bounds = ui.onNodeWithTag("drawer-mode").fetchSemanticsNode().boundsInRoot
            assertEquals(initialBounds.left, bounds.left, .5f)
            assertEquals(initialBounds.top, bounds.top, .5f)
            assertEquals(initialBounds.height, bounds.height, .5f)
        }
    }
}
