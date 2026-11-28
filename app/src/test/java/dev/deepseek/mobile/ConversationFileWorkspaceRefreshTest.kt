package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.collect
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ConversationFileWorkspaceRefreshTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var session: Conversation
    private var previousSelected = ""

    @Before
    fun openWorkspace() {
        ui.runOnUiThread {
            previousSelected = AssistantState.selectedId
            session = Conversation(title = "Files")
            AssistantState.sessions.add(session)
            AssistantState.selectedId = session.id
            WorkspaceState.open(WorkspaceTab.Files)
        }
    }

    @After
    fun closeWorkspace() {
        ui.runOnUiThread {
            WorkspaceState.reset()
            FilePreviewState.clear()
            AssistantState.sessions.remove(session)
            AssistantState.selectedId = previousSelected
        }
    }

    @Test
    fun workspaceKeepsOlderSentFilesHidesDraftsAndRefreshesOnNewDelivery() {
        val store = AttachmentStore(ui.activity)
        val sent = store.save("sent".byteInputStream(), session.id, "old-upload.txt", "text/plain")
        val draft = store.save("draft".byteInputStream(), session.id, "unsent.txt", "text/plain")
        ui.runOnUiThread {
            session.messages.add(ChatEntry("user", "", files = listOf(sent.id)))
            repeat(220) { session.messages.add(ChatEntry("assistant", "Earlier reply $it")) }
            session.files.add(draft.id)
        }
        showWorkspace(ui.activity)
        awaitText(sent.name)
        ui.onNodeWithText(draft.name).assertDoesNotExist()
        val delivered =
            store.save("report".byteInputStream(), session.id, "report.html", "text/html")
        ui.runOnIdle { session.messages.add(ChatEntry("assistant", "[Report](${delivered.link})")) }
        awaitText(delivered.name)
        ui.onNodeWithText(delivered.name).performClick()
        ui.runOnIdle { assertEquals(delivered.id, FilePreviewState.requested) }
    }

    @Test
    fun failureCanRetryAndResumeChecksUnchangedReferencesAgain() {
        val store = AttachmentStore(ui.activity)
        val sent = store.save("sent".byteInputStream(), session.id, "resume.txt", "text/plain")
        ui.runOnUiThread { session.messages.add(ChatEntry("user", "", files = listOf(sent.id))) }
        val context = FailingFilesContext(ui.activity)
        showWorkspace(context)
        awaitText("暂时无法更新会话文件")
        assertTrue("The failure must come from the injected storage read", context.reads.get() > 0)
        context.fail.set(false)
        ui.onNodeWithText("重试").performClick()
        awaitText(sent.name)
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertTrue(store.file(sent.id).delete())
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        awaitText("本会话已发送的附件和 Agent 明确交付的文件会显示在这里。")
        ui.onNodeWithText(sent.name).assertDoesNotExist()
    }

    @Test
    fun textOnlyStreamingDoesNotEmitButCompletionAndAttachmentNotificationsDo() {
        ui.runOnUiThread {
            session.messages.add(ChatEntry("stream_assistant", "", taskId = "task"))
        }
        val changes = AtomicInteger()
        val context = ui.activity
        ui.setContent {
            LaunchedEffect(session.id) {
                conversationFileWorkspaceChanges(context, session.id).collect {
                    changes.incrementAndGet()
                }
            }
        }
        ui.waitUntil(5000) { changes.get() == 1 }
        repeat(30) { chunk ->
            ui.runOnIdle {
                // This collector-only fixture has no drawn state reader to schedule a frame.
                // Apply each mutation explicitly so snapshotFlow observes every streaming chunk.
                Snapshot.withMutableSnapshot {
                    session.messages[0] = session.messages[0].copy(text = "streamed chunk $chunk")
                }
            }
        }
        ui.runOnIdle { assertEquals(1, changes.get()) }
        ui.runOnIdle {
            Snapshot.withMutableSnapshot {
                session.messages[0] = session.messages[0].copy(type = "assistant")
            }
        }
        ui.waitUntil(5000) { changes.get() == 2 }
        ui.runOnIdle {
            Snapshot.withMutableSnapshot {
                session.messages.add(ChatEntry("assistant", "Appended", taskId = "task"))
            }
        }
        ui.waitUntil(5000) { changes.get() == 3 }
        AttachmentStore(ui.activity)
            .save("new".byteInputStream(), session.id, "new.txt", "text/plain")
        ui.waitUntil(5000) { changes.get() == 4 }
    }

    private fun showWorkspace(context: Context) {
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalContext provides context) {
                    WorkspaceFiles(session.id)
                }
            }
        }
    }

    private fun awaitText(text: String) {
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class FailingFilesContext(base: Context) : ContextWrapper(base) {
        val fail = AtomicBoolean(true)
        val reads = AtomicInteger()

        override fun getFilesDir(): File {
            reads.incrementAndGet()
            if (fail.get()) throw IOException("simulated storage failure")
            return super.getFilesDir()
        }
    }
}
