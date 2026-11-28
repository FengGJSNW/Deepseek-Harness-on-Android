package dev.deepseek.mobile

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic private fixtures only. Source-only R3 dispatch; not run on device. */
@RunWith(AndroidJUnit4::class)
class BackupWorkspaceRecoveryTest {
    private lateinit var context: FixtureContext
    private lateinit var directory: File
    private lateinit var stage: File
    private var beforeChecked = false
    private var beforeOutcome: Any? = null
    private val relative = "terminal/workplace/session_test/run.sh"
    private val portable = JSONObject().put("version", 1).put("groups", JSONObject())

    @Before
    fun setUp() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(base.cacheDir, "backup-mode-test-${UUID.randomUUID()}").canonicalFile
        check(directory.mkdirs())
        context = FixtureContext(base, File(directory, "data").apply { mkdirs() })
        stage = File(directory, "stage").apply { mkdirs() }
        put(context.filesDir, relative, "original")
        put(stage, relative, "#!/bin/sh\necho restored\n")
        put(context.filesDir, "memory.md", "original memory")
        put(stage, "memory.md", "restored memory")
        beforeChecked = field("startupChecked").getBoolean(null)
        beforeOutcome = field("lastOutcome").get(null)
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
    }

    @After
    fun tearDown() {
        field("startupChecked").setBoolean(null, beforeChecked)
        field("lastOutcome").set(null, beforeOutcome)
        context.removePreferences()
        check(directory.canonicalFile.parentFile == context.baseContext.cacheDir.canonicalFile)
        directory.deleteRecursively()
    }

    @Test fun executableScriptSurvivesPreparedCopyPlanAndFinalRename() = roundTrip(true)

    @Test fun nonExecutableScriptSurvivesPreparedCopyPlanAndFinalRename() = roundTrip(false)

    @Test
    fun legacyPreparedPlanWithoutModeStillChecksContentAndRestores() {
        prepare(true)
        changePlan { plan ->
            val files = plan.getJSONArray("files")
            for (index in 0 until files.length()) files
                .getJSONObject(index)
                .remove("ownerExecutable")
        }
        // Old plans did not promise mode integrity, so absence must not reject a valid old plan.
        mode(File(root(), "new/$relative"), false)
        startNextProcess()
        assertEquals(BackupRestorePhase.COMPLETED, BackupRecovery.lastOutcome?.phase)
        assertEquals("#!/bin/sh\necho restored\n", File(context.filesDir, relative).readText())
    }

    @Test
    fun changedPreparedOwnerExecuteFailsBeforeAnyLiveReplacement() {
        prepare(true)
        mode(File(root(), "new/$relative"), false)
        startNextProcess()
        assertOriginal()
    }

    @Test
    fun explicitNullModeIsRejectedBeforeAnyLiveReplacement() {
        prepare(true)
        changePlan { plan -> row(plan, relative).put("ownerExecutable", JSONObject.NULL) }
        startNextProcess()
        assertOriginal()
    }

    @Test
    fun stringModeIsRejectedBeforeAnyLiveReplacement() {
        prepare(true)
        changePlan { plan -> row(plan, relative).put("ownerExecutable", "true") }
        startNextProcess()
        assertOriginal()
    }

    @Test
    fun modeOnNonWorkspaceFileIsRejectedBeforeAnyLiveReplacement() {
        prepare(true)
        changePlan { plan -> row(plan, "memory.md").put("ownerExecutable", true) }
        startNextProcess()
        assertOriginal()
    }

    @Test
    fun cancellingPreparedExecutableScriptRetainsOriginalContentAndMode() {
        mode(File(context.filesDir, relative), false)
        prepare(true)
        BackupRecovery.cancelPrepared(context)
        assertEquals("original", File(context.filesDir, relative).readText())
        assertFalse(executable(File(context.filesDir, relative)))
        assertFalse(BackupRecovery.hasPrepared(context))
    }

    private fun roundTrip(execute: Boolean) {
        mode(File(context.filesDir, relative), !execute)
        prepare(execute)
        val plan = JSONObject(File(root(), "restore-plan.json").readText())
        assertEquals(execute, row(plan, relative).getBoolean("ownerExecutable"))
        assertFalse(row(plan, "memory.md").has("ownerExecutable"))
        assertEquals(execute, executable(File(root(), "new/$relative")))
        startNextProcess()
        assertEquals(BackupRestorePhase.COMPLETED, BackupRecovery.lastOutcome?.phase)
        assertEquals("#!/bin/sh\necho restored\n", File(context.filesDir, relative).readText())
        assertEquals(execute, executable(File(context.filesDir, relative)))
    }

    private fun prepare(execute: Boolean) {
        mode(File(stage, relative), execute)
        val manifest =
            BackupManifest(
                2,
                0,
                "test",
                0,
                listOf(BackupArchiveScope("work", listOf("terminal/workplace", "memory.md"))),
                emptyList(),
            )
        BackupRecovery.prepare(context, stage, manifest, portable)
    }

    private fun startNextProcess() {
        changePlan { it.put("processToken", UUID.randomUUID().toString()) }
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
    }

    private fun changePlan(change: (JSONObject) -> Unit) {
        val file = File(root(), "restore-plan.json")
        val plan = JSONObject(file.readText())
        change(plan)
        FileOutputStream(file).use { output ->
            output.write(plan.toString().toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }

    private fun row(plan: JSONObject, path: String): JSONObject {
        val files = plan.getJSONArray("files")
        return (0 until files.length())
            .map { files.getJSONObject(it) }
            .single { it.getString("path") == path }
    }

    private fun assertOriginal() {
        assertEquals(BackupRestorePhase.FAILED, BackupRecovery.lastOutcome?.phase)
        assertEquals("original", File(context.filesDir, relative).readText())
        assertEquals("original memory", File(context.filesDir, "memory.md").readText())
        assertFalse(BackupFileTransaction(context.filesDir, root()).hasJournal())
    }

    private fun root() = File(context.filesDir, BackupFileTransaction.DIRECTORY)

    private fun mode(file: File, execute: Boolean) = Os.chmod(file.path, if (execute) 448 else 384)

    private fun executable(file: File) = Os.stat(file.path).st_mode and OsConstants.S_IXUSR != 0

    private fun put(root: File, path: String, text: String) =
        File(root, path).apply {
            parentFile.mkdirs()
            writeText(text)
        }

    private fun field(name: String) =
        BackupRecovery::class.java.getDeclaredField(name).apply {
            isAccessible = true
        }

    private fun resetStartup() {
        field("startupChecked").setBoolean(null, false)
        field("lastOutcome").set(null, null)
    }

    private class FixtureContext(base: Context, private val fixtureFiles: File) :
        ContextWrapper(base) {
        private val prefix = "backup-mode-test-${UUID.randomUUID()}-"
        private val names = mutableSetOf<String>()

        override fun getFilesDir(): File = fixtureFiles

        override fun getSharedPreferences(
            name: String,
            mode: Int,
        ): android.content.SharedPreferences {
            names += name
            return super.getSharedPreferences(prefix + name, mode)
        }

        fun removePreferences() = names.forEach { baseContext.deleteSharedPreferences(prefix + it) }
    }
}
