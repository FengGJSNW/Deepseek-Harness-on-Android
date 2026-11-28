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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ComposerPreviewToggleTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun emptyEditorCanTogglePreviewWithoutCreatingASecondaryMenu() {
        var text by mutableStateOf("")
        var preview by mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    ComposerDraft(text, { text = it }, "输入消息", "draft", preview = preview)
                    MarkdownPreviewToggle(preview) { preview = it }
                }
            }
        }
        ui.onNodeWithTag("draft").performClick().assertIsFocused()
        val editor = ui.onNodeWithTag("draft").fetchSemanticsNode().id
        repeat(3) {
            ui.onNodeWithTag("composer-preview-toggle")
                .assertIsEnabled()
                .performClick()
                .assertIsOn()
            ui.onNodeWithText("纯文本").assertDoesNotExist()
            ui.onNodeWithText("渲染并继续编辑").assertDoesNotExist()
            ui.onNodeWithTag("draft").assertIsFocused().performTextReplacement("**test**")
            ui.onNodeWithTag("draft").performTextReplacement("")
            ui.onNodeWithTag("composer-preview-toggle").assertIsOn().performClick().assertIsOff()
            ui.runOnIdle {
                assertEquals("", text)
                assertFalse(preview)
            }
            assertEquals(editor, ui.onNodeWithTag("draft").fetchSemanticsNode().id)
        }
    }
}
