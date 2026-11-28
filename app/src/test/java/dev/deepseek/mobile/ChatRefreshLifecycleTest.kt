package dev.deepseek.mobile

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import org.junit.Assert.*
import org.junit.Test

class ChatRefreshLifecycleTest {
    private class OpenedEvents {
        var revision = 0L
        private var nextId = 0
        val callbacks = linkedMapOf<Int, (Long) -> Unit>()

        fun subscribe(callback: (Long) -> Unit): AutoCloseable {
            val id = nextId++
            callbacks[id] = callback
            return AutoCloseable { callbacks.remove(id) }
        }

        fun open() {
            revision++
            callbacks.values.toList().forEach { it(revision) }
        }
    }

    @Test
    fun admissionOpeningRestartsIdlePollingWithoutNavigationOrAnotherUiKey() = runBlocking {
        val gate = ChatMaintenanceGate()
        val host = Job()
        val lifecycle = ChatRefreshLifecycle(gate, CoroutineScope(coroutineContext + host))
        val refreshed = Channel<Long>(Channel.UNLIMITED)
        val collecting = launch {
            lifecycle.resumeRevision.collectLatest { revision ->
                runChatRefreshPolling(
                    refresh = { gate.operation { refreshed.trySend(revision).getOrThrow() } },
                    online = { true },
                    wait = { awaitCancellation() },
                )
            }
        }
        try {
            withTimeout(2000) { assertEquals(0L, refreshed.receive()) }
            val pause = gate.pause()
            assertEquals(0L, lifecycle.resumeRevision.value)
            pause.resume(false)
            assertFalse(gate.isPaused)
            withTimeout(2000) { assertEquals(gate.openedRevision, refreshed.receive()) }
            assertTrue(gate.openedRevision > 0)
        } finally {
            collecting.cancelAndJoin()
            lifecycle.close()
            host.cancel()
            refreshed.close()
        }
    }

