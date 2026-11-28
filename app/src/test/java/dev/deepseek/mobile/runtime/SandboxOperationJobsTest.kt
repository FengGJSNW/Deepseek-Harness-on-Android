package dev.deepseek.mobile.runtime

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test

class SandboxOperationJobsTest {
    @Test
    fun cancelTargetsOnlyPreparationAndWaitsForCleanupBeforeRetry() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = SandboxOperationJobs(owner)
        val started = CompletableDeferred<Unit>()
        val cleanup = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val otherStarted = CompletableDeferred<Unit>()
        val otherCancelled = AtomicBoolean(false)
        val complete = AtomicBoolean(false)
        try {
            registry.launch("other", "启动中") {
                otherStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    otherCancelled.set(true)
                }
            }
            registry.launch("target", "启动中") {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleanup.complete(Unit)
                        releaseCleanup.await()
                    }
                }
            }
            withTimeout(3000) {
                started.await()
                otherStarted.await()
            }
            assertTrue(registry.cancelPreparation("target"))
            withTimeout(3000) { cleanup.await() }
            assertEquals("取消中", registry.operations.value["target"])
            assertFalse(registry.cancelPreparation("target"))
            registry.launch("target", "启动中") { complete.set(true) }
            assertFalse(complete.get())
            assertFalse(otherCancelled.get())
            releaseCleanup.complete(Unit)
            withTimeout(3000) { registry.operations.first { "target" !in it } }
            assertTrue(registry.errors.value.getValue("target").contains("取消"))
            registry.launch("target", "启动中") { complete.set(true) }
            withTimeout(3000) { registry.operations.first { "target" !in it } }
            assertTrue(complete.get())
            assertNull(registry.errors.value["target"])
            assertFalse(otherCancelled.get())
        } finally {
            releaseCleanup.complete(Unit)
            owner.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun cancellationWhileQueuedDoesNotEnterWorkOrUnlockAnotherOwner() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = SandboxOperationJobs(owner)
        val lock = Mutex(locked = true)
        val waiting = CompletableDeferred<Unit>()
        val entered = AtomicBoolean(false)
        try {
            registry.launch("target", "启动中") {
                waiting.complete(Unit)
                lock.withLock { entered.set(true) }
            }
            withTimeout(3000) { waiting.await() }
            assertTrue(registry.cancelPreparation("target"))
            withTimeout(3000) { registry.operations.first { it.isEmpty() } }
            assertFalse(entered.get())
            assertTrue(lock.isLocked)
        } finally {
            lock.unlock()
            owner.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun restartIsCancellableOnlyAfterStopAndFailuresCanRetry() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = SandboxOperationJobs(owner)
        val stopped = CompletableDeferred<Unit>()
        try {
            registry.launch("target", "重启中") {
                stopped.await()
                registry.preparing("target")
                awaitCancellation()
            }
            assertFalse(registry.cancelPreparation("target"))
            stopped.complete(Unit)
            withTimeout(3000) { registry.operations.first { it["target"] == "启动中" } }
            assertTrue(registry.cancelPreparation("target"))
            withTimeout(3000) { registry.operations.first { it.isEmpty() } }
            registry.launch("target", "启动中") { error("download failed") }
            withTimeout(3000) { registry.operations.first { it.isEmpty() } }
            assertEquals("download failed", registry.errors.value["target"])
            registry.launch("target", "启动中") {}
            withTimeout(3000) { registry.operations.first { it.isEmpty() } }
            assertNull(registry.errors.value["target"])
        } finally {
            owner.coroutineContext[Job]!!.cancelAndJoin()
        }
    }
}
