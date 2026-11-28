package dev.deepseek.mobile

import android.content.res.Configuration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class Chat090SettingsFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun tap(label: String) =
        ui.onAllNodesWithText(label).onLast().performScrollTo().performClick()

    private fun back() = ui.onAllNodesWithContentDescription("返回").onLast().performClick()

    @Test
    fun headersFollowWorkInsetsAndDailyCellsUseAnEvenPitch() {
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            SettingsPreferences.update("language", "zh")
            AssistantState.appMode = "work"
        }
        fun bounds(description: String) =
            ui.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInWindow
        val window = ui.activity.window
        val safeTop = ui.runOnIdle {
            ViewCompat.getRootWindowInsets(window.decorView)!!.getInsets(
                    WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                .top
        }
        val dayTheme =
            ui.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK !=
                Configuration.UI_MODE_NIGHT_YES
        fun assertBars(light: Boolean) = ui.runOnIdle {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertEquals(light, controller.isAppearanceLightStatusBars)
            assertEquals(light, controller.isAppearanceLightNavigationBars)
        }
        val workMenu = bounds("会话列表")
        assertTrue("Work 的菜单应位于系统状态栏下方", workMenu.top >= safeTop)
        assertBars(true)
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        assertBars(dayTheme)
        val backButton = bounds("返回")
        assertTrue("设置的返回键应位于系统状态栏下方", backButton.top >= safeTop)
        assertEquals(workMenu.center.x, backButton.center.x, 1f)
        assertEquals(workMenu.center.y, backButton.center.y, 1f)
        assertEquals(
            0f,
            ui.onNodeWithTag("settings-screen").fetchSemanticsNode().boundsInWindow.top,
            1f,
        )
        TestSnapshots.capture(ui, "review-settings")

        tap("用量数据")
        TestSnapshots.capture(ui, "review-usage-overview")
        ui.onNodeWithTag("usage-heatmap").performScrollTo()
        val today = LocalDate.now()
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong()).minusWeeks(2)
        fun cell(day: LocalDate) = ui.onNodeWithContentDescription("$day，", substring = true)
        val first = cell(monday).fetchSemanticsNode().boundsInRoot
        val second = cell(monday.plusDays(1)).fetchSemanticsNode().boundsInRoot
        val nextWeek = cell(monday.plusWeeks(1)).fetchSemanticsNode().boundsInRoot
        val pitch = with(ui.density) { 20.dp.toPx() }
        assertEquals(pitch, nextWeek.left - first.left, 1f)
        assertEquals(pitch, second.top - first.top, 1f)
        cell(monday).performTouchInput { click() }.assertIsSelected()
        ui.onNodeWithText("回到最近日期").performClick()
        cell(today).assertIsSelected()
        ui.onNodeWithText("用量历史记录").performScrollTo()
        ui.mainClock.advanceTimeBy(400)
        TestSnapshots.capture(ui, "review-usage")
        tap("每周")
        ui.onNodeWithText("每周").assertIsSelected()
        tap("累计总量")
        ui.onNodeWithText("累计总量").assertIsSelected()
    }

    @Test
    fun configurationLibraryAndDestinations() {
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            SettingsPreferences.update("language", "zh")
            AssistantState.appMode = "work"
        }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        TestSnapshots.capture(ui, "090-settings")
        ui.onNodeWithTag("settings-mode-chat").performScrollTo().performClick()
        tap("配置库")
        ui.waitUntil(15000) { ui.onAllNodesWithText("当前配置").fetchSemanticsNodes().isNotEmpty() }
        TestSnapshots.capture(ui, "0901-config-library")
        ui.onNodeWithTag("current-chat-profile").performScrollTo().performClick()
        tap("配置文件管理")
        ui.onNodeWithText("新增配置文件").assertExists()
        ui.onAllNodesWithContentDescription("关闭面板").onLast().performClick()
        tap("对话模型列表")
        ui.onNodeWithText("启用此类模型").assertExists()
        ui.onNodeWithText("保存顺序").assertExists()
        TestSnapshots.capture(ui, "0901-config-models")
        ui.onAllNodesWithContentDescription("关闭面板").onLast().performClick()
        back()
        tap("远程机器人")
        tap("添加远程机器人")
        ui.onNodeWithText("生成测试令牌").performClick()
        ui.onNodeWithText("复制令牌以配置转发服务").assertExists()
        TestSnapshots.capture(ui, "0901-remote-bot")
        ui.onAllNodesWithContentDescription("关闭面板").onLast().performClick()
        back()
        tap("拓展")
        tap("表情包")
        ui.onNodeWithText("导入图片、动图或 ZIP").assertExists()
        TestSnapshots.capture(ui, "0901-sticker-library")
        back()
        back()
        tap("特殊权限")
        ui.onNodeWithText("Root · su").assertExists()
        ui.onNodeWithText("无障碍服务").assertDoesNotExist()
        back()
        tap("卡片效果")
        ui.onAllNodesWithText("材质预览").onFirst().assertExists()
    }

    @Test
    fun apiConnectionTypeReturnsToItsSourceBeforeOpeningTheEditor() {
        ui.waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            SettingsPreferences.update("language", "zh")
            AssistantState.appMode = "work"
        }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        tap("API")
        tap("添加连接")
        TestSnapshots.capture(ui, "0901-api-add")
        fun openConnectionType() {
            // Settings titles are static; the selected value owns the liquid menu.
            ui.onNodeWithTag("choice-连接类型").performScrollTo().performClick()
            ui.waitUntil(5000) { ui.onNodeWithTag("toolbar-popover").isDisplayed() }
            ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
        }
        fun assertReturnedType(label: String) {
            ui.waitUntil(5000) {
                ui.onAllNodesWithTag("toolbar-popover").fetchSemanticsNodes().isEmpty()
            }
            ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
            ui.onNodeWithTag("choice-连接类型").assertContentDescriptionEquals("连接类型：$label")
            // All connection types share the same inline editor and field labels.
            ui.onNodeWithContentDescription("连接名称").assert(hasSetTextAction())
            ui.onNodeWithText("提供商").assertExists()
            ui.onAllNodesWithContentDescription("关闭面板").assertCountEquals(0)
        }
        openConnectionType()
        TestSnapshots.capture(ui, "0901-api-types")
        tap(SEARCH_TAG)
        assertReturnedType("网络搜索")
        TestSnapshots.capture(ui, "0901-search-connection")
        openConnectionType()
        tap(LLM_TAG)
        assertReturnedType("对话模型")
    }
}
