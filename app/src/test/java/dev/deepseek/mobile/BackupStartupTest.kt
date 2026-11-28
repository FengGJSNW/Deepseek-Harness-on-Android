package dev.deepseek.mobile

import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Pure state-machine source coverage: never invokes BackupRecovery or touches application data. */
class BackupStartupTest {
    @Test
    fun pendingRecoveryWaitsForDispatchedIoAndCannotOpenDataEarly() = runBlocking {
        val gate = BackupStartupGate()
        val operations = ArrayDeque<() -> Unit>()
        var recovered = 0
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitReady() }
        gate.start(false, { true }, { operations.addLast(it) }, { recovered++ })
        assertEquals(BackupStartupPhase.RESTORING, gate.state.value.phase)
        assertEquals(0, recovered)
        assertFalse(waiter.isCompleted)
        assertThrows(IllegalStateException::class.java) { gate.requireReady() }
        operations.removeFirst().invoke()
        waiter.await()
        gate.requireReady()
        assertEquals(1, recovered)
        assertTrue(gate.ready)
    }

    @Test
    fun noTransactionUsesSynchronousNoOpAndBeginOnlyRunsOnce() {
        val gate = BackupStartupGate()
        var recovered = 0
        val dispatch: (() -> Unit) -> Unit = {
            error("Must not dispatch the absent-transaction path")
        }
        gate.start(false, { false }, dispatch, { recovered++ })
        gate.start(false, { false }, dispatch, { recovered++ })
        gate.start(true, { false }, dispatch, { recovered++ })
        assertTrue(gate.ready)
        assertEquals(1, recovered)
    }

    @Test
    fun failureStaysClosedUntilExplicitRetryAndReleasesTheOriginalWaiter() = runBlocking {
        val gate = BackupStartupGate()
        val operations = ArrayDeque<() -> Unit>()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitReady() }
        gate.start(false, { true }, { operations.addLast(it) }, { throw IOException("disk full") })
        gate.start(false, { true }, { operations.addLast(it) }, {})
        assertEquals(1, operations.size)
        operations.removeFirst().invoke()
        assertEquals(BackupStartupPhase.FAILED, gate.state.value.phase)
        assertFalse(gate.ready)
        assertFalse(waiter.isCompleted)
        assertThrows(IllegalStateException::class.java) { gate.requireReady() }
        gate.start(false, { true }, { operations.addLast(it) }, {})
        assertTrue(operations.isEmpty())
        gate.start(true, { true }, { operations.addLast(it) }, {})
        operations.removeFirst().invoke()
        waiter.await()
        assertTrue(gate.ready)
    }

    @Test
    fun ioDispatchFailureDoesNotLeaveGatePermanentlyRunning() {
        val gate = BackupStartupGate()
        gate.start(false, { true }, { throw IllegalStateException("executor unavailable") }, {})
        assertEquals(BackupStartupPhase.FAILED, gate.state.value.phase)
        gate.start(true, { false }, { error("not needed") }, {})
        assertTrue(gate.ready)
    }

    @Test
    fun cancellationNeverMarksSuccessAndStillPropagatesToTheCaller() {
        val gate = BackupStartupGate()
        val operations = ArrayDeque<() -> Unit>()
        gate.start(
            false,
            { true },
            { operations.addLast(it) },
            { throw CancellationException("cancel") },
        )
        assertThrows(CancellationException::class.java) { operations.removeFirst().invoke() }
        assertEquals(BackupStartupPhase.FAILED, gate.state.value.phase)
        assertFalse(gate.ready)
    }
}
