package dev.deepseek.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.deepseek.mobile.terminal.*
import dev.deepseek.mobile.runtime.*
import java.io.File
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Uses the actual Work card and AgentService approval callback with synthetic private files. */
class TerminalApprovalCardTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private suspend fun approveViaService(task: PhoneTask, run: TerminalRun, reason: String): String {
        val service = requireNotNull(AgentService.current)
        val method = AgentService::class.java.getDeclaredMethod(
            "approveTerminal", PhoneTask::class.java, TerminalRun::class.java,
            String::class.java, Continuation::class.java,
        ).apply { isAccessible = true }
        return suspendCoroutineUninterceptedOrReturn { continuation ->
            method.invoke(service, task, run, reason, continuation)
        }
    }

    @Test
    fun sandboxCardReusesBoundedPreviewAndRejectsLinkSubstitution() {
        assumeTrue(android.os.Build.MODEL.contains("sdk_gphone"))
        ui.waitUntil(30000) { AssistantState.ready && AgentService.current != null }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val priorSession = AssistantState.selectedId
        val priorActive = AssistantState.activeTaskId
        val priorMode = AssistantState.appMode
        val sandboxes = SandboxManager.get(context)
        lateinit var session: Conversation
        lateinit var sandbox: SandboxRecord
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
            session = AssistantState.addSession()
            sandbox = sandboxes.create(
                "Preview-${UUID.randomUUID().toString().take(8)}", RuntimeKind.ALPINE,
                SandboxOwner.SESSION, session.id, "",
            )
        }
        val snapshot = TerminalSnapshot("sandbox", TerminalPolicy.sandboxDefaults(), ReviewerConfig.defaultText)
        fun task(access: String = "ask") = PhoneTask(
            sessionId = session.id, text = "Preview synthetic instructions", images = emptyList(),
            model = "deepseek-flash", effort = "off", access = access, phoneTools = false,
            fileTools = true, workspace = "", terminalEnabled = true,
            terminalConfig = snapshot.json().toString(), sandboxId = sandbox.id, sandboxOnly = true,
        )
        var reviews = 0
        var approvals = 0
        var decision = RuleDecision.ALLOW
        val manager = TerminalManager(context,
            { _, _, _ -> reviews++; ReviewVerdict(decision, "synthetic review") },
            { task, run, reason -> approvals++; approveViaService(task, run, reason) },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var outcome: Result<JSONObject>? = null
        fun launch(block: suspend () -> JSONObject) {
            outcome = null
            scope.launch { outcome = runCatching { block() } }
        }
        fun start(t: PhoneTask, command: String) {
            ui.runOnUiThread {
                AssistantState.tasks.add(t)
                AssistantState.activeTaskId = t.id
                t.status = "running"
                launch { manager.execute(t, JSONObject().put("command", command)) }
            }
        }
        try {
            ui.waitUntil(300000) { sandbox.id !in sandboxes.operations.value }
            assertNull(sandboxes.errors.value[sandbox.id])
            ui.runOnUiThread { sandboxes.allowSession(sandbox.id, session.id, true) }
            ui.runOnUiThread {
                launch {
                    manager.harness.runtimes.workspaceTool(
                        task("full"), "workspace_write",
                        JSONObject().put("name", "AGENTS.md").put("text", "one\ntwo\nthree\n"),
                    )
                }
            }
            ui.waitUntil(180000) { outcome != null }
            outcome!!.getOrThrow()
            start(task(), "node -e 'console.log(\"probe\")'")
            ui.waitUntil(180000) { outcome != null }
            assertTrue(outcome!!.getOrThrow().optBoolean("executionStarted"))
            assertEquals(0, approvals)
            start(task(), "cat <<'EOF'\nsynthetic heredoc\nEOF")
            ui.waitUntil(180000) { outcome != null }
            assertEquals("synthetic heredoc\n", outcome!!.getOrThrow().getString("stdout"))
            assertEquals(0, approvals)
            start(task(), "PIP_CONFIG_FILE=/dev/null printenv PIP_CONFIG_FILE")
            ui.waitUntil(180000) { outcome != null }
            assertEquals("/dev/null\n", outcome!!.getOrThrow().getString("stdout"))
            assertEquals(0, approvals)
            decision = RuleDecision.DENY
            start(task(), "echo synthetic-denied")
            ui.waitUntil(180000) { outcome != null }
            assertEquals("denied", outcome!!.getOrThrow().getString("status"))
            assertFalse(outcome!!.getOrThrow().optBoolean("executionStarted"))
            assertEquals(0, approvals)
            decision = RuleDecision.ALLOW
            start(task(), "head -n 2 AGENTS.md")
            ui.waitUntil(30000) { AssistantState.running?.terminalApproval == true }
            ui.onNodeWithText("允许类似命令").assertIsDisplayed().performClick()
            ui.waitUntil(180000) { outcome != null }
            assertEquals(0, outcome!!.getOrThrow().getInt("exitCode"))
            start(task(), "head -n 1 AGENTS.md")
            ui.waitUntil(180000) { outcome != null }
            val reused = outcome!!.getOrThrow()
            assertEquals("one\n", reused.getString("stdout"))
            assertTrue(reused.getString("reason").contains("同类"))
            assertEquals(5, reviews)
            assertEquals(1, approvals)
            start(task("auto"), "head -n 2 AGENTS.md")
            ui.waitUntil(30000) { AssistantState.running?.terminalApproval == true }
            ui.onNodeWithText("允许类似命令").assertIsDisplayed().performClick()
            ui.waitUntil(180000) { outcome != null }
            assertEquals("one\ntwo\n", outcome!!.getOrThrow().getString("stdout"))
            start(task("auto"), "head -n 1 AGENTS.md")
            ui.waitUntil(180000) { outcome != null }
            assertEquals("one\n", outcome!!.getOrThrow().getString("stdout"))
            assertTrue(outcome!!.getOrThrow().getString("reason").contains("同类"))
            assertEquals(6, reviews)
            assertEquals(2, approvals)
            ui.runOnUiThread {
                launch {
                    manager.harness.runtimes.execute(
                        task("full"), "mv AGENTS.md synthetic.txt && ln -s synthetic.txt AGENTS.md",
                        sandboxId = sandbox.id,
                    )
                }
            }
            ui.waitUntil(180000) { outcome != null }
            assertEquals(0, outcome!!.getOrThrow().getInt("exitCode"))
            start(task(), "head -n 1 AGENTS.md")
            ui.waitUntil(180000) { outcome != null }
            val blocked = outcome!!.getOrThrow()
            assertEquals("failed", blocked.getString("status"))
            assertFalse(blocked.optString("stdout").contains("one"))
            assertEquals(2, approvals)
            val receipt = File(context.cacheDir, "luna-qa/similar-grant-result.json")
            receipt.parentFile?.mkdirs()
            receipt.writeText(JSONObject()
                .put("sandboxId", sandbox.id)
                .put("selectedButton", "允许类似命令")
                .put("modesClicked", org.json.JSONArray(listOf("ask", "auto")))
                .put("approvalCards", approvals)
                .put("reviewsIncludingProbeHeredocAndDeniedFixture", reviews)
                .put("reusedRead", reused.getString("stdout"))
                .put("linkSubstitution", blocked.getString("status")).toString(2))
        } finally {
            scope.cancel()
            manager.close()
            ui.runOnUiThread {
                sandboxes.delete(sandbox.id)
                AssistantState.tasks.removeAll { it.sessionId == session.id }
                AssistantState.activeTaskId = priorActive
                AssistantState.sessions.remove(session)
                AssistantState.selectedId = priorSession
                AssistantState.appMode = priorMode
            }
        }
    }

    @Test
    fun similarButtonApprovesOnlyBoundedPreviewAcrossTasks() {
        ui.waitUntil(30000) { AssistantState.ready && AgentService.current != null }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val priorSession = AssistantState.selectedId
        val priorActive = AssistantState.activeTaskId
        val priorMode = AssistantState.appMode
        lateinit var session: Conversation
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
            session = AssistantState.addSession()
        }
        val root = File(context.filesDir, "terminal/workplace/session_${session.id}").apply { mkdirs() }
        File(root, "AGENTS.md").writeText("one\ntwo\nthree\n")
        val snapshot = TerminalSnapshot("isolated", TerminalPolicy.defaults(), ReviewerConfig.defaultText)
        fun task() = PhoneTask(
            sessionId = session.id, text = "Preview synthetic instructions", images = emptyList(),
            model = "deepseek-flash", effort = "off", access = "ask", phoneTools = false,
            fileTools = false, workspace = "", terminalEnabled = true,
            terminalConfig = snapshot.json().toString(),
        )
        var reviews = 0
        var approvals = 0
        val manager = TerminalManager(context,
            { _, _, _ -> reviews++; ReviewVerdict(RuleDecision.ALLOW, "synthetic review") },
            { task, run, reason -> approvals++; approveViaService(task, run, reason) },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var output: JSONObject? = null
        fun start(t: PhoneTask, command: String) {
            output = null
            ui.runOnUiThread {
                AssistantState.tasks.add(t)
                AssistantState.activeTaskId = t.id
                t.status = "running"
                scope.launch { output = manager.execute(t, JSONObject().put("command", command)) }
            }
        }
        try {
            start(task(), "head -n 2 AGENTS.md")
            ui.waitUntil(30000) { AssistantState.running?.terminalApproval == true }
            ui.onNodeWithText("允许类似命令").assertIsDisplayed().performClick()
            ui.waitUntil(30000) { output != null }
            assertEquals(0, output!!.getInt("exitCode"))
            assertEquals(1, reviews)
            assertEquals(1, approvals)
            start(task(), "head -n 1 AGENTS.md")
            ui.waitUntil(30000) { output != null }
            assertEquals(0, output!!.getInt("exitCode"))
            assertTrue(output!!.getString("reason").contains("同类"))
            assertEquals(1, reviews)
            assertEquals(1, approvals)
        } finally {
            scope.cancel()
            manager.close()
            ui.runOnUiThread {
                AssistantState.tasks.removeAll { it.sessionId == session.id }
                AssistantState.activeTaskId = priorActive
                AssistantState.sessions.remove(session)
                AssistantState.selectedId = priorSession
                AssistantState.appMode = priorMode
            }
            root.deleteRecursively()
        }
    }
}
