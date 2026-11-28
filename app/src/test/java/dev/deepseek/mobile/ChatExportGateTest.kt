package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class ChatExportGateTest {
    @Test
    fun busyExportDoesNotCancelAnAdmittedTransportOrPublishAReopening() {
        val gate = ChatMaintenanceGate()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancellations = AtomicInteger()
        val opened = AtomicInteger()
        val observer = gate.onOpened { opened.incrementAndGet() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val transport =
                executor.submit<String> {
                    gate.operation(cancel = { cancellations.incrementAndGet() }) {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        "transcript"
                    }
                }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val busy = assertThrows(ChatMaintenanceBusyException::class.java) { gate.pauseIfIdle() }
            assertTrue(busy.message.orEmpty().contains("聊天任务正在进行"))
            assertEquals(0, cancellations.get())
            assertEquals(0, opened.get())
            assertEquals(0L, gate.openedRevision)
            assertEquals(0L, gate.epoch)
            release.countDown()
            assertEquals("transcript", transport.get(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            observer.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun validationFailureDoesNotRestartObserversOrCancelTheNextSend() {
        val gate = ChatMaintenanceGate()
        val opened = AtomicInteger()
        val cancelled = AtomicInteger()
        gate
            .onOpened { opened.incrementAndGet() }
            .use {
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    gate.pauseIfIdle { throw ChatMaintenanceBusyException("pending reply") }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    gate.pauseIfIdle { throw IllegalArgumentException("invalid outbox") }
                }
                assertFalse(gate.isPaused)
                assertEquals(0L, gate.epoch)
                assertEquals(0L, gate.openedRevision)
                assertEquals(0, opened.get())
                assertEquals(
                    "receipt",
                    gate.operation(cancel = { cancelled.incrementAndGet() }) { "receipt" },
                )
                assertEquals(0, cancelled.get())
            }
    }

    @Test
    fun exportClaimAndNewSendAdmissionAreAtomic() {
        val gate = ChatMaintenanceGate()
        val claimed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val ran = AtomicInteger()
        try {
            val export =
                executor.submit<ChatMaintenanceGate.Pause> {
                    gate.pauseIfIdle {
                        claimed.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                }
            assertTrue(claimed.await(5, TimeUnit.SECONDS))
            assertThrows(ChatMaintenanceBusyException::class.java) {
                gate.operation(cancel = { ran.incrementAndGet() }) { ran.incrementAndGet() }
            }
            assertEquals(0, ran.get())
            release.countDown()
            export.get(5, TimeUnit.SECONDS).resume(false)
            assertEquals(1, gate.operation { ran.incrementAndGet() })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun activityLeaseSpansThreadsWithoutGrantingRawDatabaseAccess() {
        val gate = ChatMaintenanceGate()
        val cancelled = AtomicInteger()
        val activity = gate.activity { cancelled.incrementAndGet() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            assertThrows(ChatMaintenanceBusyException::class.java) { gate.pauseIfIdle() }
            assertEquals(0, cancelled.get())
            executor.submit { activity.close() }.get(5, TimeUnit.SECONDS)
            activity.close()
            val pause = gate.pauseIfIdle()
            assertThrows(ChatMaintenanceBusyException::class.java) { gate.checkAccess() }
            pause.resume(false)
        } finally {
            activity.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun openedObserversRunAfterAdmissionWithoutHoldingTheMonitor() {
        val gate = ChatMaintenanceGate()
        val executor = Executors.newSingleThreadExecutor()
        val stage = AtomicInteger()
        var receipt: String? = null
        val before = gate.onResume {
            check(gate.isPaused)
            stage.compareAndSet(0, 1)
        }
        val throwing = gate.onOpened { error("observer failed") }
        val after = gate.onOpened {
            // Another thread proves no monitor/controller privilege is needed for the refresh.
            receipt =
                executor
                    .submit<String> { gate.operation { "refresh-$it" } }
                    .get(5, TimeUnit.SECONDS)
            if (!gate.isPaused) stage.compareAndSet(1, 2)
        }
        try {
            gate.pauseIfIdle().resume(false)
            assertEquals("refresh-1", receipt)
            assertEquals(2, stage.get())
            assertEquals(1L, gate.epoch)
            after.close()
            gate.pauseIfIdle().resume(false)
            assertEquals("refresh-1", receipt)
        } finally {
            before.close()
            throwing.close()
            after.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun failedForcedPauseNotifiesReopeningWithoutAdvancingTheDataEpoch() {
        val gate = ChatMaintenanceGate()
        val revisions = mutableListOf<Long>()
        gate
            .onOpened { revisions += it }
            .use {
                assertThrows(IllegalStateException::class.java) {
                    gate.pause { error("stop failed") }
                }
                assertEquals(listOf(1L), revisions)
                assertEquals(0L, gate.epoch)
                assertFalse(gate.isPaused)
                assertEquals("ready", gate.operation { "ready" })
            }
    }

    @Test
    fun maintenanceAndRealThreadInterruptionKeepDistinctCancellationTypes() {
        val gate = ChatMaintenanceGate()
        val cause = CancellationException("original")
        assertSame(cause, ChatMaintenanceInterruptedException(cause).cause)
        val pause = gate.pauseIfIdle()
        try {
            assertThrows(ChatMaintenanceInterruptedException::class.java) { gate.checkActive() }
            Thread.currentThread().interrupt()
            val real = assertThrows(CancellationException::class.java) { gate.checkActive() }
            assertFalse(real is ChatMaintenanceInterruptedException)
        } finally {
            Thread.interrupted()
            pause.resume(false)
        }
    }
}
