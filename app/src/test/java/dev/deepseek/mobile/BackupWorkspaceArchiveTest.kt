package dev.deepseek.mobile

import android.app.Application
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** All archives and executable bits belong to synthetic temporary fixtures, never user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupWorkspaceArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val script = "#!/bin/sh\nprintf hello\n".toByteArray()

    private fun stage() = File(folder.root, "stage-${UUID.randomUUID()}")

    private fun requirePosix() {
        assumeTrue(
            Files.getFileAttributeView(
                folder.root.toPath(),
                PosixFileAttributeView::class.java,
                NOFOLLOW_LINKS,
            ) != null,
        )
    }

    private fun ownerExecute(file: File) =
        Files.getPosixFilePermissions(file.toPath(), NOFOLLOW_LINKS).contains(OWNER_EXECUTE)

    private fun setExecute(file: File, executable: Boolean) {
        val permissions =
            Files.getPosixFilePermissions(file.toPath(), NOFOLLOW_LINKS).toMutableSet()
        if (executable) permissions.add(OWNER_EXECUTE) else permissions.remove(OWNER_EXECUTE)
        Files.setPosixFilePermissions(file.toPath(), permissions)
    }

    private fun zip(vararg contents: Pair<String, ByteArray>): File {
        val file = folder.newFile("fixture-${UUID.randomUUID()}.zip")
        ZipOutputStream(file.outputStream()).use { output ->
            contents.forEach { (name, bytes) ->
                output.putNextEntry(ZipEntry(name))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return file
    }

    private fun manifest(path: String, bytes: ByteArray = script): JSONObject {
        val root =
            when {
                path.startsWith("terminal/workplace/") -> "terminal/workplace"
                else -> path.substringBefore('/')
            }
        val hash =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            }
        return JSONObject(
            BackupManifest(
                    2,
                    1234,
                    "test",
                    1,
                    listOf(BackupArchiveScope("work", listOf(root))),
                    listOf(BackupArchiveEntry(path, bytes.size.toLong(), hash)),
                )
                .encoded()
                .toString(Charsets.UTF_8),
        )
    }

    @Test
    fun executableAndNonExecutableScriptsRoundTripThroughCurrentArchive() {
        requirePosix()
        for (root in listOf("workplace", "terminal/workplace")) {
            val scripts =
                listOf(true, false).map { executable ->
                    val source =
                        folder.newFile("script-${UUID.randomUUID()}.sh").apply {
                            writeBytes(script)
                        }
                    setExecute(source, executable)
                    "$root/project/$executable.sh" to source
                }
            val archive = folder.newFile("current-${UUID.randomUUID()}.zip")
            val written =
                archive.outputStream().use { output ->
                    BackupArchive.write(
                        output,
                        scripts.map { (path, file) -> BackupArchiveSource(path, file = file) },
                        BackupArchiveMetadata(
                            1234,
                            "test",
                            1,
                            listOf(BackupArchiveScope("work", listOf(root))),
                        ),
                    )
                }
            val target = stage()
            val preview = BackupArchive.inspectAndExtract(archive, target)
            for ((path, source) in scripts) {
                val expected = ownerExecute(source)
                assertEquals(expected, written.files.single { it.path == path }.ownerExecutable)
                assertEquals(
                    expected,
                    preview.manifest.files.single { it.path == path }.ownerExecutable,
                )
                assertEquals(expected, ownerExecute(File(target, path)))
                assertArrayEquals(script, File(target, path).readBytes())
            }
        }
    }

    @Test
    fun legacyV1WithoutExecuteMetadataKeepsNewFileDefaults() {
        requirePosix()
        val defaultFile = folder.newFile("default-mode")
        val path = "terminal/workplace/project/run.sh"
        val archive =
            zip(
                "conversations-v3.json" to "{}".toByteArray(),
                "experience.json" to "{}".toByteArray(),
                path to script,
            )
        val target = stage()
        val preview = BackupArchive.inspectAndExtract(archive, target)
        assertTrue(preview.legacy)
        assertEquals(1, preview.manifest.version)
        assertNull(preview.manifest.files.single { it.path == path }.ownerExecutable)
        assertEquals(ownerExecute(defaultFile), ownerExecute(File(target, path)))
        assertArrayEquals(script, File(target, path).readBytes())
    }

    @Test
    fun legacyV2MissingOptionalFieldKeepsNewFileDefaults() {
        requirePosix()
        val path = "workplace/project/run.sh"
        val value = manifest(path)
        assertFalse(value.getJSONArray("files").getJSONObject(0).has("ownerExecutable"))
        val archive =
            zip(path to script, BackupManifest.FILE_NAME to value.toString().toByteArray())
        val target = stage()
        val preview = BackupArchive.inspectAndExtract(archive, target)
        assertFalse(preview.legacy)
        assertNull(preview.manifest.files.single().ownerExecutable)
        val defaultFile = folder.newFile("v2-default-mode")
        assertEquals(ownerExecute(defaultFile), ownerExecute(File(target, path)))
    }

    @Test
    fun nullStringAndNumericExecutableMetadataAreRejectedBeforeExtraction() {
        for (invalid in listOf(JSONObject.NULL, "true", "false", 0, 1)) {
            val path = "workplace/project/run.sh"
            val value = manifest(path)
            value.getJSONArray("files").getJSONObject(0).put("ownerExecutable", invalid)
            val archive =
                zip(path to script, BackupManifest.FILE_NAME to value.toString().toByteArray())
            val target = stage()
            assertThrows(Exception::class.java) { BackupArchive.inspectAndExtract(archive, target) }
            assertFalse(target.exists())
        }
    }

    @Test
    fun executeMetadataCannotTargetAttachmentsConfigOrWorkspaceObjectStore() {
        for (path in
            listOf(
                "attachments/run.sh",
                "sessions/run.sh",
                "harness/workspaces/objects/run.sh",
                "conversations-v3.json",
            )) {
            for (executable in listOf(true, false)) {
                val bytes = if (path.endsWith(".json")) "{}".toByteArray() else script
                val value = manifest(path, bytes)
                // Use an otherwise valid scope, so the permission allowlist is the rejection.
                if (path.startsWith("harness/"))
                    value
                        .getJSONArray("scopes")
                        .getJSONObject(0)
                        .put("roots", org.json.JSONArray().put("harness/workspaces"))
                value.getJSONArray("files").getJSONObject(0).put("ownerExecutable", executable)
                val archive =
                    zip(path to bytes, BackupManifest.FILE_NAME to value.toString().toByteArray())
                val target = stage()
                assertThrows(Exception::class.java) {
                    BackupArchive.inspectAndExtract(archive, target)
                }
                assertFalse(target.exists())
            }
        }
    }

    @Test
    fun executableFieldDoesNotBypassPayloadShaValidation() {
        val path = "workplace/project/run.sh"
        val value = manifest(path)
        value
            .getJSONArray("files")
            .getJSONObject(0)
            .put("ownerExecutable", true)
            .put("sha256", "0".repeat(64))
        val archive =
            zip(path to script, BackupManifest.FILE_NAME to value.toString().toByteArray())
        val target = stage()
        assertThrows(Exception::class.java) { BackupArchive.inspectAndExtract(archive, target) }
        assertFalse(target.exists())
    }
}