    @Test
    fun maintenanceInterruptionRetriesButOrdinaryFailuresStillEscape() = runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()
        val failure = IllegalStateException("ordinary refresh failure")
        try {
            runChatRefreshPolling(
                refresh = {
                    calls++
                    if (calls == 1) throw ChatMaintenanceInterruptedException()
                    if (calls == 3) throw failure
                },
                online = { calls >= 2 },
                wait = { waits += it },
            )
            fail("Ordinary failures must propagate")
        } catch (caught: IllegalStateException) {
            assertSame(failure, caught)
        }
        assertEquals(3, calls)
        assertEquals(listOf(2400L, 650L), waits)
    }

    @Test
    fun ordinaryCancellationIsNeitherReclassifiedNorRetried() = runBlocking {
        val original = CancellationException("page left")
        var waits = 0
        var cancellations = 0
        try {
            runChatRefreshPolling(
                refresh = {
                    chatMaintenanceOperation(ChatMaintenanceGate(), { cancellations++ }) {
                        throw original
                    }
                },
                online = { true },
                wait = { waits++ },
            )
            fail("Cancellation must propagate")
        } catch (caught: CancellationException) {
            assertSame(original, caught)
        }
        assertEquals(0, waits)
        assertEquals(0, cancellations)
    }

    @Test
    fun registeredMaintenanceCallbackClassifiesCancellationWithoutChangingOtherOutcomes() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            for (outcome in listOf("cancel", "commit", "failure")) {
                val gate = ChatMaintenanceGate()
                val entered = CountDownLatch(1)
                val cancelled = CountDownLatch(1)
                val original = CancellationException("transport stopped")
                val failure = IllegalStateException("storage failed")
                val operation =
                    executor.submit<Result<String>> {
                        runCatching {
                            chatMaintenanceOperation(gate, { cancelled.countDown() }) {
                                entered.countDown()
                                check(cancelled.await(2, TimeUnit.SECONDS))
                                when (outcome) {
                                    "cancel" -> throw original
                                    "failure" -> throw failure
                                    else -> "committed-receipt"
                                }
                            }
                        }
                    }
                try {
                    assertTrue(entered.await(2, TimeUnit.SECONDS))
                    val pause = gate.pause(2000)
                    try {
                        val result = operation.get(2, TimeUnit.SECONDS)
                        when (outcome) {
                            "cancel" -> {
                                val error = result.exceptionOrNull()
                                assertTrue(error is ChatMaintenanceInterruptedException)
                                assertSame(original, error!!.cause)
                            }
                            "failure" -> assertSame(failure, result.exceptionOrNull())
                            else -> assertEquals("committed-receipt", result.getOrThrow())
                        }
                    } finally {
                        pause.resume(false)
                    }
                } finally {
                    cancelled.countDown()
                    operation.cancel(true)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun realJobCancellationWinsWhenMaintenanceAlsoCancelsTheBlockedOperation() = runBlocking {
        val gate = ChatMaintenanceGate()
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val calls = AtomicInteger()
        val waits = AtomicInteger()
        val polling =
            launch(Dispatchers.Default) {
                runChatRefreshPolling(
                    refresh = {
                        calls.incrementAndGet()
                        chatMaintenanceOperation(gate, { released.countDown() }) {
                            entered.countDown()
                            check(released.await(2, TimeUnit.SECONDS))
                            throw CancellationException("request cancelled")
                        }
                    },
                    online = { true },
                    wait = { waits.incrementAndGet() },
                )
            }
        try {
            withContext(Dispatchers.IO) { assertTrue(entered.await(2, TimeUnit.SECONDS)) }
            polling.cancel()
            val pause = withContext(Dispatchers.IO) { gate.pause(2000) }
            try {
                withTimeout(2000) { polling.join() }
                assertTrue(polling.isCancelled)
                assertEquals(1, calls.get())
                assertEquals(0, waits.get())
            } finally {
                pause.resume(false)
            }
        } finally {
            released.countDown()
            polling.cancelAndJoin()
        }
    }

    @Test
    fun closeAndHostCompletionReleaseSubscriptionsAndIgnoreAlreadySnapshottedCallbacks() {
        val events = OpenedEvents()
        val host = Job()
        val scope = CoroutineScope(host + Dispatchers.Unconfined)
        val old = ChatRefreshLifecycle(scope, { events.revision }, events::subscribe)
        assertEquals(1, events.callbacks.size)
        val lateOldCallback = events.callbacks.values.single()
        old.close()
        old.close()
        assertTrue(events.callbacks.isEmpty())
        events.open()
        lateOldCallback(events.revision)
        assertEquals(0L, old.resumeRevision.value)

        val replacement = ChatRefreshLifecycle(scope, { events.revision }, events::subscribe)
        assertEquals(1L, replacement.resumeRevision.value)
        assertEquals(1, events.callbacks.size)
        val lateNewCallback = events.callbacks.values.single()
        events.open()
        assertEquals(2L, replacement.resumeRevision.value)
        lateNewCallback(1)
        assertEquals(2L, replacement.resumeRevision.value)
        host.cancel()
        assertTrue(events.callbacks.isEmpty())
        lateNewCallback(3)
        assertEquals(2L, replacement.resumeRevision.value)
        replacement.close()
    }

    @Test
    fun openingDuringRegistrationIsObservedWithoutWaitingForAnotherResume() {
        val events = OpenedEvents()
        val host = Job()
        val lifecycle =
            ChatRefreshLifecycle(
                CoroutineScope(host + Dispatchers.Unconfined),
                { events.revision },
            ) { callback ->
                // The opening occurs after the constructor's initial read but before registration.
                events.open()
                events.subscribe(callback)
            }
        try {
            assertEquals(1L, lifecycle.resumeRevision.value)
            assertEquals(1, events.callbacks.size)
        } finally {
            lifecycle.close()
            host.cancel()
        }
        assertTrue(events.callbacks.isEmpty())
    }
}
