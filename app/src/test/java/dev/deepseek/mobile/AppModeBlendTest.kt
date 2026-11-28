package dev.deepseek.mobile

import android.app.Application
import android.graphics.RenderNode
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
class AppModeBlendTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun bothDirectionsAndInterruptionsKeepAnOpaqueSceneAndRetainPages() = checkBlend("work")

    @Test fun startingInChatKeepsTheSceneDuringTheFirstWorkVisit() = checkBlend("chat")

    private fun checkBlend(initial: String) {
        val target = mutableStateOf(initial)
        lateinit var state: AppModeTransition
        val creations = mutableMapOf<String, Int>()
        ui.setContent {
            val transition = rememberAppModeTransition(target.value)
            SideEffect { state = transition }
            Box(Modifier.fillMaxSize().background(Color.Green)) {
                RetainedModeContent(transition, Modifier.fillMaxSize()) { mode, _ ->
                    remember {
                        creations[mode] = (creations[mode] ?: 0) + 1
                        Any()
                    }
                    Box(
                        Modifier.fillMaxSize()
                            .background(if (mode == "work") Color.Red else Color.Blue)
                            .testTag("page-$mode"),
                    )
                }
            }
        }
        ui.mainClock.autoAdvance = false
        fun pixel(): Int {
            var pixel = 0
            ui.runOnIdle {
                val view = ui.activity.window.decorView
                val node = RenderNode("mode-blend")
                node.setPosition(0, 0, view.width, view.height)
                view.draw(node.beginRecording(view.width, view.height))
                node.endRecording()
                val image = renderHardware(node, view.width, view.height)
                pixel = image.getPixel(view.width / 2, view.height / 2)
                image.recycle()
            }
            return pixel
        }
        val samples = mutableListOf<Int>()
        for (mode in listOf("chat", "work", "chat", "work")) {
            ui.runOnIdle { Snapshot.withMutableSnapshot { target.value = mode } }
            repeat(8) {
                ui.mainClock.advanceTimeBy(16)
                val color = pixel()
                samples.add(color)
                assertEquals(
                    "No empty green background during $mode",
                    0,
                    android.graphics.Color.green(color),
                )
                assertEquals(255, android.graphics.Color.alpha(color))
                assertEquals(
                    "No black frame or dimming",
                    255f,
                    (android.graphics.Color.red(color) + android.graphics.Color.blue(color))
                        .toFloat(),
                    1f,
                )
            }
        }
        ui.mainClock.advanceTimeBy(400)
        assertEquals(android.graphics.Color.RED, pixel())
        assertEquals(mapOf("work" to 1, "chat" to 1), creations)
        ui.onNodeWithTag("page-work").assertIsDisplayed()
        ui.onNodeWithTag("page-chat").assertDoesNotExist()
        assertTrue(
            "The samples must include blended frames",
            samples.any {
                android.graphics.Color.red(it) > 0 && android.graphics.Color.blue(it) > 0
            },
        )
        ui.runOnIdle { Snapshot.withMutableSnapshot { target.value = "chat" } }
        ui.mainClock.advanceTimeByFrame()
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(400)
        val lastPixel = pixel()
        assertEquals("chat", state.displayed)
        assertEquals(1f, state.chatFraction.value, .001f)
        assertEquals(android.graphics.Color.BLUE, lastPixel)
        ui.onNodeWithTag("page-chat").assertIsDisplayed()
        ui.onNodeWithTag("page-work").assertDoesNotExist()
    }
}
