package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal class ChatMaintenanceBusyException(message: String = "聊天数据正在备份或恢复，请稍后重试") :
    IllegalStateException(message)

/** Only maintenance-initiated cancellation; caller/page cancellation keeps its original type. */
internal class ChatMaintenanceInterruptedException(cause: Throwable? = null) :
    CancellationException("Chat 请求因维护而中断") {
    init {
        if (cause != null) initCause(cause)
    }
}

/** A process-local drain barrier. It does not freeze remote servers or Android preferences. */
internal class ChatMaintenanceGate {
    private val monitor = Object()
    private val depth = ThreadLocal.withInitial { 0 }
    private val controller = ThreadLocal.withInitial { false }
    private val operations = linkedMapOf<Any, (() -> Unit)?>()
    private val listeners = linkedMapOf<Any, (Boolean) -> Unit>()
    private val openedListeners = linkedMapOf<Any, (Long) -> Unit>()
    private var owner: Any? = null
    private var drained = false
    @Volatile
    var epoch: Long = 0
        private set

    @Volatile
    var openedRevision: Long = 0
        private set

    val isPaused: Boolean
        get() = synchronized(monitor) { owner != null }

    /** Nested work may finish/clean up while draining. New top-level work fails immediately. */
    fun <T> operation(cancel: (() -> Unit)? = null, block: () -> T): T {
        if (controller.get() || depth.get() > 0 && cancel == null) return block()
        val key = Any()
        val cancelNow =
            synchronized(monitor) {
                if (owner != null && depth.get() == 0) throw ChatMaintenanceBusyException()
                operations[key] = cancel
                depth.set(depth.get() + 1)
                owner != null
            }
        try {
            if (cancelNow) cancel?.invoke()
            return block()
        } finally {
            synchronized(monitor) {
                operations.remove(key)
                depth.set(depth.get() - 1)
                monitor.notifyAll()
            }
        }
    }

    /** Cross-thread/suspending activity. It never grants thread-local database access. */
    fun activity(cancel: (() -> Unit)? = null): AutoCloseable {
        val key = Any()
        synchronized(monitor) {
            if (owner != null) throw ChatMaintenanceBusyException()
            operations[key] = cancel
        }
        return AutoCloseable {
            synchronized(monitor) {
                operations.remove(key)
                monitor.notifyAll()
            }
        }
    }

    /** Used by long-running work, not by cancellation cleanup or committed-result delivery. */
    fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Chat 请求已中断")
        if (isPaused) throw ChatMaintenanceInterruptedException()
    }

    /** Guards raw SQLite access; callers retaining a cursor must also hold the store monitor. */
    fun checkAccess() {
        if (!controller.get() && depth.get() == 0 && isPaused) throw ChatMaintenanceBusyException()
    }

    /**
     * Runs before reopening admission. An exception leaves maintenance paused for explicit retry.
     */
    fun onResume(listener: (restored: Boolean) -> Unit): AutoCloseable {
        val key = Any()
        synchronized(monitor) { listeners[key] = listener }
        return AutoCloseable { synchronized(monitor) { listeners.remove(key) } }
    }

    /** Post-admission observer; exceptions cannot undo an already committed reopening. */
    fun onOpened(listener: (Long) -> Unit): AutoCloseable {
        val key = Any()
        synchronized(monitor) { openedListeners[key] = listener }
        return AutoCloseable { synchronized(monitor) { openedListeners.remove(key) } }
    }

    private data class Opening(val revision: Long, val callbacks: List<(Long) -> Unit>)

    private fun reopen(key: Any, advanceEpoch: Boolean): Opening? =
        synchronized(monitor) {
            if (owner !== key) return@synchronized null
            if (advanceEpoch) epoch++
            owner = null
            drained = false
            openedRevision++
            Opening(openedRevision, openedListeners.values.toList())
        }

    private fun notifyOpened(opening: Opening?) {
        if (opening == null) return
        opening.callbacks.forEach { callback -> runCatching { callback(opening.revision) } }
    }

    /**
     * Atomically close admission only when idle. Validation runs under the claimed permit; neither
     * rejection nor acceptance invokes operation cancellation callbacks. Busy is immediate.
     */
    fun pauseIfIdle(timeoutMs: Long = 10_000, validate: () -> Unit = {}): Pause {
        require(timeoutMs in 1..60_000)
        if (Thread.currentThread().isInterrupted) throw CancellationException("Chat 导出已中断")
        check(depth.get() == 0 && !controller.get()) { "不能在 Chat 操作内取得导出许可" }
        val key = Any()
        synchronized(monitor) {
            if (owner != null) throw ChatMaintenanceBusyException()
            if (operations.isNotEmpty()) throw ChatMaintenanceBusyException("聊天任务正在进行，请完成后再导出")
            owner = key
            drained = true
        }
        val pause = Pause(key)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            pause.controlled(validate)
            if (Thread.currentThread().isInterrupted) throw CancellationException("Chat 导出已中断")
            check(System.nanoTime() <= deadline) { "Chat 导出状态检查超时，未取得许可" }
            return pause
        } catch (failure: Throwable) {
            // Export cancelled no work. Do not restart polling (and thereby cancel a new request)
            // merely because validation was busy or failed after this short admission claim.
            synchronized(monitor) {
                if (owner === key) {
                    owner = null
                    drained = false
                }
            }
            throw failure
        }
    }

    /** timeoutMs bounds draining after cooperative stop/cancel callbacks, not those callbacks. */
    fun pause(timeoutMs: Long = 10_000, stop: () -> Unit = {}): Pause {
        require(timeoutMs in 1..60_000)
        if (Thread.currentThread().isInterrupted) throw CancellationException("Chat 维护已中断")
        check(depth.get() == 0 && !controller.get()) { "不能在 Chat 操作内等待维护" }
        val key = Any()
        val cancellations =
            synchronized(monitor) {
                check(owner == null) { "Chat 已在维护" }
                owner = key
                drained = false
                operations.values.filterNotNull().toList()
            }
        try {
            stop()
            cancellations.forEach { runCatching(it) }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            synchronized(monitor) {
                while (operations.isNotEmpty()) {
                    val remaining = deadline - System.nanoTime()
                    check(remaining > 0) { "Chat 暂停超时，未取得一致性快照" }
                    TimeUnit.NANOSECONDS.timedWait(monitor, remaining)
                }
                drained = true
            }
            return Pause(key)
        } catch (failure: Throwable) {
            notifyOpened(reopen(key, advanceEpoch = false))
            if (failure is InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Chat 维护等待已中断").apply { initCause(failure) }
            }
            throw failure
        }
    }

    inner class Pause internal constructor(private val key: Any) {
        /** Never expose this permit to plugins or UI requests. */
        @Synchronized
        fun <T> controlled(block: () -> T): T {
            synchronized(monitor) { check(owner === key && drained) { "维护令牌已失效" } }
            check(!controller.get()) { "维护操作不能重入" }
            controller.set(true)
            try {
                return block()
            } finally {
                controller.set(false)
            }
        }

        fun resume(restored: Boolean) {
            val opening = controlled {
                val callbacks = synchronized(monitor) { listeners.values.toList() }
                callbacks.forEach { it(restored) }
                synchronized(monitor) { check(owner === key && operations.isEmpty()) }
                checkNotNull(reopen(key, advanceEpoch = true))
            }
            // No controller privilege or monitor is held while callers schedule their refresh.
            notifyOpened(opening)
        }
    }

    companion object {
        val shared = ChatMaintenanceGate()
    }
}
