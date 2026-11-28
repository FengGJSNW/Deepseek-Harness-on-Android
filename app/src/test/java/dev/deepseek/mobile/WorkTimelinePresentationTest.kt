package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkTimelinePresentationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun completingTaskCollapsesWorkAndDisclosureNotifiesScrollOwnerBeforeChangingHeight() {
        var completed by mutableStateOf(false)
        var readingActions = 0
        val entries =
            listOf(
                ChatEntry("reasoning", "first thought"),
                ChatEntry("tool", """{"name":"workspace_read","status":"done"}"""),
                ChatEntry("assistant", "interim message"),
                ChatEntry("reasoning", "second thought"),
                ChatEntry("tool", """{"name":"memory_write","status":"done"}"""),
                ChatEntry("assistant", "final report"),
            )
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAmbientMotionAllowed provides false,
                    LocalConversationReadingAction provides { readingActions++ },
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        AgentTimeline(
                            entries,
                            showHeader = false,
                            completed = completed,
                            startedAt = 1000,
                            finishedAt = 121000,
                        )
                    }
                }
            }
        }
        ui.onAllNodesWithTag("agent-activity-summary").assertCountEquals(2)
        ui.onNodeWithText("interim message").assertExists()
        ui.runOnIdle { completed = true }
        ui.onNodeWithText("用时 2分钟").assertExists()
        ui.onNodeWithText("interim message").assertDoesNotExist()
        ui.onNodeWithText("final report").assertExists()
        ui.onNodeWithTag("work-details-toggle").performClick()
        ui.onNodeWithText("interim message").assertExists()
        ui.onAllNodesWithTag("agent-activity-summary").assertCountEquals(2)
        ui.runOnIdle { assertEquals(1, readingActions) }
        ui.onNodeWithTag("work-details-toggle").performClick()
        ui.onNodeWithText("interim message").assertDoesNotExist()
        ui.runOnIdle { assertEquals(2, readingActions) }
    }

    @Test
    fun thinkingFrameZeroHasVisibleDotsAndNoCrossingLinkTracks() {
        val nodes = WorkStatusArtwork.motion(WorkStatusKind.THINK).nodes
        assertFalse(nodes.any { it.track.startsWith("think-link") })
        assertEquals(3, nodes.count { it.track.startsWith("thought-dot") })
        nodes
            .filter { it.track.startsWith("thought-dot") }
            .forEach {
                assertTrue(WorkStatusTracks.values.getValue(it.track).alpha!!.at(0f) > 0f)
            }
    }
}
