package dev.deepseek.mobile

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic temporary files only. Source coverage; never run against live application data. */
class BackupFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun boundedCopyNeverWritesTheChunkThatExceedsTheDeclaredLimit() {
        val bytes = ByteArray(32 * 1024 + 7) { 0x7f.toByte() }
        val output = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            BackupFiles.copy(bytes.inputStream(), output, 32L * 1024)
        }
        assertEquals(32 * 1024, output.size())
        assertArrayEquals(bytes.copyOf(32 * 1024), output.toByteArray())
        assertEquals(0L, BackupFiles.copy(ByteArray(0).inputStream(), null, 0).first)
    }

    @Test
    fun cancellationStopsReadingAndPropagatesWithoutClaimingACompleteCopy() {
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        val input = ByteArrayInputStream(bytes)
        val output = ByteArrayOutputStream()
        var checks = 0
        val cancelled = CancellationException("user cancelled")
        val actual =
            assertThrows(CancellationException::class.java) {
                BackupFiles.copy(input, output, bytes.size.toLong()) {
                    if (++checks == 2) throw cancelled
                }
            }
        assertSame(cancelled, actual)
        assertEquals(32 * 1024, output.size())
        assertEquals(bytes.size - output.size(), input.available())
        assertArrayEquals(bytes.copyOf(output.size()), output.toByteArray())
    }

    @Test
    fun textAndBinaryCopiesRetainExactBytesAndKnownSha256() {
        val fixtures =
            listOf(
                "abc".toByteArray(Charsets.UTF_8) to
                    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                ByteArray(65_539) { (it % 256).toByte() } to
                    "32beb7b57583420f652233c9c0b774fbe19e611c9374f26c5b4722e5c940cf05",
            )
        fixtures.forEachIndexed { index, (bytes, expectedHash) ->
            val source = folder.newFile("source-$index").canonicalFile.apply { writeBytes(bytes) }
            val target = File(folder.root.canonicalFile, "copy-$index")
            val result = BackupFiles.copy(source, target, bytes.size.toLong())
            assertEquals(bytes.size.toLong() to expectedHash, result)
            assertArrayEquals(bytes, source.readBytes())
            assertArrayEquals(bytes, target.readBytes())
            assertEquals(
                result,
                bytes.inputStream().use { BackupFiles.copy(it, null, bytes.size.toLong()) },
            )
        }
    }

    @Test
    fun enumerationRejectsFileSymlinksWithoutChangingTheirTargets() {
        val root = folder.newFolder("file-links").canonicalFile
        val target =
            folder.newFile("outside.bin").canonicalFile.apply { writeBytes(byteArrayOf(0, -1, 7)) }
        val link = File(root, "linked.bin").toPath()
        try {
            try {
                Files.createSymbolicLink(link, target.toPath())
            } catch (unavailable: Exception) {
                assumeNoException(
                    "Symbolic links require platform support and permission",
                    unavailable,
                )
            }
            assertThrows(IllegalArgumentException::class.java) { BackupFiles.files(root) }
            assertArrayEquals(byteArrayOf(0, -1, 7), target.readBytes())
        } finally {
            Files.deleteIfExists(link)
        }
    }

    @Test
    fun enumerationRejectsDirectorySymlinksWithoutFollowingOutsideTheRoot() {
        val root = folder.newFolder("directory-links").canonicalFile
        val target = folder.newFolder("outside-directory").canonicalFile
        val sentinel = File(target, "sentinel").apply { writeText("untouched") }
        val link = File(root, "linked-directory").toPath()
        try {
            try {
                Files.createSymbolicLink(link, target.toPath())
            } catch (unavailable: Exception) {
                assumeNoException(
                    "Symbolic links require platform support and permission",
                    unavailable,
                )
            }
            assertThrows(IllegalArgumentException::class.java) { BackupFiles.files(root) }
            assertEquals("untouched", sentinel.readText())
        } finally {
            Files.deleteIfExists(link)
        }
    }

    @Test
    fun enumerationAcceptsTheDepthBoundaryAndRejectsAFileBeyondIt() {
        val root = folder.newFolder("depth").canonicalFile
        var parent = root
        repeat(63) {
            parent = File(parent, "d").apply { check(mkdir()) }
        }
        val atBoundary = File(parent, "safe").apply { writeText("bounded") }
        assertEquals(listOf(atBoundary), BackupFiles.files(root))
        val tooDeep = File(parent, "d").apply { check(mkdir()) }
        File(tooDeep, "outside-limit").writeText("do not traverse")
        assertThrows(IllegalArgumentException::class.java) { BackupFiles.files(root) }
        assertEquals("bounded", atBoundary.readText())
    }
}
