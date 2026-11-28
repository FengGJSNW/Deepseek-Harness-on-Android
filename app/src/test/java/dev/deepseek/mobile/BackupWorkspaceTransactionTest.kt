package dev.deepseek.mobile

import android.app.Application
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFileAttributeView
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Synthetic temporary roots only. Source coverage; not executed in R3. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupWorkspaceTransactionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val relative = "workplace/project/run.sh"

    @Test fun executableRoundTripIncludesPrivateCopyAndFinalMove() = roundTrip(true)

    @Test fun nonExecutableRoundTripIncludesPrivateCopyAndFinalMove() = roundTrip(false)

    private fun roundTrip(executable: Boolean) {
        val fixture = fixture(executable)
        val transaction = BackupFileTransaction(fixture.data, fixture.root, {})
        transaction.prepare(mapOf("workplace" to fixture.stage))
        assertEquals(
            executable,
            BackupWorkspaceMode.capture(relative, File(fixture.root, "new/$relative")),
        )
        transaction.swap()
        assertEquals(executable, BackupWorkspaceMode.capture(relative, fixture.live))
        assertEquals("incoming", fixture.live.readText())
        transaction.commit()
        transaction.finishCleanup()
        assertEquals(executable, BackupWorkspaceMode.capture(relative, fixture.live))
    }

    @Test
    fun attributeFailureDiscardsPreparationAndPreservesOriginalDataAndMode() {
        val fixture = fixture(true)
        val transaction =
            BackupFileTransaction(
                fixture.data,
                fixture.root,
                {},
                applyOwnerMode = { _, _, _ -> throw IOException("synthetic attribute failure") },
            )
        expectFailure<IOException> { transaction.prepare(mapOf("workplace" to fixture.stage)) }
        assertFalse(transaction.hasJournal())
        assertFalse(File(fixture.root, "new").exists())
        original(fixture)
    }

    @Test
    fun silentAttributeFailureCannotBeReportedAsSuccessfulPreparation() {
        val fixture = fixture(true)
        val transaction =
            BackupFileTransaction(
                fixture.data,
                fixture.root,
                {},
                applyOwnerMode = { path, file, _ -> BackupWorkspaceMode.apply(path, file, false) },
            )
        expectFailure<IllegalStateException> {
            transaction.prepare(mapOf("workplace" to fixture.stage))
        }
        assertFalse(transaction.hasJournal())
        original(fixture)
    }

    @Test
    fun swapFailureRollsBackOriginalScriptWithOriginalExecuteBit() {
        val fixture = fixture(false)
        val transaction =
            BackupFileTransaction(
                fixture.data,
                fixture.root,
                {},
                afterStep = {
                    if (it == "new:workplace") throw IOException("synthetic swap failure")
                },
            )
        transaction.prepare(mapOf("workplace" to fixture.stage))
        expectFailure<IOException> { transaction.swap() }
        transaction.rollback()
        transaction.finishCleanup()
        original(fixture)
    }

    @Test
    fun cancellationDuringCopyPreservesOriginalModeAndContent() {
        val fixture = fixture(false)
        val transaction = BackupFileTransaction(fixture.data, fixture.root, {})
        var checks = 0
        expectFailure<CancellationException> {
            transaction.prepare(mapOf("workplace" to fixture.stage)) {
                if (++checks >= 4) throw CancellationException("cancel preparation")
            }
        }
        assertFalse(transaction.hasJournal())
        original(fixture)
    }

    private fun fixture(executable: Boolean): Fixture {
        assumeTrue(
            Files.getFileAttributeView(
                temporary.root.toPath(),
                PosixFileAttributeView::class.java,
            ) != null,
        )
        val parent = temporary.newFolder()
        val data = File(parent, "data").apply { mkdir() }
        val stage = File(parent, "stage").apply { mkdir() }
        val live =
            File(data, relative).apply {
                parentFile.mkdirs()
                writeText("original")
            }
        val incoming =
            File(stage, "project/run.sh").apply {
                parentFile.mkdirs()
                writeText("incoming")
            }
        BackupWorkspaceMode.apply(relative, live, true)
        BackupWorkspaceMode.apply(relative, incoming, executable)
        return Fixture(data, File(data, BackupFileTransaction.DIRECTORY), stage, live)
    }

    private fun original(fixture: Fixture) {
        assertEquals("original", fixture.live.readText())
        assertEquals(true, BackupWorkspaceMode.capture(relative, fixture.live))
    }

    private data class Fixture(val data: File, val root: File, val stage: File, val live: File)

    private inline fun <reified T : Throwable> expectFailure(action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            if (failure is T) return
            throw failure
        }
        fail("Expected ${T::class.java.name}")
    }
}
