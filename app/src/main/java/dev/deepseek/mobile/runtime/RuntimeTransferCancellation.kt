package dev.deepseek.mobile.runtime

import java.net.HttpURLConnection
import kotlinx.coroutines.*

/** A watcher belongs to this transfer only; cancellation closes a blocked socket before joining. */
internal suspend fun <T> withRuntimeConnection(
    connection: HttpURLConnection,
    block: suspend () -> T,
): T = coroutineScope {
    val closer =
        launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                connection.disconnect()
            }
        }
    try {
        currentCoroutineContext().ensureActive()
        block().also { currentCoroutineContext().ensureActive() }
    } catch (error: Throwable) {
        // disconnect() may surface as IOException; it must not trigger the proxy retry path.
        currentCoroutineContext().ensureActive()
        throw error
    } finally {
        withContext(NonCancellable) { closer.cancelAndJoin() }
    }
}
