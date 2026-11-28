package dev.deepseek.mobile

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.SandboxManager
import dev.deepseek.mobile.terminal.TerminalConfigStore
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in benchmark of the production publication reader and attachment store. */
class SandboxPublishBenchmarkTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test fun benchmarkPublication() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publishBenchmark") == "enabled")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val qa = File(context.cacheDir, "luna-qa")
        val run = args.getString("reuseRun").orEmpty()
        val requestedId = args.getString("sandboxId").orEmpty()
        require(run.isNotBlank() || requestedId.isNotBlank())
        val manager = SandboxManager.get(context)
        val fixture = if (run.isNotBlank()) {
            require(UUID.fromString(run).toString() == run)
            JSONObject(File(qa, "runs/$run/sandbox.json").readText())
        } else null
        val id = requestedId.ifBlank { fixture!!.getString("id") }
        require(UUID.fromString(id).toString() == id)
        val sandbox = requireNotNull(manager.get(id))
        require(sandbox.name.startsWith("Luna-"))
        if (fixture != null) require(fixture.getString("id") == id && fixture.getString("name") == sandbox.name)
        val session = withContext(Dispatchers.Main) {
            AssistantState.initialize(context)
            AssistantState.addSession()
        }
        manager.allowSession(id, session.id, true)
        val task = PhoneTask(
            sessionId = session.id, text = "Publication benchmark", images = emptyList(),
            model = "deepseek-flash", effort = "low", access = "full", phoneTools = false,
            fileTools = true, workspace = "", terminalEnabled = true,
            terminalConfig = TerminalConfigStore(context).load("sandbox").json().toString(),
            sandboxId = id, sandboxOnly = true,
        )
        withContext(Dispatchers.Main) { manager.start(id) }
        withTimeout(1_200_000) { while (id in manager.operations.value) delay(100) }
        assertNull(manager.errors.value[id])
        val runtime = HarnessCoordinator.get(context).runtimes
        val started = android.os.SystemClock.elapsedRealtime()
        val command = runtime.execute(task, "set -e; dd if=/dev/zero of=/workspace/dsha-bench-16.bin bs=1048576 count=16; dd if=/dev/zero of=/workspace/dsha-bench-32.bin bs=1048576 count=32", sandboxId = id)
        assertEquals(0, command.getInt("exitCode"))
        val setupMs = android.os.SystemClock.elapsedRealtime() - started
        val samples = JSONArray()
        for (mb in listOf(16, 32)) {
            val expected = MessageDigest.getInstance("SHA-256").let { digest ->
                repeat(mb) { digest.update(ByteArray(1024 * 1024)) }
                digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            }
            repeat(3) { iteration ->
                val path = "dsha-bench-$mb.bin"
                val begin = android.os.SystemClock.elapsedRealtime()
                val bytes = runtime.publication(task, path, sandboxId = id)
                val readMs = android.os.SystemClock.elapsedRealtime() - begin
                val saveStart = android.os.SystemClock.elapsedRealtime()
                val store = AttachmentStore(context)
                val attachment = store.save(ByteArrayInputStream(bytes), session.id, path, "application/octet-stream")
                val saveMs = android.os.SystemClock.elapsedRealtime() - saveStart
                val file = store.file(attachment.id)
                val actual = MessageDigest.getInstance("SHA-256").let { digest ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
                    }
                    digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                }
                assertEquals(mb.toLong() * 1024 * 1024, file.length())
                assertEquals(expected, actual)
                samples.put(JSONObject().put("size", file.length()).put("iteration", iteration + 1)
                    .put("readMs", readMs).put("saveMs", saveMs).put("sha256", actual).put("attachmentId", attachment.id))
            }
        }
        val output = File(qa, "publish-benchmark-${UUID.randomUUID()}.json")
        output.parentFile!!.mkdirs()
        output.writeText(JSONObject().put("sandboxId", id).put("sessionId", session.id)
            .put("setupMs", setupMs).put("samples", samples).toString(2))
        android.util.Log.i("SandboxPublishBench", "result=${output.absolutePath}")
    }
}
