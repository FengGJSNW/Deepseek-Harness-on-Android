package dev.deepseek.mobile

/**
 * Native Chat's drained database window. The caller owns copying/installing/rolling back files.
 * This is deliberately not an archive implementation and does not freeze other application data.
 */
internal class ChatMaintenanceSession
internal constructor(
    private val pause: ChatMaintenanceGate.Pause,
    private val store: ChatDatabase,
    private val afterReload: (Boolean) -> Unit,
    private val resumeTransport: () -> Unit,
    private val prepareSnapshot: () -> Unit = {},
    private val restoreAllowed: Boolean = true,
) : AutoCloseable {
    private var closedDatabase = false
    private var restored = false
    private var finished = false

    @Synchronized
    fun checkpoint() {
        check(!finished && !closedDatabase)
        pause.controlled {
            prepareSnapshot()
            store.checkpointForMaintenance()
        }
    }

    /** No caller may replace database/attachment files until this returns successfully. */
    @Synchronized
    fun closeDatabase() {
        check(!finished && !closedDatabase)
        pause.controlled {
            prepareSnapshot()
            store.closeForMaintenance()
        }
        closedDatabase = true
    }

    /**
     * Remains paused. On installation failure, restore the original files and call reload(false). A
     * failed reload leaves the database closed; neither close() nor finally silently resumes it.
     */
    @Synchronized
    fun reload(restored: Boolean) {
        check(restoreAllowed || !restored) { "导出许可只允许重开原数据库，不能用于恢复数据" }
        check(!finished && closedDatabase)
        pause.controlled {
            store.reopenForMaintenance(restored)
            try {
                afterReload(restored)
            } catch (failure: Throwable) {
                try {
                    store.abortReopenForMaintenance()
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }
        this.restored = restored
        closedDatabase = false
    }

    @Synchronized
    fun resume() {
        check(!finished && !closedDatabase) { "请先回滚或重载 Chat 数据库，再恢复服务" }
        // Client outbox/cache listeners run while admission is still closed. A listener failure
        // retains this session, allowing an explicit retry without using partially refreshed state.
        pause.resume(restored)
        finished = true
        resumeTransport()
    }

    @Synchronized
    override fun close() {
        if (!finished) resume()
    }
}
