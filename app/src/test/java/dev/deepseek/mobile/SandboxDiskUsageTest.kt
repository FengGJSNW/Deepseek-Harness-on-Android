package dev.deepseek.mobile

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxDiskUsageTest {
    @get:Rule val temporary = TemporaryFolder()
    private val id = UUID.randomUUID().toString()
    private val hash = "a".repeat(64)

    private fun manifest(vararg paths: String) =
        JSONArray(
                paths.map {
                    JSONObject().put("kind", "file").put("path", it).put("hash", hash)
                },
            )
            .toString()

    @Test
    fun emptyDiskReadDoesNotCreateDirectories() = runBlocking {
        val root = File(temporary.root, "new-disks")
        assertEquals(0L, sandboxDiskSavedBytes(root, id))
        assertFalse(root.exists())
    }

    @Test
    fun sharedContentCountsAtEveryMountedFileAndIgnoresOrphanBlobs() = runBlocking {
        val dir = File(temporary.root, id).apply { mkdirs() }
        File(dir, hash).writeBytes(ByteArray(64))
        File(dir, "b".repeat(64)).writeBytes(ByteArray(300))
        File(dir, "files.json").writeText(manifest("one.txt", "nested/two.txt"))
        assertEquals(128L, sandboxDiskSavedBytes(temporary.root, id))
    }

    @Test
    fun backupIsObservedWithoutTriggeringAtomicFileRecovery() = runBlocking {
        val dir = File(temporary.root, id).apply { mkdirs() }
        File(dir, hash).writeBytes(ByteArray(4))
        File(dir, "files.json").writeText("incomplete")
        val backup = File(dir, "files.json.bak").apply { writeText(manifest("old")) }
        assertEquals(4L, sandboxDiskSavedBytes(temporary.root, id))
        assertTrue(backup.exists())
        assertEquals("incomplete", File(dir, "files.json").readText())
    }

    @Test
    fun missingOrCorruptCheckpointNeverReportsZeroUsage() = runBlocking {
        val dir = File(temporary.root, id).apply { mkdirs() }
        val saved = File(dir, "files.json")
        for (content in listOf("invalid json", manifest("missing"), manifest("../escape"))) {
            saved.writeText(content)
            try {
                sandboxDiskSavedBytes(temporary.root, id)
                fail("Corrupt or missing file must surface as unavailable")
            } catch (expected: Exception) {
                assertFalse(expected is CancellationException)
            }
        }
    }

    @Test
    fun diskIdCannotEscapeItsRoot() = runBlocking {
        try {
            sandboxDiskSavedBytes(temporary.root, "../outside")
            fail("Expected invalid disk ID")
        } catch (_: IllegalArgumentException) {}
    }

    @Test
    fun cancelledReadDoesNotBecomeAnEmptyDisk() {
        val job = Job().apply { cancel() }
        try {
            runBlocking(job) { sandboxDiskSavedBytes(temporary.root, id) }
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
    }
}
