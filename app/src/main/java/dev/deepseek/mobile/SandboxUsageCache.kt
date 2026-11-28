package dev.deepseek.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Page-owned, bounded, on-demand reads. Invalidation never waits for disk IO. */
internal class SandboxUsageCache<T : Any>(private val limit: Int = 16) {
    internal class Request<T : Any>
    internal constructor(
        internal val key: String,
        internal val version: String,
    ) {
        internal val lock = Mutex()
        internal var value: T? = null
    }

    private val guard = Any()
    private val entries = linkedMapOf<String, Request<T>>()
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()

    init {
        require(limit > 0)
    }

    fun request(key: String, version: String = ""): Request<T> =
        synchronized(guard) {
            entries[key]?.takeIf { it.version == version }
                ?: Request<T>(key, version).also {
                    entries.remove(key)
                    if (entries.size >= limit) entries.remove(entries.keys.first())
                    entries[key] = it
                }
        }

    fun invalidate(key: String) {
        synchronized(guard) {
            entries.remove(key)
            mutableRevision.value++
        }
    }

    fun retainKeys(keys: Set<String>) {
        synchronized(guard) {
            if (entries.keys.retainAll(keys)) mutableRevision.value++
        }
    }

    suspend fun get(key: String, read: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        return get(request(key), read)
    }

    suspend fun get(request: Request<T>, read: suspend () -> T): T =
        request.lock.withLock {
            currentCoroutineContext().ensureActive()
            synchronized(guard) {
                    ensureCurrent(request)
                    request.value
                }
                ?.let {
                    return@withLock it
                }
            val result = read()
            currentCoroutineContext().ensureActive()
            synchronized(guard) {
                // A completed old scan cannot fill a refreshed, replaced or deleted instance slot.
                ensureCurrent(request)
                request.value = result
            }
            result
        }

    private fun ensureCurrent(request: Request<T>) {
        if (entries[request.key] !== request)
            throw CancellationException("Storage read invalidated")
    }
}
