package dev.deepseek.mobile.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Only explicit management operations are registered; session/tool Jobs are never cancelled here.
 */
internal class SandboxOperationJobs(private val scope: CoroutineScope) {
    private val lock = Any()
    private val jobs = mutableMapOf<String, Job>()
    private val labels = MutableStateFlow<Map<String, String>>(emptyMap())
    val operations = labels.asStateFlow()
    private val failures = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors = failures.asStateFlow()

    fun launch(id: String, label: String, block: suspend () -> Unit) {
        val job =
            synchronized(lock) {
                if (id in jobs) return
                val next =
                    scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            block()
                            currentCoroutineContext().ensureActive()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            synchronized(lock) {
                                failures.value += id to (error.message ?: "操作失败，可重试")
                            }
                        }
                    }
                jobs[id] = next
                labels.value += id to label
                failures.value -= id
                next.invokeOnCompletion { cause ->
                    synchronized(lock) {
                        if (jobs[id] === next) {
                            if (cause is CancellationException)
                                failures.value += id to "准备已取消，可重试；已保存的数据保留"
                            jobs.remove(id)
                            labels.value -= id
                        }
                    }
                }
                next
            }
        job.start()
    }

    suspend fun preparing(id: String) {
        val owner = currentCoroutineContext()[Job]
        currentCoroutineContext().ensureActive()
        synchronized(lock) { if (jobs[id] === owner) labels.value += id to "启动中" }
    }

    fun cancelPreparation(id: String): Boolean {
        val job =
            synchronized(lock) {
                if (labels.value[id] != "启动中") return false
                val owner = jobs[id]?.takeIf { it.isActive } ?: return false
                labels.value += id to "取消中"
                owner
            }
        job.cancel(CancellationException("用户取消此 Sandbox 的准备"))
        return true
    }
}
