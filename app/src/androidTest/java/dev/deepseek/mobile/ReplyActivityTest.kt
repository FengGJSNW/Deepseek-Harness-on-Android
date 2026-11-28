package dev.deepseek.mobile

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReplyActivityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun render(content: @Composable () -> Unit) {
        ui.waitUntil(30000) { AssistantState.ready && DshaFonts.ready }
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme {
                    FontEnvironment {
                        Column(
                            Modifier.fillMaxSize()
                                .background(Color.White)
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                        ) {
                            content()
                        }
                    }
                }
            }
        }
    }

    private fun Color.near(other: Color) =
        abs(red - other.red) < .015f &&
            abs(green - other.green) < .015f &&
            abs(blue - other.blue) < .015f

    @Test
    fun assistantMarkdownKeepsTheLeftEdgeAtBothEnds() {
        render {
            ChatMessage(ChatEntry("assistant", "> 顶部引用\n\n回复正文保持完整。\n\n> 底部引用"), showHeader = false)
        }
        val pixels = ui.onNodeWithTag("markdown-message").captureToImage().toPixelMap()
        val x = with(ui.density) { 5.dp.roundToPx() }
        val inset = with(ui.density) { 1.dp.roundToPx() }
        TestSnapshots.capture(ui, "v0812-reply-corners")
        assertTrue(
            "The first quote rule reaches the top left",
            pixels[x, inset].near(ReadingStyle.line),
        )
        assertTrue(
            "The last quote rule reaches the bottom left",
            pixels[x, pixels.height - inset - 1].near(ReadingStyle.line),
        )
    }

    @Test
    fun oneThinkingEntryAndOneExecutionSummarySurviveInterleavedChunks() {
        val complete = mutableStateOf(false)
        val entries =
            listOf(
                ChatEntry("reasoning", "我先检查项目结构。"),
                ChatEntry("tool", """{"name":"workspace_list","status":"done"}"""),
                ChatEntry("assistant", "已找到文件。"),
                ChatEntry(
                    "tool",
                    """{"name":"workspace_read","status":"failed","result":"无法读取"}""",
                ),
                ChatEntry("stream_reasoning", "文件已读取，可以整理结果。"),
                ChatEntry("assistant", "最终回复正文。"),
            )
        render { AgentTimeline(entries, showHeader = false, completed = complete.value) }
        ui.onAllNodesWithTag("thinking-toggle").assertCountEquals(1)
        ui.onAllNodesWithTag("tool-group-toggle").assertCountEquals(1)
        ui.onNodeWithTag("work-details-card").assertDoesNotExist()
        val summary = ui.onNodeWithTag("agent-activity-summary").fetchSemanticsNode().boundsInRoot
        assertTrue(summary.height <= with(ui.density) { 80.dp.toPx() })
        ui.onNodeWithText("已找到文件。").assertIsDisplayed()
        ui.onNodeWithText("最终回复正文。").assertIsDisplayed()
        TestSnapshots.capture(ui, "0901-activity-collapsed")
        ui.onNodeWithTag("thinking-toggle").performClick()
        ui.onNodeWithText("我先检查项目结构。\n\n文件已读取，可以整理结果。").assertIsDisplayed()
        ui.onNodeWithTag("tool-group-toggle").performClick()
        ui.onNodeWithTag("tool-row-1").assertIsDisplayed().performClick()
        ui.onNodeWithText("无法读取").assertIsDisplayed()
        TestSnapshots.capture(ui, "0901-activity-expanded")
        ui.runOnUiThread { complete.value = true }
        ui.onAllNodesWithTag("thinking-toggle").assertCountEquals(1)
        ui.onAllNodesWithTag("tool-group-toggle").assertCountEquals(1)
        ui.onNodeWithText("已思考").assertExists()
    }

    @Test
    fun aModelWithoutReasoningHasNoInventedThinkingRow() {
        render {
            AgentTimeline(
                listOf(
                    ChatEntry("tool", """{"name":"workspace_list","status":"done"}"""),
                    ChatEntry("assistant", "完成。"),
                ),
                completed = true,
            )
        }
        ui.onNodeWithTag("thinking-toggle").assertDoesNotExist()
        ui.onNodeWithTag("tool-group-toggle").assertIsDisplayed()
        ui.onNodeWithText("完成。").assertIsDisplayed()
    }
}
