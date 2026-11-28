package dev.deepseek.mobile

import android.app.Application
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Synthetic databases only. Chat's export-admission tests cover the atomic busy decision. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupExporterMaintenanceTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun inFlightTranscriptionOrSendRejectsExportWithoutInvokingCancellation() {
        for (operation in listOf("transcription", "send")) {
            val store = ChatDatabase(directory.newFolder())
            val entered = java.util.concurrent.CountDownLatch(1)
            val finish = java.util.concurrent.CountDownLatch(1)
            val cancellations = java.util.concurrent.atomic.AtomicInteger()
            val workerFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    store.maintenance.operation(cancel = { cancellations.incrementAndGet() }) {
                        entered.countDown()
                        check(finish.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    }
                } catch (failure: Throwable) {
                    workerFailure.set(failure)
                }
            }
            var copied = false
            worker.start()
            try {
                assertTrue(operation, entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    runBlocking {
                        BackupExporter.captureChat(
                            acquire = {
                                ChatMaintenanceSession(
                                    store.maintenance.pauseIfIdle(),
                                    store,
                                    {},
                                    {},
                                )
                            },
                            snapshot = { copied = true },
                        )
                    }
                }
                assertFalse(copied)
                assertEquals(0, cancellations.get())
                assertFalse(store.maintenance.isPaused)
            } finally {
                finish.countDown()
                worker.join(2000)
                store.db.close()
            }
            assertFalse(worker.isAlive)
            assertNull(workerFailure.get())
        }
    }

    @Test
    fun admittedSnapshotRejectsConcurrentWriterUntilOriginalDatabaseReopens() = runBlocking {
        val store = ChatDatabase(directory.newFolder())
        val changed = java.util.concurrent.atomic.AtomicBoolean()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        try {
            BackupExporter.captureChat(
                acquire = {
                    ChatMaintenanceSession(store.maintenance.pauseIfIdle(), store, {}, {})
                },
            ) {
                val writer = Thread {
                    try {
                        store.maintenance.operation { changed.set(true) }
                    } catch (busy: Throwable) {
                        failure.set(busy)
                    }
                }
                writer.start()
                writer.join(2000)
                assertFalse(writer.isAlive)
                assertFalse(changed.get())
                assertTrue(failure.get() is ChatMaintenanceBusyException)
            }
            store.maintenance.operation { changed.set(true) }
            assertTrue(changed.get())
        } finally {
            store.db.close()
        }
    }

    @Test
    fun refusedPermissionNeverCopiesOrAcquiresCancellationMaintenance() {
        var copied = false
        var acquisitions = 0
        val busy = IllegalStateException("transcription or send still active")
        val failure =
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    BackupExporter.captureChat(
                        acquire = {
                            acquisitions++
                            throw busy
                        },
                        snapshot = { copied = true },
                    )
                }
            }
        assertSame(busy, failure)
        assertEquals(1, acquisitions)
        assertFalse(copied)
    }

    @Test
    fun successfulSnapshotClosesDatabaseAndReopensOriginalDataBeforeResume() = runBlocking {
        val store = ChatDatabase(directory.newFolder())
        val reloaded = mutableListOf<Boolean>()
        var resumed = 0
        try {
            val identity = store.id
            val result =
                BackupExporter.captureChat(
                    acquire = {
                        ChatMaintenanceSession(
                            store.maintenance.pause(),
                            store,
                            { reloaded += it },
                            { resumed++ },
                        )
                    },
                ) {
                    assertTrue(store.maintenance.isPaused)
                    assertThrows(ChatMaintenanceBusyException::class.java) {
                        store.rows("SELECT * FROM meta")
                    }
                    "snapshot"
                }
            assertEquals("snapshot", result)
            assertEquals(listOf(false), reloaded)
            assertEquals(1, resumed)
            assertFalse(store.maintenance.isPaused)
            assertEquals(identity, store.id)
            assertTrue(store.db.isOpen)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun copyFailureReopensAndResumesWithoutConvertingFailureToSuccess() {
        val store = ChatDatabase(directory.newFolder())
        val failure = IOException("synthetic copy failure")
        var resumed = 0
        try {
            val actual =
                assertThrows(IOException::class.java) {
                    runBlocking {
                        BackupExporter.captureChat(
                            acquire = {
                                ChatMaintenanceSession(
                                    store.maintenance.pause(),
                                    store,
                                    {},
                                    { resumed++ },
                                )
                            },
                            snapshot = { throw failure },
                        )
                    }
                }
            assertSame(failure, actual)
            assertEquals(1, resumed)
            assertFalse(store.maintenance.isPaused)
            assertTrue(store.db.isOpen)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun cancelledCopyStillReopensOriginalDatabaseAndPropagatesCancellation() {
        val store = ChatDatabase(directory.newFolder())
        var resumed = 0
        try {
            assertThrows(CancellationException::class.java) {
                runBlocking {
                    BackupExporter.captureChat(
                        acquire = {
                            ChatMaintenanceSession(
                                store.maintenance.pause(),
                                store,
                                {},
                                { resumed++ },
                            )
                        },
                        snapshot = { throw CancellationException("cancel synthetic snapshot") },
                    )
                }
            }
            assertEquals(1, resumed)
            assertFalse(store.maintenance.isPaused)
            assertTrue(store.db.isOpen)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun closeFailureNeverCopiesOrReopensAdmissionWithUnknownDatabaseState() {
        val store = ChatDatabase(directory.newFolder())
        var copied = false
        var resumed = 0
        val session =
            ChatMaintenanceSession(
                store.maintenance.pause(),
                store,
                {},
                { resumed++ },
                prepareSnapshot = { error("synthetic preference flush failure") },
            )
        try {
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    BackupExporter.captureChat(
                        acquire = { session },
                        snapshot = { copied = true },
                    )
                }
            }
            assertFalse(copied)
            assertEquals(0, resumed)
            assertTrue(store.maintenance.isPaused)
        } finally {
            // This fixture knows failure preceded SQLite close; production must remain gated.
            session.resume()
            store.db.close()
        }
    }

    @Test
    fun reloadFailureNeverResumesOrReturnsSnapshotSuccess() {
        val store = ChatDatabase(directory.newFolder())
        var failReload = true
        var resumed = 0
        val session =
            ChatMaintenanceSession(
                store.maintenance.pause(),
                store,
                { if (failReload) error("synthetic reload failure") },
                { resumed++ },
            )
        try {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { BackupExporter.captureChat({ session }) { "must not be returned" } }
            }
            assertTrue(store.maintenance.isPaused)
            assertEquals(0, resumed)
            // Explicit recovery in this synthetic fixture; production remains gated for recovery.
            failReload = false
            session.reload(restored = false)
            session.resume()
            assertEquals(1, resumed)
        } finally {
            store.db.close()
        }
    }
}
