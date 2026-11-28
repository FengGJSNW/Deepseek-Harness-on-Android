package dev.deepseek.mobile

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class SettingsLanguageFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun switchingLanguageKeepsTheActivityWindowSettingsPageAndDraft() {
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        val previousLanguage = SettingsPreferences.language
        val previousMode = AssistantState.appMode
        val conversation = AssistantState.current
        val previousDraft = conversation.draft
        try {
            ui.runOnUiThread {
                resetTransientUiForTest()
                SettingsPreferences.update("language", "zh")
                AssistantState.appMode = "work"
                conversation.draft = "保留未发送草稿"
            }
            ui.onNodeWithContentDescription("会话列表").performClick()
            ui.onNodeWithContentDescription("设置").performClick()
            ui.onNodeWithTag("settings-screen").assertIsDisplayed()
            val activity = ui.activity
            val window = activity.window.decorView
            fun assertRetained() = ui.runOnIdle {
                assertSame(activity, MainActivity.current)
                assertSame(window, MainActivity.current!!.window.decorView)
                assertEquals("保留未发送草稿", conversation.draft)
            }
            ui.onNodeWithTag("choice-语言").performScrollTo().performClick()
            ui.onNodeWithText("English").performClick()
            ui.waitUntil(5000) {
                SettingsPreferences.language == "en" &&
                    (Build.VERSION.SDK_INT < 33 ||
                        activity.resources.configuration.locales[0].language == "en")
            }
            ui.onNodeWithTag("settings-screen").assertIsDisplayed()
            assertRetained()
            ui.onNodeWithTag("choice-Language").performScrollTo().performClick()
            ui.onNodeWithText("中文").performClick()
            ui.waitUntil(5000) {
                SettingsPreferences.language == "zh" &&
                    (Build.VERSION.SDK_INT < 33 ||
                        activity.resources.configuration.locales[0].language == "zh")
            }
            ui.onNodeWithTag("settings-screen").assertIsDisplayed()
            assertRetained()
        } finally {
            ui.runOnUiThread {
                SettingsPreferences.update("language", previousLanguage)
                AssistantState.appMode = previousMode
                conversation.draft = previousDraft
            }
        }
    }
}
