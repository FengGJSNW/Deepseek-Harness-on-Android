package dev.deepseek.mobile

import android.app.Application
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Source-only regression coverage; do not run against an application's live data directory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private fun stage() = File(folder.root, "stage-${UUID.randomUUID()}")

    private fun legacy(vararg extra: Pair<String, ByteArray>): File =
        zip(
            "conversations-v3.json" to "{}".toByteArray(),
            "experience.json" to "{}".toByteArray(),
            *extra,
        )

    private fun zip(vararg contents: Pair<String, ByteArray>): File {
        val archive = folder.newFile("archive-${UUID.randomUUID()}.zip")
        ZipOutputStream(archive.outputStream()).use { stream ->
            contents.forEach { (path, bytes) ->
                stream.putNextEntry(ZipEntry(path))
                stream.write(bytes)
                stream.closeEntry()
            }
        }
        return archive
    }

    private fun metadata(vararg scopes: BackupArchiveScope) =
        BackupArchiveMetadata(1234, "test", 56, scopes.toList())

    private fun current(
        sources: List<BackupArchiveSource>,
        metadata: BackupArchiveMetadata,
    ): File {
        val file = folder.newFile("current-${UUID.randomUUID()}.zip")
        file.outputStream().use { BackupArchive.write(it, sources, metadata) }
        return file
    }

    @Test
    fun currentArchivePreservesDeclaredEmptyRootsAndChecksEveryPayloadDigest() {
        val archive =
            current(
                listOf(
                    BackupArchiveSource("conversations-v3.json", bytes = "{}".toByteArray()),
                    BackupArchiveSource(
                        "harness/context/instructions/global.md",
                        bytes = "Instruction".toByteArray(),
                    ),
                ),
                metadata(
                    BackupArchiveScope(
                        "work",
                        listOf("conversations-v3.json", "attachments", "harness/context"),
                    ),
                ),
            )
        val target = stage()
        val result = BackupArchive.inspectAndExtract(archive, target)
        assertFalse(result.legacy)
        assertEquals(2, result.manifest.version)
        assertEquals(1234L, result.manifest.createdAt)
        assertEquals("test", result.manifest.appVersion)
        assertEquals(2, result.manifest.files.size)
        assertTrue(result.manifest.scopes.single().roots.contains("attachments"))
        assertFalse(File(target, "attachments").exists())
        assertEquals(
            "Instruction",
            File(target, "harness/context/instructions/global.md").readText(),
        )
        assertEquals(64, result.archiveSha256.length)
        assertTrue(result.manifest.files.all { it.sha256.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test
    fun entirelyEmptyDeclaredWorkScopeIsRetainedForExplicitRestorePreview() {
        val archive =
            current(
                emptyList(),
                metadata(BackupArchiveScope("work", listOf("attachments", "screens"))),
            )
        val result = BackupArchive.inspectAndExtract(archive, stage())
        assertEquals(listOf("attachments", "screens"), result.manifest.scopes.single().roots)
        assertTrue(result.manifest.files.isEmpty())
        assertEquals(0L, result.manifest.totalBytes)
    }

    @Test
    fun legacyPreviewRestoresOnlyTheRootsActuallyCoveredByTheOldArchive() {
        val result =
            BackupArchive.inspectAndExtract(
                legacy("sessions/a/history.md" to byteArrayOf(1)),
                stage(),
            )
        assertTrue(result.legacy)
        assertEquals(1, result.manifest.version)
        assertEquals(
            listOf("conversations-v3.json", "sessions"),
            result.manifest.scopes.first().roots,
        )
        assertEquals(listOf("experience.json"), result.manifest.scopes.last().roots)
        assertFalse(result.manifest.scopes.any { it.id == "chat" })
        assertFalse(result.manifest.scopes.flatMap { it.roots }.contains("attachments"))
    }

    @Test
    fun actualWorkspacesAreNewVersionOnlyAndNewManifestsAreRecognizedWithoutLegacyMarkers() {
        val paths = listOf("workplace/session/a.txt", "harness/workspaces/objects/hash")
        val archive =
            current(
                paths.map { BackupArchiveSource(it, bytes = byteArrayOf(1)) },
                metadata(BackupArchiveScope("work", listOf("workplace", "harness/workspaces"))),
            )
        val preview = BackupArchive.inspectAndExtract(archive, stage())
        assertEquals(paths.toSet(), preview.manifest.files.map { it.path }.toSet())
        assertTrue(BackupArchive.identifiesBackup(archive))
        for (path in paths + "harness/context/instructions/global.md") {
            assertThrows(IllegalArgumentException::class.java) {
                BackupArchive.inspectAndExtract(legacy(path to byteArrayOf(1)), stage())
            }
        }
        assertTrue(BackupArchive.identifiesBackup(legacy()))
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchive.identifiesBackup(zip("notes.txt" to byteArrayOf(1)))
        }
    }

    @Test
    fun traversalAbsoluteAlternateSeparatorAndOutOfScopeEntriesNeverEscapeStaging() {
        val outside = folder.newFile("outside.txt").apply { writeText("unchanged") }
        for (path in
            listOf(
                "../outside.txt",
                "/outside.txt",
                "C:/outside.txt",
                "projects/../../outside.txt",
                "projects\\outside.txt",
                "shared_prefs/keys.xml",
                "keystore/key",
                "role-chat/chat.sqlite3",
            )) {
            val target = stage()
            assertThrows(Exception::class.java) {
                BackupArchive.inspectAndExtract(legacy(path to byteArrayOf(1)), target)
            }
            assertFalse(target.exists())
            assertEquals("unchanged", outside.readText())
        }
    }

    @Test
    fun duplicateCasePathsAndFileDirectoryConflictsAreRejectedBeforeExtraction() {
        for (archive in
            listOf(
                legacy("projects/a.txt" to byteArrayOf(1), "projects/A.txt" to byteArrayOf(2)),
                legacy("projects/a" to byteArrayOf(1), "projects/a/b.txt" to byteArrayOf(2)),
                legacy("attachments" to byteArrayOf(1)),
            )) {
            val target = stage()
            assertThrows(Exception::class.java) { BackupArchive.inspectAndExtract(archive, target) }
            assertFalse(target.exists())
        }
    }

    @Test
    fun hashMismatchOrFutureVersionDoesNotLeavePartialFiles() {
        val bytes = "{}".toByteArray()
        val manifest =
            BackupManifest(
                2,
                1234,
                "test",
                56,
                listOf(BackupArchiveScope("work", listOf("conversations-v3.json"))),
                listOf(BackupArchiveEntry("conversations-v3.json", 2, "0".repeat(64))),
            )
        for (version in listOf(2, 999)) {
            val target = stage()
            val json =
                JSONObject(manifest.encoded().toString(Charsets.UTF_8)).put("version", version)
            val archive =
                zip(
                    "conversations-v3.json" to bytes,
                    BackupManifest.FILE_NAME to json.toString().toByteArray(),
                )
            assertThrows(Exception::class.java) { BackupArchive.inspectAndExtract(archive, target) }
            assertFalse(target.exists())
        }
    }

    @Test
    fun chatScopeAcceptsOneConsistentDatabaseAndMediaButRejectsWalAndMissingDatabase() {
        val scope = metadata(BackupArchiveScope("chat", BackupArchive.CHAT_ROOTS))
        val database =
            BackupArchiveSource(
                "role-chat/chat.sqlite3",
                bytes = "SQLite format 3\u0000".toByteArray(),
            )
        val archive =
            current(
                listOf(
                    database,
                    BackupArchiveSource("role-chat/attachments/hash", bytes = byteArrayOf(1)),
                ),
                scope,
            )
        assertEquals(
            BackupArchive.CHAT_ROOTS,
            BackupArchive.inspectAndExtract(archive, stage()).manifest.scopes.single().roots,
        )
        for (sources in
            listOf(
                emptyList(),
                listOf(
                    database,
                    BackupArchiveSource("role-chat/chat.sqlite3-wal", bytes = byteArrayOf(1)),
                ),
                listOf(
                    database,
                    BackupArchiveSource("role-chat/private-key", bytes = byteArrayOf(1)),
                ),
            )) {
            assertThrows(Exception::class.java) {
                BackupArchive.write(ByteArrayOutputStream(), sources, scope)
            }
        }
    }

    @Test
    fun compressedUnpackedSingleFileManifestAndEntryBudgetsAreEnforced() {
        val archive = legacy("screens/a.jpg" to ByteArray(128 * 1024))
        for (limits in
            listOf(
                BackupArchiveLimits(archiveBytes = 22),
                BackupArchiveLimits(totalBytes = 32),
                BackupArchiveLimits(fileBytes = 32),
                BackupArchiveLimits(maxEntries = 2),
                BackupArchiveLimits(keyJsonBytes = 1),
            )) {
            val target = stage()
            assertThrows(Exception::class.java) {
                BackupArchive.inspectAndExtract(archive, target, limits)
            }
            assertFalse(target.exists())
        }
        val current =
            current(emptyList(), metadata(BackupArchiveScope("work", listOf("attachments"))))
        assertThrows(Exception::class.java) {
            BackupArchive.inspectAndExtract(
                current,
                stage(),
                BackupArchiveLimits(manifestBytes = 8),
            )
        }
    }

    @Test
    fun cancellationAfterAFileWasCreatedRemovesOnlyNewStagingAndPreservesTheArchive() {
        val archive = legacy("screens/a.jpg" to ByteArray(128 * 1024))
        val before = archive.readBytes()
        val target = stage()
        assertThrows(CancellationException::class.java) {
            BackupArchive.inspectAndExtract(
                archive,
                target,
                checkCancelled = {
                    if (File(target, "conversations-v3.json").exists())
                        throw CancellationException("cancel test")
                },
            )
        }
        assertFalse(target.exists())
        assertArrayEquals(before, archive.readBytes())
    }

    @Test
    fun forgedCentralEntryCountSymlinksAndTruncationAreRejected() {
        val original = legacy().readBytes()
        fun locate(bytes: ByteArray, marker: ByteArray) =
            (0..bytes.size - marker.size).first { index ->
                marker.indices.all { bytes[index + it] == marker[it] }
            }
        val eocd = locate(original, byteArrayOf(0x50, 0x4b, 0x05, 0x06))
        val central = locate(original, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
        val fewer =
            original.copyOf().apply {
                this[eocd + 8] = 1
                this[eocd + 10] = 1
            }
        val symlink = original.copyOf().apply { this[central + 41] = 0xa0.toByte() }
        for (broken in listOf(fewer, symlink, original.copyOf(original.size - 2))) {
            val archive =
                folder.newFile("broken-${UUID.randomUUID()}.zip").apply { writeBytes(broken) }
            val target = stage()
            assertThrows(Exception::class.java) { BackupArchive.inspectAndExtract(archive, target) }
            assertFalse(target.exists())
        }
    }

    @Test
    fun aNonemptyStagingDirectoryAndAnUnlistedPayloadAreNotModified() {
        val target = folder.newFolder("not-staging")
        val sentinel = File(target, "keep").apply { writeText("kept") }
        assertThrows(Exception::class.java) { BackupArchive.inspectAndExtract(legacy(), target) }
        assertEquals("kept", sentinel.readText())
        val manifest =
            BackupManifest(
                2,
                1L,
                "test",
                1,
                listOf(BackupArchiveScope("work", listOf("screens"))),
                emptyList(),
            )
        assertThrows(Exception::class.java) {
            BackupArchive.inspectAndExtract(
                zip(
                    BackupManifest.FILE_NAME to manifest.encoded(),
                    "screens/extra.jpg" to byteArrayOf(1),
                ),
                stage(),
            )
        }
    }
}
