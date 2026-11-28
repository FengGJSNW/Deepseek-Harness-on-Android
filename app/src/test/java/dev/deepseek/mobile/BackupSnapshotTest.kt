package dev.deepseek.mobile

import android.app.Application
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Regression source only: all archives and state belong to TemporaryFolder, never live storage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupSnapshotTest {
    @get:Rule val folder = TemporaryFolder()
    private val context
        get() = RuntimeEnvironment.getApplication()

    private val sessionId = UUID.randomUUID().toString()

    private fun attachment(root: File, sourceTask: String = ""): String {
        val id = UUID.randomUUID().toString()
        val dir = File(root, "attachments/$id").apply { mkdirs() }
        val content = File(dir, "content")
        content.outputStream().use {
            BackupArchive.write(
                it,
                emptyList(),
                BackupArchiveMetadata(
                    1,
                    "test",
                    1,
                    listOf(BackupArchiveScope("work", listOf("attachments"))),
                ),
            )
        }
        File(dir, "metadata.json")
            .writeText(
                LocalAttachment(
                        id,
                        sessionId,
                        "DSHA-backup-2026-11-28-123456.zip",
                        "application/zip",
                        content.length(),
                        sourceTask = sourceTask,
                    )
                    .json()
                    .toString(),
            )
        return id
    }

    private fun conversation(root: File, text: String = "") {
        File(root, "conversations-v3.json")
            .writeText(
                JSONObject().put("sessions", JSONArray()).put("note", text).toString(),
            )
    }

    @Test
    fun streamReferenceAcrossBufferBoundaryPreservesArchiveWithoutFreezingMarkdown() {
        val root = folder.newFolder()
        conversation(root)
        val referenced = attachment(root)
        val omitted = attachment(root)
        val markdown =
            File(root, "memory.md").apply {
                writeText("x".repeat(32 * 1024 - 18) + referenced + " rest")
            }
        val snapshot = BackupSnapshot.capture(context, root)
        assertEquals(setOf(omitted), snapshot.omittedBackups)
        assertFalse(snapshot.texts.containsKey(markdown.absolutePath))
        assertTrue(snapshot.texts.containsKey(File(root, "conversations-v3.json").absolutePath))
        assertTrue(snapshot.includes(File(root, "attachments/$referenced/content"), root))
        assertFalse(snapshot.includes(File(root, "attachments/$omitted/metadata.json"), root))
    }

    @Test
    fun oversizeReferenceScanConservativelyRetainsEveryNestedArchive() {
        val root = folder.newFolder()
        conversation(root)
        attachment(root)
        val memory = File(root, "memory.md")
        RandomAccessFile(memory, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
        val snapshot = BackupSnapshot.capture(context, root)
        assertTrue(snapshot.omittedBackups.isEmpty())
        assertFalse(snapshot.texts.containsKey(memory.absolutePath))
    }

    @Test
    fun corruptOrGeneratedArchivesAreKeptAndTeamMessageReferencesAreIncluded() {
        val root = folder.newFolder()
        conversation(root)
        val broken = attachment(root)
        File(root, "attachments/$broken/content").writeText("not zip")
        val generated = attachment(root, "task")
        val referenced = attachment(root)
        File(root, "agents-v1.json").writeText(JSONArray().put(referenced).toString())
        val snapshot = BackupSnapshot.capture(context, root)
        assertTrue(snapshot.omittedBackups.isEmpty())
        assertTrue(snapshot.includes(File(root, "attachments/$generated/content"), root))
    }

    @Test
    fun onlyManagedAtomicSidecarsAreOmitted() {
        val root = folder.newFolder()
        val snapshot = BackupSnapshot(emptyMap(), emptySet())
        val excluded =
            listOf(
                "conversations-v3.json.bak",
                "attachments/$sessionId/metadata.json.new",
                "events/$sessionId.json.bak",
                "projects/$sessionId/workplace_memory.md.bak",
                "harness/context/summaries/$sessionId.json.new",
                "harness/workspaces/session/$sessionId/tasks/task.json.bak",
            )
        excluded.forEach { assertFalse(it, snapshot.includes(File(root, it), root)) }
        val ordinary =
            listOf(
                "workplace/$sessionId/source.json.bak",
                "terminal/workplace/script.new",
                "attachments/$sessionId/content",
                "harness/workspaces/objects/object.bak",
            )
        ordinary.forEach { assertTrue(it, snapshot.includes(File(root, it), root)) }
    }

    @Test
    fun cancellationPropagatesWithoutDeletingOrChangingSourceFiles() {
        val root = folder.newFolder()
        conversation(root)
        val before = File(root, "conversations-v3.json").readBytes()
        assertThrows(CancellationException::class.java) {
            BackupSnapshot.capture(context, root) { throw CancellationException("cancelled") }
        }
        assertArrayEquals(before, File(root, "conversations-v3.json").readBytes())
    }
}
