package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.launch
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
class WhaleSupportLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun predictionOnlySupportsTheWhaleAboveItsOwnWidthAndDoesNotRaiseTheFloor() {
        val visible = mutableStateOf(false)
        val left = mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    ConversationLayout(
                        modifier = Modifier.fillMaxSize(),
                        companionInset = ShelfClearance,
                        composer = {
                            Column(Modifier.padding(top = ShelfClearance)) {
                                val platform = LocalWhalePredictionStep.current
                                if (visible.value) {
                                    DisposableEffect(platform) {
                                        onDispose { platform?.value = Rect.Zero }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                                        horizontalArrangement =
                                            if (left.value) Arrangement.Start else Arrangement.End,
                                    ) {
                                        Box(
                                            Modifier.size(96.dp, 36.dp)
                                                .testTag("support-pill")
                                                .onGloballyPositioned {
                                                    platform?.value =
                                                        Rect(it.positionInRoot(), it.size.toSize())
                                                },
                                        )
                                    }
                                }
                                ComposerFrame { Box(Modifier.fillMaxWidth().height(100.dp)) }
                            }
                        },
                        companion = { WhaleDock(allowBubble = false, wanderEnabled = false) },
                        header = {},
                        content = {},
                    )
                }
            }
        }
        fun bottom() = ui.onNodeWithTag("pet-body").fetchSemanticsNode().boundsInRoot.bottom
        fun floor() = ui.onNodeWithTag("chat-island").fetchSemanticsNode().boundsInRoot.top
        val initial = floor()
        val lip = with(ui.density) { UiTuning.PetLipOverlap.toPx() }
        assertEquals(initial + lip, bottom(), 1f)
        ui.runOnIdle { visible.value = true }
        ui.waitForIdle()
        assertEquals(initial, floor(), 1f)
        assertEquals(
            ui.onNodeWithTag("support-pill").fetchSemanticsNode().boundsInRoot.top + lip,
            bottom(),
            1f,
        )
        ui.runOnIdle { left.value = true }
        ui.waitForIdle()
        assertEquals("Leaving the pill must reach the input edge", initial + lip, bottom(), 1f)
        ui.runOnIdle { left.value = false }
        ui.waitForIdle()
        assertTrue(bottom() < initial)
        ui.runOnIdle { visible.value = false }
        ui.waitForIdle()
        assertEquals("Removing the pill must restore the same floor", initial + lip, bottom(), 1f)
    }

    @Test
    fun cancellingADragStillLandsWithoutMovingItsHorizontalPosition() =
        kotlinx.coroutines.runBlocking {
            val frames = BroadcastFrameClock()
            val motion = WhaleMotion()
            motion.startDrag(48f)
            motion.dragX = -120f
            val falling =
                launch(frames, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    motion.releaseDrag(returnHome = false)
                }
            kotlinx.coroutines.yield()
            frames.sendFrame(0)
            kotlinx.coroutines.yield()
            frames.sendFrame(2_000_000_000L)
            kotlinx.coroutines.yield()
            falling.join()
            assertEquals(-120f, motion.shownX, 0f)
            assertEquals(0f, motion.shownY, .01f)
            assertFalse(motion.dragging)
        }

    @Test
    fun liftingFromAPillRetainsTheVisibleFootHeight() {
        val motion = WhaleMotion()
        motion.startDrag(48f)
        assertEquals(-48f, motion.shownY, 0f)
        assertTrue(motion.dragging)
    }
}
