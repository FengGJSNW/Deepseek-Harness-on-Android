package dev.deepseek.mobile

import android.content.Context
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import dev.deepseek.mobile.runtime.*
import dev.deepseek.mobile.workflow.WorkMode
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Human-driven Work integration bridge. This test is skipped unless explicitly selected with
 * `-e luna enabled` and supplied a manifest in the app's private cache/luna-qa directory.
 *
 * Every request traverses the packaged WebView, AgentService.send, normal model permissions and
 * native tool routing. No provider address other than this test's pinned loopback server is used.
 */
class LunaWorkSandboxTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context
        get() = instrumentation.targetContext
    private val qaRoot: File
        get() = File(context.cacheDir, "luna-qa")

    @Test
    fun externallyDrivenWorkTasksUseRealSandboxRoutes() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Pass -e luna enabled to opt into the interactive test", args.getString("luna") == "enabled")
        val manifestFile = File(qaRoot, "manifest.json")
        assumeTrue("Stage cache/luna-qa/manifest.json first", manifestFile.isFile)
        val manifest = JSONObject(manifestFile.readText())
        val cases = manifest.optJSONArray("cases") ?: JSONArray()
        assertTrue("manifest.json must contain at least one case", cases.length() > 0)

        await("Work engine ready", 30_000) { AssistantState.ready && AgentService.current != null }

        val priorSelected = AssistantState.selectedId
        val priorMode = AssistantState.appMode
        val priorPolicy = AssistantState.policy
        val priorConfigured = AssistantState.configured
        val credentials = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)
        val savedPolicy = credentials.getString("model-policy", null)
        var keyId = ""
        var createdSandbox = ""
        var priorInternet: Boolean? = null
        var priorFallback = false
        val terminalSettings = dev.deepseek.mobile.terminal.TerminalConfigStore(context)
        val priorSandboxTerminal = terminalSettings.load("sandbox")
        val testSessions = mutableListOf<Conversation>()
        val runId = UUID.randomUUID().toString()
        val runRoot = File(File(qaRoot, "runs"), runId)
        check(runRoot.mkdirs()) { "Cannot create private Luna QA output directory" }
        File(qaRoot, "current-run").writeText(runRoot.absolutePath)
        android.util.Log.i("LunaWork", "runDir=${runRoot.absolutePath}")

        val bridge = LunaRequestBridge(runRoot)
        val failures = mutableListOf<String>()
        var model: RoleChatTestModel? = null
        try {
            val sandboxManager = SandboxManager.get(context)
            val firstName = safeSegment(cases.getJSONObject(0).optString("name", "case-1"))
            val firstSession = onMain { AssistantState.addSession() }
            testSessions += firstSession
            val presetJson = manifest.optJSONObject("preset")
            val preset =
                if (presetJson == null)
                    SandboxPreset(
                        python = true,
                        node = false,
                        developerTools = false,
                        offlineTools = true,
                        profile = SandboxProfile.LITE,
                    )
                else SandboxPreset.from(presetJson, RuntimeKind.ALPINE)
            val runtime = when (manifest.optString("runtime", "alpine")) {
                "light" -> RuntimeKind.LIGHT
                else -> RuntimeKind.ALPINE
            }
            val sandbox =
                onMain {
                    val previous = manifest.optString("reuseRun")
                    if (previous.isNotBlank()) {
                        require(UUID.fromString(previous).toString() == previous)
                        val fixture = JSONObject(File(qaRoot, "runs/$previous/sandbox.json").readText())
                        val record = requireNotNull(sandboxManager.get(fixture.getString("id")))
                        require(record.name == fixture.getString("name") && record.name.startsWith("Luna-"))
                        sandboxManager.start(record.id)
                        record
                    } else sandboxManager.create(
                        "Luna-${runId.take(8)}-${firstName.take(24)}",
                        runtime,
                        SandboxOwner.SESSION,
                        firstSession.id,
                        "",
                        preset,
                    )
                }
            createdSandbox = sandbox.id
            if (manifest.has("internet")) {
                priorInternet = sandbox.internet
                priorFallback = sandbox.publicDnsFallback
                sandboxManager.change(sandbox.id) {
                    it.copy(internet = manifest.getBoolean("internet"), publicDnsFallback = manifest.optBoolean("publicDnsFallback", it.publicDnsFallback))
                }
            }
            if (manifest.has("commandTimeoutSeconds")) {
                val seconds = manifest.getInt("commandTimeoutSeconds")
                require(seconds in 1..300)
                terminalSettings.save(priorSandboxTerminal.copy(rules = JSONObject(priorSandboxTerminal.rules).put("timeout_seconds", seconds).toString()))
            }
            File(runRoot, "sandbox.json").writeText(requireNotNull(sandboxManager.get(sandbox.id)).json().toString(2))
            await("Sandbox startup", 1_200_000) { sandbox.id !in sandboxManager.operations.value }
            assertNull(sandboxManager.errors.value[sandbox.id])

            // The loopback model temporarily installs its test CA as the process-wide HTTPS
            // factory. Start the Alpine guest first so signed image/repository downloads retain
            // the device's original trust store.
            model = RoleChatTestModel { request, _ -> bridge.reply(request) }
            keyId =
                KeyStore(context).save(
                    "luna-loopback-fixture",
                    "Luna 本地回环测试",
                    ApiProvider.DEEPSEEK,
                    setOf(ApiCapability.CHAT),
                    address = model.address,
                )

            val modelRef = "$keyId::${ApiModels.FLASH}"
            val modelConnections = ModelConnections(context)
            val currentKeys = KeyStore(context).list()
            modelConnections.verified(modelRef, Operation.TOOLS)
            modelConnections.change(currentKeys, "model", modelRef, "visible", true)
            modelConnections.change(currentKeys, "model", modelRef, "tool_calling", true)
            AssistantState.policy = modelConnections.load(currentKeys)
            AssistantState.configured = true

            for (i in 0 until cases.length()) {
                val spec = cases.getJSONObject(i)
                val caseName = safeSegment(spec.optString("name", "case-${i + 1}"))
                val session =
                    if (i == 0) firstSession
                    else onMain { AssistantState.addSession() }.also(testSessions::add)
                sandboxManager.allowSession(sandbox.id, session.id, true)
                session.model = ApiModels.FLASH
                session.modelConnection = keyId
                session.access = spec.optString("access", "full")
                session.phoneTools = spec.optBoolean("phoneTools", true)
                session.fileTools = true
                session.terminalEnabled = true
                session.sandboxEnabled = spec.optString("mode", "only") == "only"
                session.sandboxId = sandbox.id
                session.terminalLevel =
                    spec.optString(
                        "terminalLevel",
                        if (session.sandboxEnabled) "sandbox" else "app",
                    )
                session.workMode = WorkMode.EXECUTE
                session.title = "Luna QA · $caseName"
                session.titleGenerationAttempted = true
                importInputs(spec, session)
                onMain {
                    AssistantState.appMode = "work"
                    AssistantState.select(session.id)
                }

                bridge.beginCase(caseName)
                val prompt = spec.optString("prompt").ifBlank { "请检查已附加输入，完成本任务并总结实际验证结果。" }
                val result = onMain { AgentService.current!!.send(prompt) }
                if (result != AgentService.SendResult.QUEUED) {
                    failures += "$caseName: $result"
                    File(runRoot, "$caseName-result.json").writeText(
                        JSONObject()
                            .put("sendResult", result.name)
                            .put("feedback", AssistantState.error)
                            .put("sessionId", session.id)
                            .put("sandboxId", sandbox.id)
                            .toString(2),
                    )
                    android.util.Log.w("LunaWork", "case=$caseName sendResult=$result feedback=${AssistantState.error}")
                    continue
                }
                val task = AssistantState.tasks.firstOrNull { it.sessionId == session.id && it.text == prompt }
                    ?: error("AgentService.send did not enqueue case $caseName")
                check(task.access == session.access && task.sandboxOnly == session.sandboxEnabled) {
                    "Work did not apply the requested access or Sandbox mode for $caseName"
                }
                File(runRoot, "$caseName-session.json").writeText(
                    JSONObject()
                        .put("case", caseName)
                        .put("access", task.access)
                        .put("mode", if (session.sandboxEnabled) "only" else "hybrid")
                        .put("sessionId", session.id)
                        .put("taskId", task.id)
                        .put("sandboxId", sandbox.id)
                        .put(
                            "imports",
                            JSONArray(task.files.map { id ->
                                val imported = AttachmentStore(context).get(id)
                                JSONObject()
                                    .put("id", id)
                                    .put("name", imported.name)
                                    .put("mime", imported.mime)
                                    .put("path", "/workspace/" + sandboxAttachmentPath(id, imported.name))
                            }),
                        )
                        .toString(2),
                )
                val timeoutMs = spec.optLong("timeoutMs", 480_000).coerceIn(15_000, 900_000)
                await("Task completion for $caseName", timeoutMs) {
                    if (task.approval) bridge.handleApproval(task) else bridge.clearApproval()
                    task.status in setOf("done", "error", "failed", "cancelled", "interrupted")
                }
                File(runRoot, "$caseName-result.json").writeText(
                    JSONObject()
                        .put("taskId", task.id)
                        .put("status", task.status)
                        .put("progress", task.progress)
                        .put("steps", JSONArray(task.steps))
                        .put(
                            "messages",
                            JSONArray(session.messages.map {
                                JSONObject().put("type", it.type).put("text", it.text)
                                    .put("images", JSONArray(it.images)).put("files", JSONArray(it.files))
                            }),
                        )
                        .toString(2),
                )
                if (task.status != "done") {
                    android.util.Log.e("LunaWork", "case=$caseName status=${task.status} progress=${task.progress} error=${AssistantState.error}")
                    failures += "$caseName: ${task.status} ${task.progress}"
                }
                val expected = spec.optString("expectedPublication")
                if (expected.isNotEmpty()) {
                    val store = AttachmentStore(context)
                    val published = session.messages.filter { it.type == "file" }.flatMap { it.files }
                    val delivered = published.firstOrNull { id ->
                            val file = store.get(id)
                            file.name == expected && file.sessionId == session.id &&
                                file.sourceTask == task.id && store.file(id).length() > 0
                    }
                    if (delivered == null) failures += "$caseName: missing published attachment $expected"
                    else spec.optJSONObject("expectedJson")?.let { fields ->
                        val json = JSONObject(store.file(delivered).readText())
                        for (key in fields.keys()) {
                            if (json.opt(key) != fields.get(key))
                                failures += "$caseName: $expected field $key is ${json.opt(key)}, expected ${fields.get(key)}"
                        }
                    }
                }
            }
            assertTrue(failures.toString(), failures.isEmpty())
        } finally {
            model?.close()
            if (manifest.has("commandTimeoutSeconds")) terminalSettings.save(priorSandboxTerminal)
            priorInternet?.let { original -> SandboxManager.get(context).change(createdSandbox) { it.copy(internet = original, publicDnsFallback = priorFallback) } }
            if (keyId.isNotBlank()) KeyStore(context).delete(keyId)
            val edit = credentials.edit()
            if (savedPolicy == null) edit.remove("model-policy") else edit.putString("model-policy", savedPolicy)
            check(edit.commit()) { "Could not restore the previous model permissions" }
            AssistantState.policy = priorPolicy
            AssistantState.configured = priorConfigured
            AssistantState.appMode = priorMode
            if (AssistantState.sessions.any { it.id == priorSelected }) AssistantState.select(priorSelected)
            AssistantState.persist()
            File(runRoot, "summary.json").writeText(
                JSONObject()
                    .put("runId", runId)
                    .put("sandboxId", createdSandbox)
                    .put("sessions", JSONArray(testSessions.map { it.id }))
                    .put("preserved", true)
                    .toString(2),
            )
        }
    }

    private fun importInputs(spec: JSONObject, session: Conversation) {
        val inputRoot = File(qaRoot, "input").canonicalFile
        val files = spec.optJSONArray("files") ?: JSONArray()
        for (i in 0 until files.length()) {
            val row = files.opt(i)
            val sourceName = if (row is JSONObject) row.getString("source") else row.toString()
            val source = File(inputRoot, safeSegment(sourceName)).canonicalFile
            require(source.path.startsWith(inputRoot.path + File.separator) && source.isFile) {
                "Missing staged input file: $sourceName"
            }
            val displayName = if (row is JSONObject) row.optString("name", source.name) else source.name
            val mime = if (row is JSONObject) row.optString("mime") else ""
            val attachment = FileInputStream(source).use {
                AttachmentStore(context).save(it, session.id, displayName, mime)
            }
            session.files.add(attachment.id)
        }

        val images = spec.optJSONArray("images") ?: JSONArray()
        val screenDir = File(context.filesDir, "screens").apply { mkdirs() }
        for (i in 0 until images.length()) {
            val row = images.opt(i)
            val sourceName = safeSegment(if (row is JSONObject) row.getString("source") else row.toString())
            val source = File(inputRoot, sourceName).canonicalFile
            require(source.path.startsWith(inputRoot.path + File.separator) && source.isFile) {
                "Missing staged image: $sourceName"
            }
            val displayName = if (row is JSONObject) row.optString("name", source.name) else source.name
            val declaredMime = if (row is JSONObject) row.optString("mime") else ""
            val attachment =
                FileInputStream(source).use {
                    AttachmentStore(context).save(it, session.id, displayName, declaredMime)
                }
            assertTrue(attachment.mime.startsWith("image/"))
            val imageId = attachment.id
            val bitmap =
                android.graphics.ImageDecoder.decodeBitmap(
                    android.graphics.ImageDecoder.createSource(
                        AttachmentStore(context).file(imageId),
                    ),
                ) { decoder, size, _ ->
                    val scale = 1280f / maxOf(size.size.width, size.size.height, 1280)
                    decoder.setTargetSize(
                        (size.size.width * scale).toInt().coerceAtLeast(1),
                        (size.size.height * scale).toInt().coerceAtLeast(1),
                    )
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }
            val screenCopy = File(screenDir, "$imageId.jpg")
            screenCopy.outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it)
            }
            bitmap.recycle()
            assertTrue("Screenshot fallback JPEG missing", screenCopy.isFile && screenCopy.length() > 0)
            assertEquals(displayName, AttachmentStore(context).get(imageId).name)
            session.images.add(imageId)
        }
    }

    private inline fun <T> onMain(crossinline block: () -> T): T {
        val result = java.util.concurrent.atomic.AtomicReference<T>()
        val error = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        instrumentation.runOnMainSync {
            try { result.set(block()) } catch (t: Throwable) { error.set(t) }
        }
        error.get()?.let { throw it }
        return result.get()
    }

    private fun await(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < until) {
            if (condition()) return
            Thread.sleep(100)
        }
        fail("Timed out waiting for $label")
    }

    private fun safeSegment(value: String): String {
        require(value.isNotBlank() && value.length <= 100 && value !in setOf(".", ".."))
        require(value.none { it == '/' || it == '\\' || it.isISOControl() })
        return value
    }

    private inner class LunaRequestBridge(private val runRoot: File) {
        private var activeCase = ""
        private var nextRequest = 0
        private var nextApproval = 0
        private var lastApprovalQuestion = ""

        fun beginCase(name: String) {
            activeCase = safeSegment(name)
            nextRequest = 0
            nextApproval = 0
            lastApprovalQuestion = ""
            File(runRoot, activeCase).mkdirs()
        }

        fun handleApproval(task: PhoneTask) {
            val question = task.question
            if (question.isBlank() || question == lastApprovalQuestion) return
            lastApprovalQuestion = question
            val index = ++nextApproval
            val directory = File(runRoot, activeCase)
            atomicWrite(File(directory, "approval-%04d.json".format(index)), JSONObject()
                .put("question", question).put("terminal", task.terminalApproval)
                .put("taskId", task.id).put("source", "observed pending approval UI").toString(2))
            val response = File(directory, "approval-response-%04d.json".format(index))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (!response.isFile && System.nanoTime() < deadline && task.approval) Thread.sleep(100)
            if (!response.isFile || !task.approval || task.question != question) {
                atomicWrite(File(directory, "approval-result-%04d.json".format(index)),
                    JSONObject().put("result", "not-clicked").toString(2))
                return
            }
            val choice = JSONObject(response.readText()).optString("choice", "deny")
            val label = when {
                choice != "allow" -> "拒绝"
                task.terminalApproval -> "允许本次命令"
                else -> "允许这次操作"
            }
            try {
                ui.onNodeWithText(label).performClick()
                atomicWrite(File(directory, "approval-result-%04d.json".format(index)), JSONObject()
                    .put("result", "clicked").put("label", label)
                    .put("source", "QA automated UI selection").toString(2))
            } catch (error: Throwable) {
                atomicWrite(File(directory, "approval-result-%04d.json".format(index)), JSONObject()
                    .put("result", "click-failed").put("error", error.toString()).toString(2))
                throw error
            }
        }

        fun clearApproval() { lastApprovalQuestion = "" }

        @Synchronized
        fun reply(request: JSONObject): JSONObject {
            require(activeCase.isNotBlank()) { "Model request arrived outside an active case" }
            val index = ++nextRequest
            val directory = File(runRoot, activeCase)
            val messages = request.optJSONArray("messages") ?: JSONArray()
            val tools = request.optJSONArray("tools") ?: JSONArray()
            val results = JSONArray((0 until messages.length()).mapNotNull { i ->
                messages.optJSONObject(i)?.takeIf { it.optString("role") == "tool" }
            })
            atomicWrite(File(directory, "request-%04d.json".format(index)), request.toString(2))
            atomicWrite(File(directory, "tools-%04d.json".format(index)), tools.toString(2))
            atomicWrite(File(directory, "tool-results-%04d.json".format(index)), results.toString(2))
            val response = File(directory, "response-%04d.json".format(index))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
            while (!response.isFile && System.nanoTime() < deadline) Thread.sleep(100)
            check(response.isFile) {
                "No Luna reply for $activeCase request $index; see request-%04d.json".format(index)
            }
            return normalizeResponse(JSONObject(response.readText()))
        }

        private fun normalizeResponse(value: JSONObject): JSONObject {
            if (value.has("choices")) return value
            val message = value.optJSONObject("message") ?: value
            val finish = if ((message.optJSONArray("tool_calls")?.length() ?: 0) > 0) "tool_calls" else "stop"
            return JSONObject().put(
                "choices",
                JSONArray().put(
                    JSONObject().put("message", message).put("finish_reason", finish),
                ),
            )
        }

        private fun atomicWrite(file: File, text: String) {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(text)
            check(temp.renameTo(file)) { "Could not publish ${file.name}" }
        }
    }
}
