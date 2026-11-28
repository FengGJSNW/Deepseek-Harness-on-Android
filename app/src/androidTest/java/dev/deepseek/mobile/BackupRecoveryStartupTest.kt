package dev.deepseek.mobile

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic private directories/preferences only; source added in a no-test-execution dispatch. */
@RunWith(AndroidJUnit4::class)
class BackupRecoveryStartupTest {
    private lateinit var context: FixtureContext
    private lateinit var directory: File
    private lateinit var staging: File
    private lateinit var portable: JSONObject
    private lateinit var manifest: BackupManifest
    private var previousStartupChecked = false
    private var previousOutcome: Any? = null

    @Before
    fun prepareFixture() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(base.cacheDir, "backup-recovery-test-${UUID.randomUUID()}").canonicalFile
        check(directory.mkdirs())
        context = FixtureContext(base, File(directory, "data").apply { mkdirs() })
        staging = File(directory, "stage").apply { mkdirs() }
        File(context.filesDir, "memory.md").writeText("original memory")
        context
            .getSharedPreferences("settings-profile", Context.MODE_PRIVATE)
            .edit()
            .putString("name", "original name")
            .commit()
        portable =
            JSONObject()
                .put("version", 1)
                .put(
                    "groups",
                    JSONObject().put("settings-profile", JSONObject().put("name", "restored name")),
                )
        File(staging, "memory.md").writeText("restored memory")
        File(staging, "portable-settings.json").writeText(portable.toString())
        manifest =
            BackupManifest(
                2,
                0,
                "test",
                0,
                listOf(
                    BackupArchiveScope("work", listOf("memory.md")),
                    BackupArchiveScope("settings", listOf("portable-settings.json")),
                ),
                emptyList(),
            )
        previousStartupChecked = field("startupChecked").getBoolean(null)
        previousOutcome = field("lastOutcome").get(null)
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
    }

    @After
    fun removeFixture() {
        field("startupChecked").setBoolean(null, previousStartupChecked)
        field("lastOutcome").set(null, previousOutcome)
        context.removeFixturePreferences()
        check(directory.canonicalFile.parentFile == context.baseContext.cacheDir.canonicalFile)
        directory.deleteRecursively()
    }

    @Test
    fun preparingAndReenteringTheSameProcessDoesNotApplyDataOrPreferences() {
        BackupRecovery.prepare(context, staging, manifest, portable)
        assertTrue(BackupRecovery.hasPrepared(context))
        assertOriginal()
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
        assertOriginal()
        assertTrue(BackupRecovery.hasPrepared(context))
        BackupRecovery.cancelPrepared(context)
        assertFalse(BackupRecovery.hasPrepared(context))
        assertOriginal()
    }

    @Test
    fun aNewProcessAppliesValidatedFilesAndPreferencesTogether() {
        BackupRecovery.prepare(context, staging, manifest, portable)
        simulateDifferentProcess()
        BackupRecovery.recoverBeforeOpen(context)
        assertEquals("restored memory", File(context.filesDir, "memory.md").readText())
        assertEquals("restored name", name())
        assertEquals(BackupRestorePhase.COMPLETED, BackupRecovery.lastOutcome?.phase)
        assertFalse(transaction().hasJournal())
        assertFalse(BackupRecovery.hasPrepared(context))
    }

    @Test
    fun modifiedPreparedFileFailsValidationAndPreservesCurrentData() {
        BackupRecovery.prepare(context, staging, manifest, portable)
        File(root(), "new/memory.md").writeText("tampered")
        simulateDifferentProcess()
        BackupRecovery.recoverBeforeOpen(context)
        assertOriginal()
        assertEquals(BackupRestorePhase.FAILED, BackupRecovery.lastOutcome?.phase)
        assertFalse(transaction().hasJournal())
    }

    @Test
    fun interruptedSwapRollsBackFilesAndPartiallyAppliedPreferencesBeforeOpeningServices() {
        BackupRecovery.prepare(context, staging, manifest, portable)
        durableWrite(
            File(root(), "portable-before.json"),
            BackupPortableSettings.capture(context).toString(),
        )
        transaction().swap()
        BackupPortableSettings.apply(context, portable)
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
        assertOriginal()
        assertEquals(BackupRestorePhase.FAILED, BackupRecovery.lastOutcome?.phase)
        assertFalse(transaction().hasJournal())
    }

    @Test
    fun missingPreferenceRollbackSnapshotFailsClosedAndKeepsFileRollbackCopies() {
        BackupRecovery.prepare(context, staging, manifest, portable)
        transaction().swap()
        resetStartup()
        try {
            BackupRecovery.recoverBeforeOpen(context)
            fail("Services must not start with an incomplete recovery")
        } catch (_: IOException) {
            assertTrue(transaction().hasJournal())
            assertEquals("original memory", File(root(), "old/memory.md").readText())
        }
    }

    @Test
    fun chatRestoreHoldsExistingOutboxWithoutErasingDraftsOrSelections() {
        includeChatSnapshot()
        val prefs = outboxPreferences()
        prefs
            .edit()
            .putString(
                "out.local.old",
                "{\"id\":\"old\",\"room\":\"old-room\",\"_delivery\":\"queued\"}",
            )
            .putString("draft.local.old-room", "keep draft")
            .putString("server", "keep server")
            .commit()
        BackupRecovery.prepare(context, staging, manifest, portable)
        simulateDifferentProcess()
        BackupRecovery.recoverBeforeOpen(context)
        assertEquals(
            BackupRecovery.lastOutcome?.message,
            BackupRestorePhase.COMPLETED,
            BackupRecovery.lastOutcome?.phase,
        )
        assertEquals("restored memory", File(context.filesDir, "memory.md").readText())
        assertEquals("restored name", name())
        val held = JSONObject(prefs.getString("out.local.old", null)!!)
        assertEquals("held", held.getString("_delivery"))
        assertTrue(held.getBoolean("_paused"))
        assertNull(ChatOutbox(prefs).claim("out.local.old", "any-server"))
        assertEquals("keep draft", prefs.getString("draft.local.old-room", null))
        assertEquals("keep server", prefs.getString("server", null))
        assertFalse(File(root(), "before-outbox.json").exists())
    }

    @Test
    fun interruptedChatSwapRestoresExactQueueStringsAndOnlyOutboxKeys() {
        includeChatSnapshot()
        val prefs = outboxPreferences()
        val raw =
            "{ \"id\": \"pending\", \"_delivery\": \"unknown\", \"failed\": \"original field\" }"
        prefs.edit().putString("out.local.pending", raw).commit()
        BackupRecovery.prepare(context, staging, manifest, portable)
        saveRollbackSnapshots()
        transaction().swap()
        ChatOutbox(prefs).holdAfterRestore()
        prefs
            .edit()
            .putString("out.local.extra", "{}")
            .putString("draft.local.room", "retained draft")
            .commit()
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
        assertOriginal()
        assertEquals(raw, prefs.getString("out.local.pending", null))
        assertFalse(prefs.contains("out.local.extra"))
        assertEquals("retained draft", prefs.getString("draft.local.room", null))
        assertFalse(transaction().hasJournal())
    }

    @Test
    fun chatRollbackRequiresAnOutboxSnapshotEvenWhenTheCurrentQueueIsEmpty() {
        includeChatSnapshot()
        BackupRecovery.prepare(context, staging, manifest, portable)
        durableWrite(
            File(root(), "portable-before.json"),
            BackupPortableSettings.capture(context).toString(),
        )
        transaction().swap()
        resetStartup()
        try {
            BackupRecovery.recoverBeforeOpen(context)
            fail("Missing outbox rollback snapshot must block startup")
        } catch (_: IOException) {
            assertTrue(transaction().hasJournal())
            assertEquals("original memory", File(root(), "old/memory.md").readText())
        }
    }

    @Test
    fun explicitEmptyOutboxSnapshotAllowsChatRollbackAndRemovesOnlyNewOutboxKeys() {
        includeChatSnapshot()
        BackupRecovery.prepare(context, staging, manifest, portable)
        saveRollbackSnapshots()
        assertEquals(
            0,
            JSONObject(File(root(), "before-outbox.json").readText())
                .getJSONObject("entries")
                .length(),
        )
        transaction().swap()
        outboxPreferences()
            .edit()
            .putString("out.local.new", "{}")
            .putString("draft.local.room", "keep")
            .commit()
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
        assertOriginal()
        assertFalse(outboxPreferences().contains("out.local.new"))
        assertEquals("keep", outboxPreferences().getString("draft.local.room", null))
    }

    @Test
    fun failedOutboxRollbackCommitKeepsBothSnapshotsAndCanRetry() {
        assertPreferenceRollbackFailurePreservesJournal(BackupOutboxSnapshot.PREFERENCES)
    }

    @Test
    fun failedPortableRollbackCommitKeepsOutboxSnapshotAndCanRetry() {
        assertPreferenceRollbackFailurePreservesJournal("settings-profile")
    }

    @Test
    fun committedRetryMustSyncBeforeDiscardingRollbackData() {
        includeChatSnapshot()
        BackupRecovery.prepare(context, staging, manifest, portable)
        saveRollbackSnapshots()
        var failSync = false
        val transaction =
            BackupFileTransaction(
                context.filesDir,
                root(),
                {
                    if (failSync) throw IOException("directory sync failed")
                },
            )
        transaction.swap()
        BackupPortableSettings.apply(context, portable)
        ChatOutbox(outboxPreferences()).holdAfterRestore()
        transaction.commit()
        failSync = true
        try {
            transaction.confirmCommittedDurable()
            fail("Visible COMMITTED must not bypass a failed durability check")
        } catch (_: IOException) {
            assertTrue(transaction.hasJournal())
            assertTrue(File(root(), "portable-before.json").isFile)
            assertTrue(File(root(), "before-outbox.json").isFile)
            assertEquals("original memory", File(root(), "old/memory.md").readText())
        }
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
        assertEquals(BackupRestorePhase.COMPLETED, BackupRecovery.lastOutcome?.phase)
        assertFalse(transaction.hasJournal())
    }

    private fun assertPreferenceRollbackFailurePreservesJournal(group: String) {
        includeChatSnapshot()
        val raw = "{\"id\":\"old\",\"_delivery\":\"failed\",\"error\":\"original\"}"
        outboxPreferences().edit().putString("out.local.old", raw).commit()
        BackupRecovery.prepare(context, staging, manifest, portable)
        saveRollbackSnapshots()
        transaction().swap()
        BackupPortableSettings.apply(context, portable)
        ChatOutbox(outboxPreferences()).holdAfterRestore()
        context.failNextCommitFor = group
        resetStartup()
        try {
            BackupRecovery.recoverBeforeOpen(context)
            fail("A preference rollback commit failure must keep startup blocked")
        } catch (_: IOException) {
            assertTrue(transaction().hasJournal())
            assertTrue(File(root(), "portable-before.json").isFile)
            assertTrue(File(root(), "before-outbox.json").isFile)
        }
        resetStartup()
        BackupRecovery.recoverBeforeOpen(context)
        assertOriginal()
        assertEquals(raw, outboxPreferences().getString("out.local.old", null))
        assertFalse(transaction().hasJournal())
    }

    private fun includeChatSnapshot() {
        val chat = File(staging, "role-chat").apply { mkdirs() }
        val source = File(directory, "chat-source").apply { mkdirs() }
        val database = ChatDatabase(source)
        val connection = database.db
        try {
            // Match export: close a checkpointed source, then copy only the standalone database.
            // Disabling WAL in-place can leave an Android rollback journal in the input fixture.
            val pause = database.maintenance.pauseIfIdle()
            pause.controlled { database.closeForMaintenance() }
            File(source, "chat.sqlite3").copyTo(File(chat, "chat.sqlite3"))
        } finally {
            connection.close()
        }
        manifest =
            manifest.copy(
                scopes = manifest.scopes + BackupArchiveScope("chat", listOf("role-chat")),
            )
    }

    private fun saveRollbackSnapshots() {
        durableWrite(
            File(root(), "portable-before.json"),
            BackupPortableSettings.capture(context).toString(),
        )
        durableWrite(
            File(root(), "before-outbox.json"),
            BackupOutboxSnapshot.capture(outboxPreferences()).toString(),
        )
    }

    private fun outboxPreferences() =
        context.getSharedPreferences(BackupOutboxSnapshot.PREFERENCES, Context.MODE_PRIVATE)

    private fun simulateDifferentProcess() {
        val plan = File(root(), "restore-plan.json")
        val value = JSONObject(plan.readText()).put("processToken", UUID.randomUUID().toString())
        durableWrite(plan, value.toString())
        resetStartup()
    }

    private fun durableWrite(file: File, text: String) {
        FileOutputStream(file).use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
    }

    private fun name() =
        context.getSharedPreferences("settings-profile", Context.MODE_PRIVATE).getString("name", "")

    private fun assertOriginal() {
        assertEquals("original memory", File(context.filesDir, "memory.md").readText())
        assertEquals("original name", name())
    }

    private fun root() = File(context.filesDir, BackupFileTransaction.DIRECTORY)

    private fun transaction() = BackupFileTransaction(context.filesDir, root())

    private fun field(name: String) =
        BackupRecovery::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun resetStartup() {
        field("startupChecked").setBoolean(null, false)
        field("lastOutcome").set(null, null)
    }

    private class FixtureContext(base: Context, private val fixtureFiles: File) :
        ContextWrapper(base) {
        private val prefix = "backup-recovery-test-${UUID.randomUUID()}-"
        private val names = mutableSetOf<String>()
        var failNextCommitFor: String? = null

        override fun getFilesDir(): File = fixtureFiles

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            names += name
            val preferences = super.getSharedPreferences(prefix + name, mode)
            return object : SharedPreferences by preferences {
                override fun edit(): SharedPreferences.Editor {
                    val editor = preferences.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun commit(): Boolean {
                            val saved = editor.commit()
                            if (failNextCommitFor == name) {
                                failNextCommitFor = null
                                return false
                            }
                            return saved
                        }
                    }
                }
            }
        }

        fun removeFixturePreferences() {
            names.forEach { baseContext.deleteSharedPreferences(prefix + it) }
        }
    }
}
