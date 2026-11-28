package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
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
class WhaleSpeechBubbleTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val message = mutableStateOf(WhaleBubbleMessage(1, AnnotatedString("摸摸收到")))
    private val visible = mutableStateOf(true)
    private val ambient = mutableStateOf(true)
    private var pops = 0
    private var parentClicks = 0

    private fun setup() {
        ui.mainClock.autoAdvance = false
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAmbientMotionAllowed provides ambient.value) {
                    Box(
                        Modifier.size(300.dp).testTag("bubble-parent").clickable { parentClicks++ },
                    ) {
                        WhaleSpeechBubble(
                            message = message.value,
                            visible = visible.value,
                            bubbleOnRight = false,
                            onPop = { revision ->
                                if (revision != message.value.revision) false
                                else {
                                    pops++
                                    message.value = message.value.copy(text = AnnotatedString(""))
                                    true
                                }
                            },
                        )
                    }
                }
            }
        }
        ui.mainClock.advanceTimeBy(500)
    }

    @Test
    fun touchPopsOnceKeepsExitArtworkThenReleasesTheHitTarget() {
        setup()
        ui.onNodeWithTag("pet-bubble").performTouchInput { click() }
        ui.mainClock.advanceTimeBy(48)
        ui.onNodeWithTag("pet-bubble").assertExists()
        ui.onNodeWithText("摸摸收到").assertExists()
        ui.onNodeWithTag("pet-bubble").performTouchInput { click() }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithTag("pet-bubble").assertDoesNotExist()
        assertEquals(1, pops)
        assertEquals(0, parentClicks)
        assertEquals("", message.value.text.text)
    }

    @Test
    fun newReactionDuringBurstSurvivesTheOldCompletion() {
        setup()
        ui.onNodeWithTag("pet-bubble").performClick()
        ui.mainClock.advanceTimeBy(80)
        ui.runOnIdle { message.value = WhaleBubbleMessage(2, AnnotatedString("新的气泡")) }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("新的气泡").assertExists()
        ui.onNodeWithTag("pet-bubble").assertHasClickAction()
        assertEquals(1, pops)
    }

    @Test
    fun hiddenPageDoesNotReplayAnAlreadyPoppedBubble() {
        setup()
        ui.onNodeWithTag("pet-bubble").performClick()
        ui.mainClock.advanceTimeBy(50)
        ui.runOnIdle { visible.value = false }
        ui.mainClock.advanceTimeBy(32)
        ui.runOnIdle { visible.value = true }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithTag("pet-bubble").assertDoesNotExist()
    }

    @Test
    fun drawingGutterDoesNotMoveTheBubbleOrExpandItsHitRegion() {
        setup()
        val bubble = ui.onNodeWithTag("pet-bubble").fetchSemanticsNode().boundsInRoot
        val parent = ui.onNodeWithTag("bubble-parent").fetchSemanticsNode().boundsInRoot
        assertEquals(parent.left, bubble.left, .01f)
        assertEquals(parent.top, bubble.top, .01f)
        assertEquals(with(ui.density) { 174.dp.toPx() }, bubble.width, .01f)
        ui.onNodeWithTag("bubble-parent").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(bubble.width + 28.dp.toPx(), 30.dp.toPx()))
        }
        assertEquals(0, pops)
        assertEquals(1, parentClicks)
        ui.onNodeWithTag("pet-bubble").assertExists()
    }

    @Test
    fun disabledMotionStillDismissesViaAccessibilityAction() {
        ambient.value = false
        setup()
        ui.onNodeWithTag("pet-bubble").performClick()
        ui.mainClock.advanceTimeBy(32)
        ui.onNodeWithTag("pet-bubble").assertDoesNotExist()
        assertEquals(1, pops)
    }
}
