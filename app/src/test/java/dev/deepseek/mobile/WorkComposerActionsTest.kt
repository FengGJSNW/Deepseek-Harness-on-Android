package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
class WorkComposerActionsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun stackedActionsRemainClickableAndKeepTheWhaleAboveTheirRealBounds() {
        var showLatest by mutableStateOf(false)
        var prediction by mutableStateOf(false)
        var adopted = 0
        var returned = 0
        lateinit var platforms: State<List<Rect>>
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    ConversationLayout(
                        modifier = Modifier.fillMaxSize(),
                        companionInset = ShelfClearance,
                        composer = {
                            platforms = checkNotNull(LocalWhaleActionSteps.current)
                            Column(Modifier.padding(top = ShelfClearance)) {
                                WorkComposerActions(
                                    predictionAvailable = prediction,
                                    onAdoptPrediction = { adopted++ },
                                    onReturnToLatest = if (showLatest) ({ returned++ }) else null,
                                )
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
        fun bounds(tag: String) = ui.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val floor = bounds("chat-island").top
        val lip = with(ui.density) { UiTuning.PetLipOverlap.toPx() }
        ui.runOnIdle { showLatest = true }
        ui.waitForIdle()
        assertEquals(floor, bounds("chat-island").top, 1f)
        assertEquals(bounds("return-to-latest").top + lip, bounds("pet-body").bottom, 1f)
        ui.runOnIdle { prediction = true }
        ui.waitForIdle()
        val short = bounds("adopt-prediction")
        val long = bounds("return-to-latest")
        assertTrue("Shorter text goes above the longer text", short.width < long.width)
        assertTrue("The two buttons must not overlap", short.bottom < long.top)
        assertEquals("Both pills align to the input's trailing edge", short.right, long.right, 1f)
        assertEquals(short.top + lip, bounds("pet-body").bottom, 1f)
        ui.onNodeWithTag("adopt-prediction").performClick()
        ui.onNodeWithTag("return-to-latest").performClick()
        ui.runOnIdle {
            assertEquals(1, adopted)
            assertEquals(1, returned)
            assertEquals(2, platforms.value.size)
            prediction = false
        }
        ui.waitForIdle()
        assertEquals(1, platforms.value.size)
        assertEquals(bounds("return-to-latest").top + lip, bounds("pet-body").bottom, 1f)
        ui.runOnIdle { showLatest = false }
        ui.waitForIdle()
        assertTrue(
            "Removed pills must not leave phantom whale platforms",
            platforms.value.isEmpty(),
        )
        assertEquals(floor + lip, bounds("pet-body").bottom, 1f)
    }

    @Test
    fun aNarrowUpperPillDoesNotCreateAnInvisibleWideLedge() {
        val surfaces = listOf(Rect(220f, 100f, 300f, 136f), Rect(80f, 142f, 300f, 178f))
        assertEquals(55f, whaleActionSupportRise(surfaces, 200f, 100f, 60f, 3f), .01f)
        assertEquals(97f, whaleActionSupportRise(surfaces, 200f, 190f, 60f, 3f), .01f)
        assertEquals(0f, whaleActionSupportRise(surfaces, 200f, 0f, 60f, 3f), .01f)
        assertEquals(0f, whaleActionSupportRise(emptyList(), 200f, 200f, 60f, 3f), .01f)
    }
}
