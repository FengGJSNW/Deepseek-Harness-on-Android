package dev.deepseek.mobile

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class FeatureNavigationFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun openDrawer(mode: String) {
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            SettingsPreferences.update("language", "zh")
            AssistantState.appMode = mode
        }
        ui.onNodeWithContentDescription("会话列表", useUnmergedTree = true).performClick()
    }

    private fun back() {
        ui.onAllNodesWithContentDescription("返回").onLast().performClick()
        ui.waitForIdle()
    }

    @Test
    fun workToolboxAndIndependentFilesAndReferencesHaveWorkingBackNavigation() {
        openDrawer("work")
        ui.onNodeWithTag("drawer-toolbox").performClick()
        ui.onNodeWithText("Clash").assertIsDisplayed()
        ui.onNodeWithText("远程").assertIsDisplayed()
        ui.onNodeWithText("用量信息").performClick()
        back()
        ui.onNodeWithText("Clash").assertIsDisplayed()
        TestSnapshots.capture(ui, "feature-toolbox")
        back()
        ui.onNodeWithTag("drawer-files").performClick()
        ui.onNodeWithTag("conversation-files").assertIsDisplayed()
        ui.onNodeWithTag("conversation-files-search")
            .performTextInput("missing-file-for-navigation-test")
        ui.waitUntil(8000) { ui.onAllNodesWithText("没有匹配的文件").fetchSemanticsNodes().isNotEmpty() }
        back()
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onAllNodesWithText("关于").onLast().performScrollTo().performClick()
        TestSnapshots.capture(ui, "feature-about")
        ui.onNodeWithText("引用").performScrollTo().performClick()
        ui.onNodeWithTag("about-references").assertIsDisplayed()
        TestSnapshots.capture(ui, "feature-references")
        ui.onNodeWithTag("about-references").performScrollToNode(hasText("libsu"))
        ui.onNodeWithText("libsu").assertIsDisplayed()
        back()
        ui.onNodeWithText("引用").assertExists()
    }

    @Test
    fun chatDrawerUsesTheSameToolboxAndFilesDestinations() {
        openDrawer("chat")
        ui.onNodeWithTag("drawer-toolbox").performClick()
        ui.onNodeWithText("Clash").assertIsDisplayed()
        back()
        ui.onNodeWithTag("drawer-files").performClick()
        ui.onNodeWithTag("conversation-files").assertIsDisplayed()
        back()
        ui.onNodeWithTag("drawer-toolbox").assertIsDisplayed()
    }
}
