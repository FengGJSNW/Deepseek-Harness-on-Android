package dev.deepseek.mobile

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermission.*
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** R3 source-only regression coverage; never run against application directories. */
class BackupWorkspaceModeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val path = "workplace/projects/fixture/workspace/run.sh"

    @Test
    fun onlyCanonicalUserWorkspaceDescendantsAcceptModeMetadata() {
        for (value in listOf(path, "terminal/workplace/session_fixture/run.sh")) {
            assertTrue(value, BackupWorkspaceMode.accepts(value))
        }
        for (value in
            listOf(
                "",
                "workplace",
                "terminal/workplace",
                "workplace2/run.sh",
                "/workplace/run.sh",
                "C:/workplace/run.sh",
                "workplace/../keys",
                "workplace/./run.sh",
                "workplace//run.sh",
                "workplace/run.sh/",
                "workplace/dir\\run.sh",
                "workplace/stream:mode",
                "workplace/new\nline",
                "workplace/nul\u0000name",
                "WORKPLACE/run.sh",
                "projects/run.sh",
                "sessions/run.sh",
                "harness/workspaces/objects/abc",
                "role-chat/chat.sqlite3",
                "memory.md",
                "workplace/" + "x".repeat(1024),
            )) {
            assertFalse(value, BackupWorkspaceMode.accepts(value))
        }
    }

    @Test
    fun transferRestoresOnlyOwnerExecuteWithoutCopyingSourceGroupOrOtherPermissions() {
        val source = file("source.sh")
        val target = file("target.sh")
        permissions(source, PosixFilePermission.values().toSet())
        val original = setOf(OWNER_READ, OWNER_WRITE)
        permissions(target, original)
        val captured = BackupWorkspaceMode.capture(path, source)
        assertEquals(true, captured)
        BackupWorkspaceMode.apply(path, target, captured)
        assertEquals(original + OWNER_EXECUTE, permissions(target))
        assertEquals(true, BackupWorkspaceMode.capture(path, target))
    }

    @Test
    fun explicitFalseClearsOnlyOwnerExecuteAndRetainsExistingOtherPermissions() {
        val source = file("source.sh")
        val target = file("target.sh")
        permissions(source, setOf(OWNER_READ, OWNER_WRITE))
        val original = setOf(OWNER_READ, OWNER_WRITE, OWNER_EXECUTE, GROUP_READ, OTHERS_EXECUTE)
        permissions(target, original)
        val captured = BackupWorkspaceMode.capture(path, source)
        assertEquals(false, captured)
        BackupWorkspaceMode.apply(path, target, captured)
        assertEquals(original - OWNER_EXECUTE, permissions(target))
        assertEquals(false, BackupWorkspaceMode.capture(path, target))
    }

    @Test
    fun groupOrOtherExecuteIsNotMistakenForOwnerExecute() {
        val source = file("source.sh")
        permissions(source, setOf(OWNER_READ, OWNER_WRITE, GROUP_EXECUTE, OTHERS_EXECUTE))
        assertEquals(false, BackupWorkspaceMode.capture(path, source))
    }

    @Test
    fun absentLegacyMetadataDoesNotChangeAnyTargetPermissions() {
        val target = file("legacy.sh")
        val original = setOf(OWNER_READ, OWNER_WRITE, OWNER_EXECUTE, GROUP_READ)
        permissions(target, original)
        BackupWorkspaceMode.apply(path, target, null)
        assertEquals(original, permissions(target))
    }

    @Test
    fun nonWorkspaceModeIsRejectedWhileCaptureLeavesItAbsent() {
        val target = temporary.newFile("ordinary.json")
        assertNull(BackupWorkspaceMode.capture("memory.md", target))
        assertThrows(Exception::class.java) {
            BackupWorkspaceMode.apply("memory.md", target, true)
        }
        assertThrows(Exception::class.java) {
            BackupWorkspaceMode.apply("harness/workspaces/objects/blob", target, false)
        }
        BackupWorkspaceMode.apply("memory.md", target, null)
    }

    @Test
    fun symbolicLinkIsRejectedAndItsTargetModeIsUntouched() {
        val source = file("outside.sh")
        val original = setOf(OWNER_READ, OWNER_WRITE)
        permissions(source, original)
        val link = File(temporary.root, "link.sh")
        try {
            Files.createSymbolicLink(link.toPath(), source.toPath())
        } catch (failure: Exception) {
            assumeNoException("Host cannot create test symlinks", failure)
        }
        assertThrows(Exception::class.java) { BackupWorkspaceMode.capture(path, link) }
        assertThrows(Exception::class.java) { BackupWorkspaceMode.apply(path, link, true) }
        assertEquals(original, permissions(source))
    }

    @Test
    fun directoryCannotReceiveFileExecutionMetadata() {
        val directory = temporary.newFolder("directory")
        assertThrows(Exception::class.java) { BackupWorkspaceMode.capture(path, directory) }
        assertThrows(Exception::class.java) { BackupWorkspaceMode.apply(path, directory, true) }
    }

    private fun file(name: String): File =
        temporary.newFile(name).also {
            assumeTrue(
                "Host does not expose POSIX permissions",
                Files.getFileAttributeView(
                    it.toPath(),
                    PosixFileAttributeView::class.java,
                    NOFOLLOW_LINKS,
                ) != null,
            )
        }

    private fun permissions(file: File): Set<PosixFilePermission> =
        Files.getPosixFilePermissions(file.toPath(), NOFOLLOW_LINKS)

    private fun permissions(file: File, value: Set<PosixFilePermission>) {
        Files.setPosixFilePermissions(file.toPath(), value)
    }
}
