package dev.deepseek.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsNavigationFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun entry(value: String) =
        ui.onAllNodesWithText(value).onLast().performScrollTo().performClick()

    private fun back() {
        ui.onAllNodesWithContentDescription("返回").onLast().performClick()
        ui.waitForIdle()
    }

    @Test
    fun workSettingsDestinationsAndSessionInstructions() {
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            SettingsPreferences.update("language", "zh")
            AssistantState.appMode = "work"
        }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        for ((page, value) in
            listOf(
                "浏览器" to "Agent 浏览器策略",
                "特殊权限" to "Root · su",
                "普通权限" to "麦克风",
                "通知管理" to "应用通知",
                "数据备份与归档" to "下载目录中的备份",
                "存储管理" to "缓存",
                "隐私与数据控制" to "管理记忆",
                "Hooks" to "添加 Hook",
                "工作指令" to "当前会话工作指令",
            )) {
            entry(page)
            ui.waitUntil(8000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
            back()
        }
        entry("工作指令")
        entry("当前会话工作指令")
        val text = ui.onNodeWithTag("instruction-editor")
        val context =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val manager = dev.deepseek.mobile.harness.HarnessCoordinator.get(context).contexts
        val id = AssistantState.current.id
        val original = manager.instruction("session", id).getString("text")
        try {
            text.performTextReplacement("仅当前会话的验收指令")
            ui.onNodeWithText("保存指令").performClick()
            ui.waitUntil(8000) {
                manager.instruction("session", id).getString("text") == "仅当前会话的验收指令"
            }
            assertEquals(
                "",
                manager
                    .instruction("session", java.util.UUID.randomUUID().toString())
                    .getString("text"),
            )
        } finally {
            val latest = manager.instruction("session", id)
            manager.saveUserInstruction("session", id, original, latest.getString("sha256"))
        }
    }

    @Test
    fun gearModesSharedPagesAndPersistence() {
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            SettingsPreferences.update("language", "zh")
            AssistantState.appMode = "work"
        }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onNodeWithTag("settings-mode-work").assertIsSelected()
        ui.onNodeWithText("MCP").assertExists()
        ui.onNodeWithText("配置库").assertDoesNotExist()
        TestSnapshots.capture(ui, "settings-work")
        val originalStart = SettingsPreferences.start
        try {
            entry("起始页面")
            ui.onAllNodesWithText("Chat").onLast().performClick()
            assertEquals("chat", SettingsPreferences.start)
            assertEquals("work", AssistantState.appMode)
            entry("强调色")
            val oldAccent = SettingsPreferences.accent
            try {
                TestSnapshots.capture(ui, "53-accent-options")
                ui.onNodeWithText("绿").performTouchInput { click() }
                ui.waitUntil(3000) { SettingsPreferences.accent == "绿" }
                assertEquals("绿", SettingsPreferences.accent)
            } finally {
                ui.runOnUiThread { SettingsPreferences.update("accent", oldAccent) }
            }
        } finally {
            ui.runOnUiThread { SettingsPreferences.update("start", originalStart) }
        }
        entry("MCP")
        ui.onNodeWithText("添加 MCP").assertExists()
        back()
        ui.onNodeWithText("描述").assertDoesNotExist()
        val initial = SettingsPreferences.description
        try {
            ui.onNodeWithText(initial.ifBlank { "添加个人描述" }).performScrollTo().performClick()
            ui.onNodeWithTag("profile-description").performTextReplacement("晨间列车")
            ui.onNodeWithText("保存").performClick()
            ui.onNodeWithText("晨间列车").assertExists()
            assertEquals(
                "晨间列车",
                ui.activity
                    .getSharedPreferences("settings-profile", 0)
                    .getString("description", ""),
            )
            ui.onNodeWithTag("settings-mode-chat").performScrollTo().performClick()
            ui.onNodeWithTag("settings-mode-chat").assertIsSelected()
            assertEquals("work", AssistantState.appMode)
            ui.onNodeWithText("MCP").assertDoesNotExist()
            ui.onNodeWithText("配置库").assertExists()
            entry("人格库")
            ui.waitUntil(12000) { ui.onAllNodesWithText("新建人格").fetchSemanticsNodes().isNotEmpty() }
            back()
            ui.onAllNodesWithText("人格库").onFirst().performScrollTo().performClick()
            ui.onNodeWithText("新建人格").assertExists()
            back()
            ui.onNodeWithText("网页搜索").performScrollTo()
            TestSnapshots.capture(ui, "settings-chat")
            entry("网页搜索")
            ui.onNodeWithText("Agent 浏览器策略").assertExists()
            back()
            entry("聊天服务")
            ui.onNodeWithText("导入配置").assertExists()
            back()
            ui.onNodeWithTag("settings-mode-work").performScrollTo().performClick()
            entry("模型管理")
            ui.onNodeWithText("嵌入模型").assertExists()
            back()
            entry("语言")
            ui.onNodeWithText("English").performClick()
            ui.onNodeWithText("Appearance").assertExists()
            ui.onNodeWithText("Language").performScrollTo().performClick()
            ui.onAllNodesWithText("中文").onLast().performClick()
            ui.onNodeWithContentDescription("更换用户头像").performScrollTo()
            ui.onNodeWithTag("settings-mode-selector").performTouchInput { swipeRight() }
            ui.waitForIdle()
            ui.onNodeWithTag("settings-mode-chat").assertIsSelected()
        } finally {
            ui.runOnUiThread {
                SettingsPreferences.update("description", initial)
                SettingsPreferences.update("language", "zh")
            }
        }
    }
}
