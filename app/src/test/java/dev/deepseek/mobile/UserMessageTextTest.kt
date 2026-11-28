package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UserMessageTextTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val longText = (1..30).joinToString("\n") { "第 $it 行：完整正文保留" }

    private fun layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithTag("user-message-text", useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) {
            it(results)
        }
        return results.single()
    }

    @Test
    fun foldThresholdAndLogarithmUseTotalRenderedLines() {
        assertEquals(1, userMessagePreviewLines(0))
        assertEquals(15, userMessagePreviewLines(15))
        assertEquals(12, userMessagePreviewLines(16))
        assertEquals(13, userMessagePreviewLines(30))
        assertEquals(14, userMessagePreviewLines(100))
        assertEquals(16, userMessagePreviewLines(1000))
        assertTrue(userMessagePreviewLines(Int.MAX_VALUE) in 10..40)
    }

    @Test
    fun workBubbleExpandsAndCollapsesWithoutChangingTheMessageOrFont() {
        val entry = ChatEntry("user", longText)
        var expanded = 0
        ui.setContent {
            MaterialTheme {
                Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                    ChatMessage(entry, onUserTextExpand = { expanded++ })
                }
            }
        }
        assertEquals(userMessagePreviewLines(30), layout().lineCount)
        assertTrue(layout().hasVisualOverflow)
        val style = layout().layoutInput.style
        ui.onNodeWithTag("user-message-toggle").performClick()
        assertTrue(layout().lineCount > UserMessageCollapseThreshold)
        assertFalse(layout().hasVisualOverflow)
        assertEquals(style, layout().layoutInput.style)
        ui.onNodeWithText("收起").performScrollTo().performClick()
        assertEquals(userMessagePreviewLines(30), layout().lineCount)
        assertEquals(longText, layout().layoutInput.text.text)
        assertEquals(longText, entry.text)
        assertEquals(1, expanded)
    }

    @Test
    fun exactFifteenLinesDoNotFoldAndWidthOrFontChangesReevaluateOverflow() {
        var width by mutableStateOf(320.dp)
        var scale by mutableFloatStateOf(1f)
        var text by mutableStateOf((1..15).joinToString("\n") { "abcdefghij" })
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(1f, scale),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    Column(Modifier.width(width).verticalScroll(rememberScrollState())) {
                        UserMessageText(text)
                    }
                }
            }
        }
        assertEquals(15, layout().lineCount)
        ui.onNodeWithTag("user-message-toggle").assertDoesNotExist()
        ui.runOnIdle {
            width = 120.dp
            scale = 1.8f
        }
        ui.onNodeWithText("展开全文").assertExists()
        val collapsed = layout().lineCount
        ui.onNodeWithTag("user-message-toggle").performClick()
        assertEquals(userMessagePreviewLines(layout().lineCount), collapsed)
        ui.runOnIdle {
            width = 320.dp
            scale = 1f
        }
        ui.onNodeWithTag("user-message-toggle").assertDoesNotExist()
        ui.runOnIdle { text = "短消息" }
        assertEquals(1, layout().lineCount)
        ui.onNodeWithTag("user-message-toggle").assertDoesNotExist()
    }

    @Test
    fun expansionRestoresButChangedTextStartsCollapsed() {
        val restoration = StateRestorationTester(ui)
        var text by mutableStateOf(longText)
        restoration.setContent {
            MaterialTheme {
                Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                    UserMessageText(text)
                }
            }
        }
        ui.onNodeWithTag("user-message-toggle").performClick()
        restoration.emulateSavedInstanceStateRestore()
        assertTrue(layout().lineCount > UserMessageCollapseThreshold)
        ui.onNodeWithText("收起").assertExists()
        ui.runOnIdle { text = longText + "\n另一条正文" }
        assertEquals(userMessagePreviewLines(31), layout().lineCount)
        ui.onNodeWithText("展开全文").assertExists()
    }

    @Test
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    fun chatGroupsAdjacentTextAndMentionsAndToggleDoesNotOpenTheBubbleMenu() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val client = RoleChatClient(ui.activity, scope)
        val parts =
            listOf(chatJson("type" to "at", "id" to "user")) +
                (1..29).map { chatJson("type" to "text", "text" to "内容 $it") }
        val original = parts.map { it.toString() }
        var menu = 0
        var expands = 0
        try {
            ui.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalRoleChat provides client) {
                        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            Column(
                                Modifier.background(WhaleBlue)
                                    .combinedClickable(
                                        onClick = { menu++ },
                                        onLongClick = { menu++ },
                                    )
                                    .padding(12.dp),
                            ) {
                                ChatBodyParts(
                                    true,
                                    parts,
                                    "message",
                                    onUserTextExpand = { expands++ },
                                )
                            }
                        }
                    }
                }
            }
            ui.onAllNodesWithTag("user-message-toggle").assertCountEquals(1)
            assertEquals(userMessagePreviewLines(30), layout().lineCount)
            ui.onNodeWithTag("user-message-toggle").performTouchInput { click() }
            assertEquals(30, layout().lineCount)
            assertEquals(Color.White, layout().layoutInput.style.color)
            assertEquals(0, menu)
            assertEquals(1, expands)
            assertEquals(original, parts.map { it.toString() })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun chatMediaSeparatesTextRunsAndKeepsItsNameVisible() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val client = RoleChatClient(ui.activity, scope)
        val parts =
            listOf(
                chatJson("type" to "text", "text" to longText),
                chatJson(
                    "type" to "file",
                    "id" to "synthetic-file",
                    "name" to "说明.txt",
                    "size" to 12,
                    "mime" to "text/plain",
                ),
                chatJson("type" to "text", "text" to longText),
            )
        try {
            ui.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalRoleChat provides client) {
                        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            ChatBodyParts(true, parts, "mixed")
                        }
                    }
                }
            }
            ui.onAllNodesWithTag("user-message-toggle").assertCountEquals(2)
            ui.onNodeWithText("说明.txt", substring = true).assertExists()
            ui.onAllNodesWithTag("user-message-toggle")[0].performClick()
            ui.onNodeWithText("收起").assertExists()
            ui.onNodeWithText("展开全文").assertExists()
            ui.onNodeWithText("说明.txt", substring = true).assertExists()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun incomingChatTextKeepsItsFullPresentation() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val client = RoleChatClient(ui.activity, scope)
        try {
            ui.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalRoleChat provides client) {
                        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            ChatBodyParts(
                                false,
                                listOf(chatJson("type" to "text", "text" to longText)),
                                "reply",
                            )
                        }
                    }
                }
            }
            ui.onNodeWithText(longText).assertExists()
            ui.onNodeWithTag("user-message-toggle").assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }
}
