package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h900dp-mdpi")
class WorkflowSelectionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val owned = mutableListOf<PhoneTask>()

    private fun task(conversation: Conversation, text: String): PhoneTask =
        PhoneTask(
                sessionId = conversation.id,
                text = text,
                images = emptyList(),
                model = "deepseek-flash",
                effort = "low",
                access = "read",
                phoneTools = false,
                fileTools = false,
                workspace = "",
            )
            .apply { status = "done" }
            .also {
                owned += it
                AssistantState.tasks.add(it)
            }

    @After
    fun removeFixtures() {
        ui.runOnUiThread { AssistantState.tasks.removeAll(owned.toSet()) }
    }

    @Test
    fun explicitTaskSelectionSurvivesSwitchingWorkspaceTabsAndNewTasks() {
        val conversation = Conversation()
        val older = task(conversation, "第一项任务，用于检查历史任务选择是否保留")
        task(conversation, "第二项任务，用于检查最新任务是否误抢选择")
        var shown by mutableStateOf(true)
        ui.setContent {
            val saved = rememberSaveableStateHolder()
            MaterialTheme {
                if (shown)
                    saved.SaveableStateProvider("workflow") { WorkflowWorkspace(conversation) }
                else Text("另一个工作区标签")
            }
        }
        ui.onNodeWithText(older.text.take(12)).performClick().assertIsSelected()
        ui.onNodeWithText(older.text).assertExists()
        ui.runOnIdle { shown = false }
        ui.onNodeWithText("另一个工作区标签").assertExists()
        ui.runOnIdle { shown = true }
        ui.onNodeWithText(older.text.take(12)).assertIsSelected()
        ui.onNodeWithText(older.text).assertExists()
        ui.runOnIdle { task(conversation, "第三项任务，在阅读历史计划期间加入的任务") }
        ui.onNodeWithText(older.text.take(12)).assertIsSelected()
        ui.onNodeWithText(older.text).assertExists()
        ui.onNodeWithText("最近任务").assertIsNotSelected()
    }

    @Test
    fun defaultSelectionFollowsLatestAndRemovedSelectionFallsBackToVisibleTask() {
        val conversation = Conversation()
        val older = task(conversation, "第一项任务，在删除所选任务后应安全回退")
        task(conversation, "第二项任务，用于确认没有手选时跟随最新")
        ui.setContent { MaterialTheme { WorkflowWorkspace(conversation) } }
        ui.onNodeWithText("最近任务").assertIsSelected()
        lateinit var latest: PhoneTask
        ui.runOnIdle { latest = task(conversation, "第三项任务，作为当前最新任务显示正确内容") }
        ui.onNodeWithText(latest.text).assertExists()
        ui.onNodeWithText("最近任务").assertIsSelected()
        ui.onNodeWithText(older.text.take(12)).performClick().assertIsSelected()
        ui.runOnIdle { AssistantState.tasks.remove(older) }
        ui.onNodeWithText(latest.text).assertExists()
        ui.onNodeWithText("最近任务").assertIsSelected()
        ui.onNodeWithText(older.text).assertDoesNotExist()
    }
}
