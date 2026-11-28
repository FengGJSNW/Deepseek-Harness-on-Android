package dev.deepseek.mobile

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class ChatMaintenanceGateTest {
    @Test
    fun aDrainedPermitRejectsNewWorkUntilExplicitResume() {
        val gate = ChatMaintenanceGate()
        val pause = gate.pause()
        assertTrue(gate.isPaused)
        assertThrows(ChatMaintenanceBusyException::class.java) {
            gate.operation { fail("admitted") }
        }
        assertThrows(ChatMaintenanceBusyException::class.java) { gate.checkAccess() }
        assertEquals("snapshot", pause.controlled { gate.operation { "snapshot" } })
        pause.resume(false)
        assertEquals(1L, gate.epoch)
        assertEquals("running", gate.operation { "running" })
        assertThrows(IllegalStateException::class.java) { pause.controlled {} }
    }

    @Test
    fun cancellationDrainsNestedCleanupWithoutLosingAnAlreadyCommittedReceipt() {
        val gate = ChatMaintenanceGate()
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val cleaned = AtomicBoolean()
        val nestedCancelled = AtomicBoolean()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result =
                executor.submit<String> {
                    gate.operation(cancel = { cancelled.countDown() }) {
                        entered.countDown()
                        check(cancelled.await(2, TimeUnit.SECONDS))
                        try {
                            // Simulates a send committed immediately before maintenance
                            // cancellation.
                            "committed-message-id"
                        } finally {
                            gate.operation(cancel = { nestedCancelled.set(true) }) {
                                cleaned.set(true)
                            }
                        }
                    }
                }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val pause = gate.pause(2_000)
            assertTrue(cleaned.get())
            assertTrue(nestedCancelled.get())
            assertEquals("committed-message-id", result.get(2, TimeUnit.SECONDS))
            pause.resume(false)
        } finally {
            cancelled.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun aTimeoutNeverGrantsSnapshotAccessAndReopensAdmission() {
        val gate = ChatMaintenanceGate()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val pending = executor.submit {
                gate.operation {
                    entered.countDown()
                    check(release.await(2, TimeUnit.SECONDS))
                }
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { gate.pause(1) }
            assertFalse(gate.isPaused)
            assertEquals(0L, gate.epoch)
            assertEquals(7, gate.operation { 7 })
            release.countDown()
            pending.get(2, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun failedResumeCallbacksLeaveTheBarrierClosedUntilRetried() {
        val gate = ChatMaintenanceGate()
        val callback = gate.onResume {
            assertTrue(it)
            assertTrue(gate.isPaused)
            gate.operation { throw IllegalStateException("refresh failed") }
        }
        val pause = gate.pause()
        assertThrows(IllegalStateException::class.java) { pause.resume(true) }
        assertTrue(gate.isPaused)
        assertEquals(0L, gate.epoch)
        callback.close()
        pause.resume(true)
        assertEquals(1L, gate.epoch)
    }

    @Test
    fun aFailedStopDoesNotGrantAPermitOrLeaveAdmissionClosed() {
        val gate = ChatMaintenanceGate()
        assertThrows(IllegalArgumentException::class.java) {
            gate.pause { throw IllegalArgumentException("stop failed") }
        }
        assertFalse(gate.isPaused)
        assertEquals(0L, gate.epoch)
        assertEquals("active", gate.operation { "active" })
    }

    @Test
    fun maintenanceCannotWaitForItsOwnOperationOrStealAnotherPermit() {
        val gate = ChatMaintenanceGate()
        gate.operation {
            assertThrows(IllegalStateException::class.java) { gate.pause() }
        }
        val pause = gate.pause()
        assertThrows(IllegalStateException::class.java) { gate.pause() }
        assertTrue(gate.isPaused)
        pause.resume(false)
    }
}
