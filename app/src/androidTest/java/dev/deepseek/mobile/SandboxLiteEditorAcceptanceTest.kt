package dev.deepseek.mobile

import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Two-phase disposable Sandbox check: seed on the legacy APK, then verify after app upgrade. */
class SandboxLiteEditorAcceptanceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val evidenceRoot get() = File(context.filesDir, "qa-lite-editor")

    @Test
    fun legacySandboxSeedOrUpgradedOfflineEditorAcceptance() = runBlocking<Unit> {
        assumeTrue(Build.MODEL.contains("sdk_gphone") || Build.FINGERPRINT.contains("generic"))
        evidenceRoot.mkdirs()
        val phase = InstrumentationRegistry.getArguments().getString("phase")
        assumeTrue("Pass -e phase seed|verify|fresh to opt into this acceptance test",
            phase in setOf("seed", "verify", "fresh"))
        when (phase) {
            "seed" -> seedLegacySandbox()
            "verify" -> verifyUpgradedSandbox()
            "fresh" -> freshSandboxWithoutSeed()
            else -> error("unreachable phase")
        }
    }

    private suspend fun seedLegacySandbox() {
        val manager = SandboxManager.get(context)
        val session = sessionForSandbox()
        val suffix = UUID.randomUUID().toString().take(8)
        val preset = SandboxPreset(
            python = false,
            node = false,
            developerTools = false,
            cpp = false,
            rust = false,
            lua = false,
            offlineTools = true,
            profile = SandboxProfile.LITE,
        )
        val sandbox = withContext(Dispatchers.Main) {
            manager.create(
                "Luna-Lite-legacy-$suffix",
                RuntimeKind.ALPINE,
                SandboxOwner.SESSION,
                session.id,
                "",
                preset,
            )
        }
        awaitOperation(manager, sandbox.id)
        check(manager.errors.value[sandbox.id].isNullOrBlank()) {
            "Legacy Sandbox initialization failed: ${manager.errors.value[sandbox.id]}"
        }
        manager.allowSession(sandbox.id, session.id, true)
        val marker = "/workspace/luna-lite-legacy-$suffix.txt"
        val content = "Luna legacy Sandbox saved text $suffix\n"
        val vimrc = "set number\nset tabstop=4\n"
        val nanorc = "set linenumbers\n"
        val task = task(session.id, sandbox.id)
        val runtimes = HarnessCoordinator.get(context).runtimes
        val version = runtimes.execute(
            task,
            "printf '%s' '${shellQuote(content)}' > '$marker'; mkdir -p /root; printf '%s' '${shellQuote(vimrc)}' > /root/.vimrc; printf '%s' '${shellQuote(nanorc)}' > /root/.nanorc; sha256sum '$marker'; for t in vim nano less jq rg file; do printf '%s=' \"\$t\"; command -v \"\$t\" || true; done",
        )
        assertEquals("legacy file creation", 0, version.getInt("exitCode"))
        val hash = sha256(content.toByteArray())
        assertTrue(version.getString("stdout").contains(hash))
        restart(manager, sandbox.id)
        val restored = runtimes.execute(task, "cat '$marker'; sha256sum '$marker'; cat /root/.vimrc; cat /root/.nanorc")
        assertEquals("legacy restart readback", 0, restored.getInt("exitCode"))
        assertTrue(restored.getString("stdout").contains(content.trim()))
        assertTrue(restored.getString("stdout").contains(hash))
        assertTrue(restored.getString("stdout").contains(vimrc.trim()))
        assertTrue(restored.getString("stdout").contains(nanorc.trim()))
        File(evidenceRoot, "seed.json").writeText(
            JSONObject()
                .put("phase", "seed")
                .put("applicationId", context.packageName)
                .put("appVersionName", appVersionName())
                .put("appVersionCode", appVersionCode())
                .put("testApkVersionCode", BuildConfig.VERSION_CODE)
                .put("sandboxId", sandbox.id)
                .put("sessionId", session.id)
                .put("marker", marker)
                .put("content", content)
                .put("sha256", hash)
                .put("vimrc", vimrc)
                .put("nanorc", nanorc)
                .put("internet", manager.get(sandbox.id)?.internet ?: true)
                .put("toolProbe", version.getString("stdout"))
                .put("restartReadback", restored.getString("stdout"))
                .toString(2) + "\n",
        )
    }

    private suspend fun verifyUpgradedSandbox() {
        val seedFile = File(evidenceRoot, "seed.json")
        assertTrue("Missing legacy seed.json from v55 phase", seedFile.isFile)
        val seed = JSONObject(seedFile.readText())
        val manager = SandboxManager.get(context)
        val sandboxId = seed.getString("sandboxId")
        val sandbox = requireNotNull(manager.get(sandboxId)) { "Legacy Sandbox missing after app update" }
        assertEquals("LITE", sandbox.preset.profile.name)
        assertFalse("Sandbox must remain offline", sandbox.internet)

        val zip = File(context.cacheDir, "dsha-lite-new.zip")
        assertTrue("Stage the new Lite ZIP at cache/dsha-lite-new.zip", zip.isFile)
        val imported = RuntimeImages.get(context).importZip(Uri.fromFile(zip))
        assertEquals("alpine", imported.kind)
        val seedSessionId = seed.getString("sessionId")
        val session = sessionForSandbox()
        val sessionId = session.id
        manager.allowSession(sandboxId, sessionId, true)
        restart(manager, sandboxId)

        val task = task(sessionId, sandboxId)
        val runtimes = HarnessCoordinator.get(context).runtimes
        val tools = probeTools(runtimes, task)

        val marker = seed.getString("marker")
        val saved = runtimes.execute(
            task,
            "cat '$marker'; sha256sum '$marker'; cat /root/.vimrc; cat /root/.nanorc",
        )
        assertEquals("preserved legacy data", 0, saved.getInt("exitCode"))
        assertTrue(saved.getString("stdout").contains(seed.getString("sha256")))
        assertTrue(saved.getString("stdout").contains(seed.getString("content").trim()))
        assertTrue(saved.getString("stdout").contains(seed.getString("vimrc").trim()))
        assertTrue(saved.getString("stdout").contains(seed.getString("nanorc").trim()))

        val editors = useEditors(runtimes, task, sandboxId)
        val beforeRestart = editorReadback(runtimes, task)
        assertEditorReadback(beforeRestart)
        val beforeHashes = editorHashes(beforeRestart)

        restart(manager, sandboxId)
        val readback = runtimes.execute(
            task,
            "cat '$marker'; sha256sum '$marker'; cat /root/.vimrc; cat /root/.nanorc; cat /workspace/luna-vim-pty.txt; cat /workspace/luna-nano-pty.txt; sha256sum /workspace/luna-vim-pty.txt /workspace/luna-nano-pty.txt",
        )
        assertEquals("final editor readback", 0, readback.getInt("exitCode"))
        assertEditorReadback(readback)
        assertEquals("editor hashes survive the upgraded Sandbox restart",
            beforeHashes, editorHashes(readback))
        assertTrue(readback.getString("stdout").contains(seed.getString("sha256")))
        val dotfiles = runtimes.execute(task, "cat /root/.vimrc; cat /root/.nanorc")
        assertEquals("editor config readback", 0, dotfiles.getInt("exitCode"))
        assertTrue(dotfiles.getString("stdout").contains(seed.getString("vimrc").trim()))
        assertTrue(dotfiles.getString("stdout").contains(seed.getString("nanorc").trim()))

        File(evidenceRoot, "verify.json").writeText(
            JSONObject()
                .put("phase", "verify")
                .put("applicationId", context.packageName)
                .put("appVersionName", appVersionName())
                .put("appVersionCode", appVersionCode())
                .put("testApkVersionCode", BuildConfig.VERSION_CODE)
                .put("sandboxId", sandboxId)
                .put("sessionId", sessionId)
                .put("seedSessionSurvivedUpgrade", AssistantState.sessions.any { it.id == seedSessionId })
                .put("internet", sandbox.internet)
                .put("importedKind", imported.kind)
                .put("importedFiles", imported.files.size)
                .put("tools", tools.getString("stdout"))
                .put("editors", editors.first)
                .put("ptyBytes", editors.second)
                .put("editorHashes", JSONObject(editorHashes(readback)))
                .put("readback", readback.getString("stdout"))
                .put("dotfiles", dotfiles.getString("stdout"))
                .toString(2) + "\n",
        )
        withContext(Dispatchers.Main) { manager.delete(sandboxId) }
        awaitOperation(manager, sandboxId)
        assertNull("disposable legacy Sandbox should cleanly delete after evidence", manager.get(sandboxId))
    }

    private suspend fun freshSandboxWithoutSeed() {
        val zip = File(context.cacheDir, "dsha-lite-new.zip")
        assertTrue("Stage the new Lite ZIP at cache/dsha-lite-new.zip", zip.isFile)
        val imported = RuntimeImages.get(context).importZip(Uri.fromFile(zip))
        assertEquals("alpine", imported.kind)
        val manager = SandboxManager.get(context)
        val session = sessionForSandbox()
        val suffix = UUID.randomUUID().toString().take(8)
        val preset = SandboxPreset(
            python = false,
            node = false,
            developerTools = false,
            cpp = false,
            rust = false,
            lua = false,
            offlineTools = true,
            profile = SandboxProfile.LITE,
        )
        val sandbox = withContext(Dispatchers.Main) {
            manager.create("Luna-Lite-fresh-$suffix", RuntimeKind.ALPINE,
                SandboxOwner.SESSION, session.id, "", preset)
        }
        awaitOperation(manager, sandbox.id)
        assertNull("fresh offline Lite start", manager.errors.value[sandbox.id])
        manager.allowSession(sandbox.id, session.id, true)
        val task = task(session.id, sandbox.id)
        val runtimes = HarnessCoordinator.get(context).runtimes
        val firstTools = probeTools(runtimes, task)
        val ready = File(context.filesDir,
            "runtimes/instances/sandbox/${sandbox.id}/common-tools-v1.ready")
        assertTrue("common tool readiness marker must be persisted", ready.isFile)
        val firstMarkerTime = ready.lastModified()
        val (editors, ptyBytes) = useEditors(runtimes, task, sandbox.id)
        val firstReadback = editorReadback(runtimes, task)
        assertEditorReadback(firstReadback)
        val firstHashes = editorHashes(firstReadback)

        val startTimes = mutableListOf<Long>()
        repeat(2) {
            val started = android.os.SystemClock.elapsedRealtime()
            restart(manager, sandbox.id)
            startTimes += android.os.SystemClock.elapsedRealtime() - started
            assertEquals("common-tools marker must remain untouched on restore",
                firstMarkerTime, ready.lastModified())
            val restoredTools = probeTools(runtimes, task)
            assertEquals("tool versions must not change after restart",
                firstTools.getString("stdout"), restoredTools.getString("stdout"))
            val restored = editorReadback(runtimes, task)
            assertEditorReadback(restored)
            assertEquals("editor hashes must remain stable after restart",
                firstHashes, editorHashes(restored))
        }
        val finalReadback = editorReadback(runtimes, task)
        assertEditorReadback(finalReadback)
        assertEquals("editor hashes must survive the final restart",
            firstHashes, editorHashes(finalReadback))
        File(evidenceRoot, "fresh.json").writeText(
            JSONObject()
                .put("phase", "fresh")
                .put("appVersionName", appVersionName())
                .put("appVersionCode", appVersionCode())
                .put("testApkVersionCode", BuildConfig.VERSION_CODE)
                .put("sandboxId", sandbox.id)
                .put("internet", sandbox.internet)
                .put("importedKind", imported.kind)
                .put("importedFiles", imported.files.size)
                .put("commonToolsMarker", ready.relativeTo(context.filesDir).path)
                .put("markerLastModified", firstMarkerTime)
                .put("toolsBeforeAndAfter", firstTools.getString("stdout"))
                .put("editors", editors)
                .put("ptyBytes", ptyBytes)
                .put("editorHashes", JSONObject(firstHashes))
                .put("restartMillis", org.json.JSONArray(startTimes))
                .put("readback", finalReadback.getString("stdout"))
                .toString(2) + "\n",
        )
        withContext(Dispatchers.Main) { manager.delete(sandbox.id) }
        awaitOperation(manager, sandbox.id)
        assertNull("fresh QA Sandbox should cleanly delete", manager.get(sandbox.id))
    }

    private suspend fun probeTools(runtimes: RuntimeManager, task: PhoneTask): JSONObject {
        val result = runtimes.execute(task,
            "set -e; apk --no-network --repositories-file /dev/null info -v vim nano less jq ripgrep file ncurses-terminfo-base; for t in vim nano less jq rg file; do printf '%s=' \"\$t\"; command -v \"\$t\"; done",
            timeout = 120,
        )
        assertEquals(
            "offline common tools; stdout=${result.optString("stdout")} stderr=${result.optString("stderr")}",
            0,
            result.getInt("exitCode"),
        )
        return result
    }

    private suspend fun useEditors(
        runtimes: RuntimeManager,
        task: PhoneTask,
        sandboxId: String,
    ): Pair<String, Int> {
        val cleanup = runtimes.execute(task,
            "rm -f /workspace/luna-vim-pty.txt /workspace/luna-nano-pty.txt")
        assertEquals("clear prior disposable PTY artifacts", 0, cleanup.getInt("exitCode"))
        val vimScreen = StringBuilder()
        val editors = mutableListOf<String>()
        val vim = runtimes.openTerminal(task, onData = { _, bytes ->
            synchronized(vimScreen) { vimScreen.append(bytes.toString(Charsets.UTF_8)) }
        }, sandboxId = sandboxId)
        try {
            // Input echo contains `SHELL_%s_UP`, not the post-command marker.
            vim.vm.input(vim.id,
                "stty -echo; printf 'SHELL_%s_UP\\n' VIM\r".toByteArray())
            awaitPtyOutput(vimScreen, "SHELL_VIM_UP")
            vim.vm.input(vim.id,
                "vim -c \"echo 'VIM_'.'READY'\" /workspace/luna-vim-pty.txt; printf 'LUNA_%s_EXIT\\n' VIM\r".toByteArray())
            awaitPtyOutput(vimScreen, "VIM_READY")
            vim.vm.input(vim.id,
                "iLuna Vim PTY saved text\u001b:wq\r".toByteArray())
            awaitPtyOutput(vimScreen, "LUNA_VIM_EXIT")
        } finally {
            runtimes.closeTerminal(vim)
        }
        editors += "vim"

        val nanoScreen = StringBuilder()
        val nano = runtimes.openTerminal(task, onData = { _, bytes ->
            synchronized(nanoScreen) { nanoScreen.append(bytes.toString(Charsets.UTF_8)) }
        }, sandboxId = sandboxId)
        try {
            nano.vm.input(nano.id,
                "stty -echo; printf 'SHELL_%s_UP\\n' NANO\r".toByteArray())
            awaitPtyOutput(nanoScreen, "SHELL_NANO_UP")
            nano.vm.input(nano.id,
                "nano /workspace/luna-nano-pty.txt; printf 'LUNA_%s_EXIT\\n' NANO\r".toByteArray())
            awaitPtyOutput(nanoScreen, "GNU nano")
            nano.vm.input(nano.id, "Luna nano PTY saved text".toByteArray())
            nano.vm.input(nano.id, byteArrayOf(0x0f, 0x0d)) // Ctrl+O and Enter
            awaitPtyOutput(nanoScreen, "Wrote")
            nano.vm.input(nano.id, byteArrayOf(0x18)) // Ctrl+X
            awaitPtyOutput(nanoScreen, "LUNA_NANO_EXIT")
        } finally {
            runtimes.closeTerminal(nano)
        }
        editors += "nano"
        return editors.joinToString(",") to
            (synchronized(vimScreen) { vimScreen.length } + synchronized(nanoScreen) { nanoScreen.length })
    }

    private suspend fun awaitPtyOutput(output: StringBuilder, marker: String) {
        try {
            withTimeout(30_000) {
                while (!synchronized(output) { output.contains(marker, ignoreCase = true) }) delay(50)
            }
        } catch (timeout: TimeoutCancellationException) {
            val tail = synchronized(output) { output.toString().takeLast(2000) }
                .replace("\u001b".toRegex(), "<ESC>")
                .replace("\r".toRegex(), "<CR>")
                .replace("\n".toRegex(), "<LF>\n")
            throw AssertionError("Timed out waiting for PTY marker $marker; transcript tail=$tail", timeout)
        }
    }

    private suspend fun editorReadback(runtimes: RuntimeManager, task: PhoneTask) =
        runtimes.execute(task,
            "cat /workspace/luna-vim-pty.txt; sha256sum /workspace/luna-vim-pty.txt; cat /workspace/luna-nano-pty.txt; sha256sum /workspace/luna-nano-pty.txt")

    private fun assertEditorReadback(result: JSONObject) {
        assertEquals("editor save and restart readback", 0, result.getInt("exitCode"))
        val stdout = result.getString("stdout")
        assertTrue(stdout.contains("Luna Vim PTY saved text"))
        assertTrue(stdout.contains("Luna nano PTY saved text"))
        assertEquals(setOf("/workspace/luna-vim-pty.txt", "/workspace/luna-nano-pty.txt"),
            editorHashes(result).keys)
    }

    private fun editorHashes(result: JSONObject): Map<String, String> {
        val hashes = Regex("(?m)^([0-9a-f]{64})  (/workspace/luna-(?:vim|nano)-pty[.]txt)$")
            .findAll(result.getString("stdout"))
            .associate { it.groupValues[2] to it.groupValues[1] }
        check(hashes.size == 2) { "Missing editor SHA-256 lines: ${result.getString("stdout")}" }
        return hashes
    }

    private fun task(sessionId: String, sandboxId: String) = PhoneTask(
        sessionId = sessionId,
        text = "Lite editor acceptance",
        images = emptyList(),
        model = "deepseek-flash",
        effort = "low",
        access = "full",
        phoneTools = false,
        fileTools = true,
        workspace = "",
        terminalEnabled = true,
        terminalConfig = "",
        sandboxId = sandboxId,
        sandboxIds = setOf(sandboxId),
        sandboxOnly = true,
    )

    private suspend fun sessionForSandbox(): Conversation {
        val session = withContext(Dispatchers.Main) {
            AssistantState.initialize(context)
            AssistantState.sessions.firstOrNull() ?: AssistantState.addSession().also {
                AssistantState.persist()
            }
        }
        if (AssistantState.sessions.none { it.id == session.id }) error("QA session is unavailable")
        return session
    }

    private suspend fun restart(manager: SandboxManager, id: String) {
        withContext(Dispatchers.Main) { manager.restart(id) }
        awaitOperation(manager, id)
        assertNull("Sandbox restart failed", manager.errors.value[id])
    }

    private suspend fun awaitOperation(manager: SandboxManager, id: String) {
        withTimeout(300_000) { while (id in manager.operations.value) delay(100) }
    }

    private fun shellQuote(value: String) = value.replace("'", "'\\''")

    private fun appVersionCode() =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    private fun appVersionName() =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private fun sha256(value: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(value).joinToString("") { "%02x".format(it) }
}
