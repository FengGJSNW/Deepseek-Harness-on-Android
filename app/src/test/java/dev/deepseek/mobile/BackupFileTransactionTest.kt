package dev.deepseek.mobile

import android.app.Application
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sources only in this dispatch: no restore test has been executed against device or fixture data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupFileTransactionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun interruptionAtEveryPreparedOrSwapStepRestoresEveryOriginalRootTogether() {
        val checkpoints = mutableListOf<String>()
        val reference = fixture()
        reference
            .transaction { checkpoints += it }
            .apply {
                prepare(reference.replacements)
                swap()
            }
        assertTrue(checkpoints.contains("journal:PREPARED"))
        assertTrue(checkpoints.contains("journal:SWAPPED"))
        for (checkpoint in checkpoints) {
            val sample = fixture()
            val before = sample.liveSnapshot()
            val transaction = sample.transaction { if (it == checkpoint) throw SimulatedCrash() }
            expectFailure<SimulatedCrash> {
                transaction.prepare(sample.replacements)
                transaction.swap()
            }
            assertTrue(sample.recover())
            assertEquals("after $checkpoint", before, sample.liveSnapshot())
            assertTrue("preferences still require recovery on retry", sample.recover())
            assertTrue(sample.beforeSettings.isFile)
        }
    }

    @Test
    fun interruptionDuringEveryRollbackStepCanBeRecoveredAgain() {
        val checkpoints = mutableListOf<String>()
        val reference = fixture()
        reference.transaction().apply {
            prepare(reference.replacements)
            swap()
        }
        reference.transaction { checkpoints += it }.rollback()
        for (checkpoint in checkpoints) {
            val sample = fixture()
            val before = sample.liveSnapshot()
            sample.transaction().apply {
                prepare(sample.replacements)
                swap()
            }
            expectFailure<SimulatedCrash> {
                sample.transaction { if (it == checkpoint) throw SimulatedCrash() }.rollback()
            }
            assertTrue(sample.recover())
            assertEquals("after $checkpoint", before, sample.liveSnapshot())
        }
    }

    @Test
    fun committedDataIsNeverAutomaticallyRolledBackAndCleanupKeepsPreferencesUntilCallerFinishes() {
        val sample = fixture()
        val transaction = sample.transaction()
        transaction.prepare(sample.replacements)
        transaction.swap()
        val restored = sample.liveSnapshot()
        transaction.commit()
        assertTrue(transaction.isCommitted())
        assertFalse(File(sample.data, "conversations-v3.json.bak").exists())
        assertFalse(File(sample.data, "memory.md.new").exists())
        assertFalse(sample.recover())
        assertEquals(restored, sample.liveSnapshot())
        expectFailure<IllegalStateException> { transaction.rollback() }
        assertTrue(File(sample.root, "old/role-chat/chat.sqlite3").exists())
        transaction.finishCleanup()
        assertFalse(transaction.hasJournal())
        assertFalse(File(sample.root, "old").exists())
        assertEquals("old portable preferences", sample.beforeSettings.readText())
        assertEquals(restored, sample.liveSnapshot())
    }

    @Test
    fun commitDirectorySyncFailureKeepsMarkerAndRollbackCopiesForNextProcess() {
        val sample = fixture()
        var failSync = false
        val transaction =
            BackupFileTransaction(
                sample.data,
                sample.root,
                {
                    if (failSync) throw java.io.IOException("directory sync failed")
                },
            )
        transaction.prepare(sample.replacements)
        transaction.swap()
        failSync = true
        expectFailure<java.io.IOException> { transaction.commit() }
        assertTrue(transaction.isCommitted())
        assertTrue(File(sample.root, "old/conversations-v3.json").isFile)
        assertTrue(File(sample.root, "old/conversations-v3.json.bak").isFile)
        assertFalse(sample.recover())
    }

    @Test
    fun prepareCancellationDoesNotTouchLiveDataOrDeleteCallerPreferences() {
        val sample = fixture()
        val before = sample.liveSnapshot()
        var checks = 0
        expectFailure<CancellationException> {
            sample.transaction().prepare(sample.replacements) {
                if (++checks == 4) throw CancellationException("cancel")
            }
        }
        assertFalse(sample.transaction().hasJournal())
        assertFalse(File(sample.root, "new").exists())
        assertEquals(before, sample.liveSnapshot())
        assertEquals("old portable preferences", sample.beforeSettings.readText())
    }

    @Test
    fun cancellingAfterOneSwapRequiresRollbackAndCannotEraseTheRollbackCopies() {
        val sample = fixture()
        val before = sample.liveSnapshot()
        var originalMoved = false
        val transaction = sample.transaction {
            if (it == "old:conversations-v3.json") originalMoved = true
        }
        transaction.prepare(sample.replacements)
        expectFailure<CancellationException> {
            transaction.swap { if (originalMoved) throw CancellationException() }
        }
        expectFailure<IllegalStateException> { transaction.finishCleanup() }
        assertTrue(sample.recover())
        assertEquals(before, sample.liveSnapshot())
    }

    @Test
    fun originalsAreCapturedAtSwapTimeNotWhenAUserOpensThePreview() {
        val sample = fixture()
        val transaction = sample.transaction()
        transaction.prepare(sample.replacements)
        File(sample.data, "persona_memory.md").writeText("created while previewing")
        val before = sample.liveSnapshot()
        transaction.swap()
        transaction.rollback()
        assertEquals(before, sample.liveSnapshot())
    }

    @Test
    fun missingOldCopyNeverDeletesAnUnmovedOrPreviouslyRestoredLiveRoot() {
        val sample = fixture()
        val before = sample.liveSnapshot()
        val transaction = sample.transaction {
            if (it == "journal:SWAPPING") throw SimulatedCrash()
        }
        transaction.prepare(sample.replacements)
        expectFailure<SimulatedCrash> { transaction.swap() }
        assertFalse(File(sample.root, "old/conversations-v3.json").exists())
        assertTrue(sample.recover())
        assertEquals(before, sample.liveSnapshot())
        assertTrue(sample.recover())
        assertEquals(before, sample.liveSnapshot())
    }

    @Test
    fun cannotCommitBeforeAllSwapsAndCannotCleanupPreparedRollbackCopies() {
        val sample = fixture()
        val transaction = sample.transaction()
        transaction.prepare(sample.replacements)
        expectFailure<IllegalStateException> { transaction.commit() }
        expectFailure<IllegalStateException> { transaction.finishCleanup() }
        transaction.rollback()
        transaction.finishCleanup()
        assertTrue(sample.beforeSettings.exists())
    }

    @Test
    fun rejectsUnknownRootsParentTraversalAndIncorrectTransactionLocation() {
        val sample = fixture()
        for (name in
            listOf(
                "../outside",
                "role-chat/attachments",
                "Role-Chat",
                "keys",
                "/projects",
                "harness",
            )) {
            expectFailure<IllegalArgumentException> {
                sample.transaction().prepare(mapOf(name to null))
            }
        }
        expectFailure<IllegalArgumentException> {
            BackupFileTransaction(sample.data, File(sample.data, "arbitrary-directory"), {})
        }
        expectFailure<IllegalArgumentException> {
            sample.transaction().prepare(mapOf("role-chat" to File(sample.data, "role-chat")))
        }
        assertEquals("old database", File(sample.data, "role-chat/chat.sqlite3").readText())
    }

    @Test
    fun rejectsSymbolicLinksInStagingAndLiveRootsWithoutFollowingThem() {
        val sample = fixture()
        val outside = File(sample.stage, "private").apply { mkdirs() }
        File(outside, "keep.txt").writeText("untouched")
        val link = File(sample.stage, "linked")
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (failure: Exception) {
            assumeNoException("Host cannot create test symlinks", failure)
        }
        expectFailure<IllegalArgumentException> {
            sample.transaction().prepare(mapOf("projects" to link))
        }
        sample.transaction().prepare(mapOf("projects" to File(sample.stage, "workplace")))
        Files.createSymbolicLink(File(sample.data, "projects").toPath(), outside.toPath())
        expectFailure<IllegalStateException> { sample.transaction().swap() }
        assertEquals("untouched", File(outside, "keep.txt").readText())
        assertTrue(Files.isSymbolicLink(File(sample.data, "projects").toPath()))
    }

    @Test
    fun malformedJournalFailsClosedAndDoesNotDeleteCurrentData() {
        val sample = fixture()
        val before = sample.liveSnapshot()
        sample.transaction().prepare(sample.replacements)
        File(sample.root, "journal.json").writeText("{broken")
        expectFailure<Exception> { sample.recover() }
        expectFailure<Exception> { sample.transaction().finishCleanup() }
        assertEquals(before, sample.liveSnapshot())
        assertTrue(sample.beforeSettings.exists())
    }

    @Test
    fun unexpectedNewLiveRootDuringRollbackIsPreservedAndReportedAsAConflict() {
        val sample = fixture()
        val transaction = sample.transaction {
            if (it == "journal:SWAPPING") throw SimulatedCrash()
        }
        transaction.prepare(sample.replacements)
        expectFailure<SimulatedCrash> { transaction.swap() }
        File(sample.data, "persona_memory.md").writeText("external write")
        expectFailure<IllegalStateException> { sample.recover() }
        assertEquals("external write", File(sample.data, "persona_memory.md").readText())
        assertTrue(sample.transaction().hasJournal())
    }

    private fun fixture(): Fixture {
        val parent = temporary.newFolder()
        val data = File(parent, "data").apply { mkdirs() }
        val stage = File(parent, "stage").apply { mkdirs() }
        fun put(root: File, name: String, value: String): File =
            File(root, name).apply {
                parentFile.mkdirs()
                writeText(value)
            }
        put(data, "conversations-v3.json", "old conversations")
        put(data, "conversations-v3.json.bak", "earlier atomic conversations")
        put(data, "memory.md.new", "interrupted atomic memory")
        put(data, "memory.md", "old memory")
        put(data, "role-chat/chat.sqlite3", "old database")
        put(data, "role-chat/attachments/photo.png", "old media")
        put(stage, "conversations.json", "new conversations")
        put(stage, "persona.md", "new memory")
        put(stage, "chat/chat.sqlite3", "new database")
        put(stage, "chat/attachments/photo.png", "new media")
        put(stage, "workplace/document.txt", "new document")
        val root = File(data, BackupFileTransaction.DIRECTORY).apply { mkdirs() }
        val before = put(root, "portable-before.json", "old portable preferences")
        return Fixture(
            data,
            root,
            stage,
            before,
            linkedMapOf(
                "conversations-v3.json" to File(stage, "conversations.json"),
                "role-chat" to File(stage, "chat"),
                "memory.md" to null,
                "persona_memory.md" to File(stage, "persona.md"),
                "harness/workspaces" to File(stage, "workplace"),
            ),
        )
    }

    private data class Fixture(
        val data: File,
        val root: File,
        val stage: File,
        val beforeSettings: File,
        val replacements: Map<String, File?>,
    ) {
        fun transaction(afterStep: (String) -> Unit = {}) =
            BackupFileTransaction(data, root, {}, afterStep)

        fun recover(): Boolean = BackupFileTransaction.recover(data, root, {})

        fun liveSnapshot(): Map<String, String> =
            data
                .walkTopDown()
                .onEnter { it != root }
                .filter { it.isFile }
                .associate { it.relativeTo(data).invariantSeparatorsPath to it.readText() }
    }

    private class SimulatedCrash : Error()

    private inline fun <reified T : Throwable> expectFailure(action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            if (failure is T) return
            throw AssertionError(
                "Expected ${T::class.java.name}, got ${failure.javaClass.name}",
                failure,
            )
        }
        fail("Expected ${T::class.java.name}")
    }
}
