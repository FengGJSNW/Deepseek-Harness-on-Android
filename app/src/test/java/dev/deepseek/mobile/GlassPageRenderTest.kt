package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderNode
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class GlassPageRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun hardwareFrame(): Bitmap {
        val view = ui.activity.window.decorView
        val node = RenderNode("actual-settings-page")
        node.setPosition(0, 0, view.width, view.height)
        val canvas = node.beginRecording(view.width, view.height)
        assertTrue(canvas.isHardwareAccelerated)
        view.draw(canvas)
        node.endRecording()
        return renderHardware(node, view.width, view.height)
    }

    // A fresh window per sample avoids accepting an empty second readback of Compose's
    // cached view layers in Robolectric. Always validate opacity before saving a frame.
    @Test fun clearLiquidPage() = renderPage(true, 1f, "100")

    @Test fun defaultLiquidPage() = renderPage(true, .45f, "45")

    @Test fun frostedLiquidPage() = renderPage(true, 0f, "0")

    @Test fun gaussianPageAndModeSelection() = renderPage(false, .45f, "gaussian")

    @Test
    fun previewMotionPausesWhenCoveredOrBackgroundedAndResumesItsPhase() {
        val ambient = mutableStateOf(true)
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle
                    get() = registry
            }
        lateinit var movement: State<Float>
        ui.mainClock.autoAdvance = false
        ui.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        ui.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalAmbientMotionAllowed provides ambient.value,
            ) {
                val current = rememberGlassPreviewMovement()
                SideEffect { movement = current }
            }
        }
        ui.mainClock.advanceTimeBy(1600)
        val moving = ui.runOnIdle { movement.value }
        assertTrue("the visible preview must animate", moving > 0f && moving < 1f)

        ui.runOnIdle { ambient.value = false }
        ui.mainClock.advanceTimeByFrame()
        val covered = ui.runOnIdle { movement.value }
        ui.mainClock.advanceTimeBy(4000)
        ui.runOnIdle { assertEquals(covered, movement.value, 0f) }

        ui.runOnIdle { ambient.value = true }
        ui.mainClock.advanceTimeByFrame()
        ui.mainClock.advanceTimeByFrame()
        ui.runOnIdle {
            assertTrue("uncovering must retain the pan phase", movement.value >= covered)
            assertTrue("covered time must not advance the pan", movement.value - covered < .05f)
        }
        ui.mainClock.advanceTimeBy(500)
        ui.runOnIdle { assertTrue(movement.value > covered) }

        ui.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        val backgrounded = ui.runOnIdle { movement.value }
        ui.mainClock.advanceTimeBy(4000)
        ui.runOnIdle { assertEquals(backgrounded, movement.value, 0f) }
        ui.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        ui.mainClock.advanceTimeByFrame()
        ui.mainClock.advanceTimeByFrame()
        ui.runOnIdle {
            assertTrue("resuming must retain the pan phase", movement.value >= backgrounded)
            assertTrue(
                "background time must not advance the pan",
                movement.value - backgrounded < .05f,
            )
        }
        ui.mainClock.advanceTimeBy(500)
        ui.runOnIdle { assertTrue(movement.value > backgrounded) }
        ui.runOnUiThread { owner.registry.currentState = Lifecycle.State.DESTROYED }
        val stopped = ui.runOnIdle { movement.value }
        ui.mainClock.advanceTimeBy(1000)
        ui.runOnIdle { assertEquals(stopped, movement.value, 0f) }
    }

    private fun renderPage(liquid: Boolean, clarity: Float, name: String) {
        val previousLiquid = ExperienceSettings.liquidGlassEnabled
        val previousClarity = ExperienceSettings.glassTransparency
        val previousBlur = ExperienceSettings.gaussianGlassBlur
        try {
            ExperienceSettings.liquidGlassEnabled = liquid
            ExperienceSettings.glassTransparency = clarity
            ExperienceSettings.gaussianGlassBlur = 12f
            ui.setContent {
                MaterialTheme(
                    colorScheme =
                        lightColorScheme(
                            primary = WhaleBlue,
                            onPrimary = androidx.compose.ui.graphics.Color.White,
                            background = androidx.compose.ui.graphics.Color.White,
                            surface = androidx.compose.ui.graphics.Color.White,
                            onSurface = WhaleInk,
                            onSurfaceVariant = WhaleMuted,
                            outline = WhaleLine,
                            secondaryContainer = WhaleTint,
                        ),
                ) {
                    FontEnvironment {
                        SettingsPageLayout("卡片效果", {}) { inset ->
                            Column(
                                Modifier.fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(top = inset)
                                    .padding(horizontal = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                GlassAppearanceSettings()
                            }
                        }
                    }
                }
            }
            ui.waitUntil(20000) { DshaFonts.ready }
            val menu =
                ui.onNodeWithTag("glass-preview-menu")
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
            val search =
                ui.onNodeWithTag("glass-preview-search")
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertEquals(48f, menu.width, 1f)
            assertEquals(menu.width, menu.height, 1f)
            assertEquals(menu.top, search.top, 1f)
            assertTrue(search.left > menu.right)
            val frame = ui.runOnIdle { hardwareFrame() }
            try {
                var opaque = 0
                for (y in 0 until frame.height step 8) for (x in 0 until frame.width step 8) if (
                    Color.alpha(frame.getPixel(x, y)) > 250
                )
                    opaque++
                assertTrue(
                    "a blank readback is not a material preview",
                    opaque > (frame.width / 8) * (frame.height / 8) * .95f,
                )
                val pixel = frame.getPixel((search.right - 45).toInt(), search.center.y.toInt())
                assertTrue(
                    "glass must show the blue band from the actual photo",
                    Color.blue(pixel) > Color.red(pixel) + 12,
                )
                saveGlassFrame(frame, "090-page-hardware-$name")
            } finally {
                frame.recycle()
            }
            if (!liquid) {
                ui.onNodeWithTag("glass-clarity").assertDoesNotExist()
                ui.onNodeWithTag("gaussian-blur").assertIsDisplayed()
                ui.onNodeWithTag("material-liquid").performClick()
                ui.onNodeWithTag("gaussian-blur").assertDoesNotExist()
                ui.onNodeWithTag("glass-clarity").assertIsDisplayed()
                assertEquals(clarity, ExperienceSettings.glassTransparency, 0f)
                assertEquals(12f, ExperienceSettings.gaussianGlassBlur, 0f)
            }
        } finally {
            ui.runOnUiThread {
                ExperienceSettings.liquidGlassEnabled = previousLiquid
                ExperienceSettings.glassTransparency = previousClarity
                ExperienceSettings.gaussianGlassBlur = previousBlur
            }
        }
    }
}
