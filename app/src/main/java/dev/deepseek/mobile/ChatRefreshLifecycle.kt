package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns only a subscription, never a new scope, polling job or Android service. */
internal class ChatRefreshLifecycle
internal constructor(
    hostScope: CoroutineScope,
    currentRevision: () -> Long,
    subscribe: ((Long) -> Unit) -> AutoCloseable,
) : AutoCloseable {
    constructor(
        gate: ChatMaintenanceGate,
        hostScope: CoroutineScope,
    ) : this(hostScope, { gate.openedRevision }, gate::onOpened)

    private val monitor = Any()
    private val hostJob =
        requireNotNull(hostScope.coroutineContext[Job]) {
            "Chat refresh requires a lifecycle-owned job"
        }
    private val mutableRevision = MutableStateFlow(currentRevision())
    val resumeRevision: StateFlow<Long> = mutableRevision.asStateFlow()
    private var closed = false
    private var subscription: AutoCloseable? = null
    private var completion: DisposableHandle? = null

    init {
        subscription = subscribe(::opened)
        val handle = hostJob.invokeOnCompletion { close() }
        val dispose =
            synchronized(monitor) {
                if (closed) true
                else {
                    completion = handle
                    false
                }
            }
        if (dispose) handle.dispose()
        // Opening between the first read and subscription must not leave the UI asleep.
        opened(currentRevision())
    }

    private fun opened(revision: Long) {
        synchronized(monitor) {
            // Gate may have snapshotted this callback before close. Do not queue another job.
            if (!closed && hostJob.isActive && revision > mutableRevision.value)
                mutableRevision.value = revision
        }
    }

    override fun close() {
        val release =
            synchronized(monitor) {
                if (closed) return
                closed = true
                (subscription to completion).also {
                    subscription = null
                    completion = null
                }
            }
        // Avoid acquiring Gate's listener lock while holding our callback lock.
        try {
            release.first?.close()
        } finally {
            release.second?.dispose()
        }
    }
}

/** Classifies only cancellation from this operation's registered maintenance callback. */
internal fun <T> chatMaintenanceOperation(
    gate: ChatMaintenanceGate,
    cancel: () -> Unit,
    block: () -> T,
): T {
    val interrupted = AtomicBoolean(false)
    try {
        return gate.operation(
            cancel = {
                interrupted.set(true)
                cancel()
            },
            block = block,
        )
    } catch (error: CancellationException) {
        if (
            !interrupted.get() ||
                Thread.currentThread().isInterrupted ||
                error is ChatMaintenanceInterruptedException
        )
            throw error
        throw ChatMaintenanceInterruptedException(cause = error)
    }
}

/**
 * Only maintenance interruption can be retried; page, host and transport cancellation propagate.
 */
internal suspend fun runChatRefreshPolling(
    refresh: suspend () -> Unit,
    online: () -> Boolean,
    onlineIntervalMs: Long = 650L,
    offlineIntervalMs: Long = 2400L,
    wait: suspend (Long) -> Unit = { delay(it) },
) {
    require(onlineIntervalMs > 0 && offlineIntervalMs > 0)
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            refresh()
        } catch (_: ChatMaintenanceInterruptedException) {
            // A real cancellation may race with maintenance; never revive its cancelled job.
            currentCoroutineContext().ensureActive()
        }
        currentCoroutineContext().ensureActive()
        wait(if (online()) onlineIntervalMs else offlineIntervalMs)
    }
}
