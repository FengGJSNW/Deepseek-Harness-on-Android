package dev.deepseek.mobile

import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppModeTransitionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun browsers(view: View): List<MathDocumentView> = buildList {
        if (view is MathDocumentView) add(view)
        if (view is ViewGroup) repeat(view.childCount) { addAll(browsers(view.getChildAt(it))) }
    }

    @Test
    fun modeChangesKeepHistoryDraftAndBrowserAndAlignDrawerActions() {
        ui.waitUntil(40000) { AssistantState.ready && DshaFonts.ready }
        val previousId = AssistantState.selectedId
        val previousMode = AssistantState.appMode
        val previousPet = AssistantState.petEnabled
        val previousPrediction = SettingsPreferences.predictions
        val conversation = Conversation(title = "切换验收")
        conversation.draft = "切换后继续编辑"
        conversation.messages.add(ChatEntry("user", "计算折射率"))
        conversation.messages.add(ChatEntry("assistant", "折射率 \\(n=1.5\\)，这段文字应保持稳定。"))
        try {
            ui.runOnUiThread {
                resetTransientUiForTest()
                AssistantState.appMode = "work"
                AssistantState.petEnabled = false
                SettingsPreferences.enablePredictions(false)
                AssistantState.sessions.add(conversation)
                AssistantState.selectedId = conversation.id
                ui.activity.setContent { FishApp() }
            }
            ui.waitUntil(15000) { browsers(ui.activity.window.decorView).isNotEmpty() }
            ui.waitForIdle()
            val browser = browsers(ui.activity.window.decorView).single()
            ui.onNodeWithContentDescription("会话列表").performClick()
            ui.waitForIdle()
            val work = ui.onNodeWithTag("drawer-new-chat").fetchSemanticsNode().boundsInWindow
            val workGear = ui.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInWindow
            TestSnapshots.capture(ui, "52-work-drawer")
            AssistantState.awaitPersistence()
            val file = File(ui.activity.filesDir, "conversations-v3.json")
            val before = file.readBytes()
            ui.onNodeWithTag("drawer-mode").performClick()
            ui.waitForIdle()
            TestSnapshots.capture(ui, "53-mode-menu-aligned")
            val searchTop =
                ui.onNodeWithContentDescription("搜索内容").fetchSemanticsNode().boundsInWindow.top
            val menuTop =
                ui.onNodeWithTag("drawer-mode-menu").fetchSemanticsNode().boundsInWindow.top
            val popupScreen = IntArray(2)
            val activityScreen = IntArray(2)
            ui.runOnUiThread {
                android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .last { it.javaClass.name.contains("PopupLayout") }
                    .getLocationOnScreen(popupScreen)
                ui.activity.window.decorView.getLocationOnScreen(activityScreen)
            }
            assertEquals(
                "Menu aligns with the search button",
                searchTop + activityScreen[1],
                menuTop + popupScreen[1],
                1f,
            )
            ui.mainClock.autoAdvance = false
            ui.onNodeWithText("Chat", useUnmergedTree = true).performClick()
            ui.mainClock.advanceTimeBy(200)
            assertEquals(
                "Keep the returning button alive before navigation",
                "work",
                AssistantState.appMode,
            )
            TestSnapshots.capture(ui, "52-mode-menu-return")
            ui.mainClock.advanceTimeBy(750)
            ui.mainClock.autoAdvance = true
            ui.waitUntil(8000) { AssistantState.appMode == "chat" }
            ui.waitForIdle()
            val chat = ui.onNodeWithTag("create-role").fetchSemanticsNode().boundsInWindow
            val chatGear = ui.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInWindow
            assertEquals(work.left, chat.left, 1f)
            assertEquals(work.top, chat.top, 1f)
            assertEquals(workGear.left, chatGear.left, 1f)
            assertEquals(workGear.top, chatGear.top, 1f)
            TestSnapshots.capture(ui, "52-chat-drawer")
            ui.mainClock.autoAdvance = false
            repeat(3) {
                ui.runOnUiThread { AssistantState.switchMode("work") }
                ui.mainClock.advanceTimeBy(48)
                TestSnapshots.capture(ui, "52-mode-out-$it")
                ui.runOnUiThread { AssistantState.switchMode("chat") }
                ui.mainClock.advanceTimeBy(400)
                ui.runOnUiThread { AssistantState.switchMode("work") }
                ui.mainClock.advanceTimeBy(400)
                assertSame(browser, browsers(ui.activity.window.decorView).single())
                assertEquals("切换后继续编辑", conversation.draft)
            }
            ui.mainClock.autoAdvance = true
            ui.waitForIdle()
            AssistantState.awaitPersistence()
            assertArrayEquals(
                "Mode changes must not rewrite conversation history",
                before,
                file.readBytes(),
            )
            assertEquals(
                "work",
                ui.activity.getSharedPreferences("settings-profile", 0).getString("lastMode", ""),
            )
            ui.onNodeWithTag("drawer-new-chat").assertIsDisplayed()
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread {
                AssistantState.selectedId = previousId
                AssistantState.sessions.remove(conversation)
                AssistantState.switchMode(previousMode)
                AssistantState.petEnabled = previousPet
                SettingsPreferences.enablePredictions(previousPrediction)
            }
        }
    }
}
