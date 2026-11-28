package dev.deepseek.mobile.runtime

import android.app.Application
import dev.deepseek.mobile.PosixAtomicFileShadow
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [PosixAtomicFileShadow::class],
)
class RuntimeArtifactCommitTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun spec(bytes: ByteArray) =
        RuntimeArtifacts.Artifact(
            "image.bin",
            "",
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            },
            bytes.size.toLong(),
        )

    @Test
    fun midCopyCancellationRemovesOnlyTheNewFileAndPreservesTheOldImage() = runBlocking {
        val folder = temporary.newFolder()
        val file = File(folder, "image.bin").apply { writeText("previous verified image") }
        val user = File(folder, "user.txt").apply { writeText("keep me") }
        val bytes = ByteArray(200_000) { 42 }
        val interrupted = launch {
            val owner = currentCoroutineContext()[Job]!!
            val input =
                object : ByteArrayInputStream(bytes) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        val count = super.read(buffer, offset, length)
                        owner.cancel(CancellationException("test interrupt during write"))
                        return count
                    }
                }
            RuntimeArtifacts.copyVerified(file, spec(bytes), input)
            fail("cancelled input cannot commit")
        }
        interrupted.join()
        assertTrue(interrupted.isCancelled)
        assertEquals("previous verified image", file.readText())
        assertEquals("keep me", user.readText())
        assertFalse(File(folder, "image.bin.new").exists())
        RuntimeArtifacts.copyVerified(file, spec(bytes), bytes.inputStream())
        assertArrayEquals(bytes, file.readBytes())
        assertFalse(File(folder, "image.bin.new").exists())
    }

    @Test
    fun failedVerificationKeepsThePreviousImageAndAllowsRetry() = runBlocking {
        val file = temporary.newFile("image.bin").apply { writeText("previous") }
        val bytes = "complete image".toByteArray()
        for (invalid in listOf(bytes.dropLast(1).toByteArray(), ByteArray(bytes.size), bytes + 1)) {
            try {
                RuntimeArtifacts.copyVerified(file, spec(bytes), invalid.inputStream())
                fail("invalid transfer must fail")
            } catch (_: IllegalStateException) {}
            assertEquals("previous", file.readText())
            assertFalse(File(file.path + ".new").exists())
        }
        RuntimeArtifacts.copyVerified(file, spec(bytes), bytes.inputStream())
        assertArrayEquals(bytes, file.readBytes())
    }
}
