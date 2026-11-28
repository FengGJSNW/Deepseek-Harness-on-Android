package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ConversationTailFollowTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun readingActionCancelsAlreadyScheduledFollowBeforeNextLayoutFrame() {
        var allowed = true
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        ui.setContent {
            list = rememberLazyListState()
            scope = rememberCoroutineScope()
            LazyColumn(state = list, modifier = Modifier.height(300.dp)) {
                items((0 until 40).toList()) { Box(Modifier.fillMaxWidth().height(60.dp)) }
            }
        }
        ui.mainClock.autoAdvance = false
        ui.runOnIdle {
            scope.launch { list.scrollToConversationEnd { allowed } }
            // A disclosure click happens before the follower's pending layout frame resumes.
            allowed = false
        }
        ui.mainClock.advanceTimeBy(160)
        ui.runOnIdle {
            assertEquals(0, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun followsLongStreamingTailsAndInsetChangesButDoesNotStealManualHistoryPosition() {
        var following by mutableStateOf(true)
        var count by mutableIntStateOf(30)
        var tailHeight by mutableStateOf(900.dp)
        var viewportHeight by mutableStateOf(500.dp)
        var bottomPadding by mutableStateOf(180.dp)
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    list = rememberLazyListState()
                    scope = rememberCoroutineScope()
                    LaunchedEffect(following) { if (following) list.followConversationEnd() }
                    Column {
                        LazyColumn(
                            state = list,
                            modifier =
                                Modifier.fillMaxWidth().height(viewportHeight).testTag("work-list"),
                            contentPadding = PaddingValues(bottom = bottomPadding),
                        ) {
                            items((0 until count).toList(), key = { it }) {
                                Box(Modifier.fillMaxWidth().height(64.dp))
                            }
                            item(key = "tail") {
                                Column(Modifier.fillMaxWidth().height(tailHeight)) {
                                    Spacer(Modifier.weight(1f))
                                    Box(Modifier.fillMaxWidth().height(1.dp).testTag("last-line"))
                                }
                            }
                        }
                        WorkComposerActions(
                            predictionAvailable = false,
                            onAdoptPrediction = {},
                            onReturnToLatest = if (!following) ({ following = true }) else null,
                        )
                    }
                }
            }
        }
        fun assertAtTail() {
            ui.mainClock.advanceTimeBy(160)
            ui.waitForIdle()
            ui.runOnIdle {
                assertFalse("The full final item must be reachable", list.canScrollForward)
            }
            val last =
                ui.onNodeWithTag("last-line").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val viewport = ui.onNodeWithTag("work-list").fetchSemanticsNode().boundsInRoot
            val reserved = with(ui.density) { bottomPadding.toPx() }
            assertTrue(
                "The last line must clear the input and action stack",
                last.bottom <= viewport.bottom - reserved + 1f,
            )
        }
        assertAtTail()
        ui.runOnIdle { tailHeight += 400.dp }
        assertAtTail()
        ui.runOnIdle {
            viewportHeight = 320.dp
            bottomPadding = 220.dp
        }
        assertAtTail()
        ui.runOnIdle { bottomPadding = 380.dp }
        ui.mainClock.advanceTimeBy(160)
        ui.waitForIdle()
        val parked = ui.runOnIdle {
            assertFalse(list.canScrollForward)
            list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }
        ui.mainClock.advanceTimeBy(160)
        ui.runOnIdle {
            assertEquals(
                "Oversized input insets must not make an off-screen tail oscillate",
                parked,
                list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset,
            )
            bottomPadding = 220.dp
        }
        assertAtTail()
        ui.runOnIdle { following = false }
        ui.waitForIdle()
        ui.runOnIdle { scope.launch { list.scrollToItem(4, 17) } }
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(4, list.firstVisibleItemIndex)
            assertEquals(17, list.firstVisibleItemScrollOffset)
            count++
            tailHeight += 400.dp
        }
        ui.mainClock.advanceTimeBy(160)
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(
                "An incoming response must not steal the user's reading position",
                4,
                list.firstVisibleItemIndex,
            )
            assertEquals(17, list.firstVisibleItemScrollOffset)
        }
        ui.onNodeWithTag("return-to-latest").performClick()
        assertAtTail()
        ui.runOnIdle { tailHeight += 300.dp }
        assertAtTail()
    }
}
