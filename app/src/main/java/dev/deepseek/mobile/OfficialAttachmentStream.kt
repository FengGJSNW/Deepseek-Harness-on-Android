package dev.deepseek.mobile

import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Keep ownership even if cancellation discards the open result while returning from IO. */
internal suspend fun <T> withOfficialAttachmentStream(
    open: () -> InputStream?,
    block: suspend (InputStream) -> T,
): T {
    var stream: InputStream? = null
    var failure: Throwable? = null
    try {
        withContext(Dispatchers.IO) { stream = open() ?: error("附件已无法读取") }
        return block(checkNotNull(stream))
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        val cause = failure
        withContext(NonCancellable + Dispatchers.IO) {
            if (cause == null) stream?.close()
            else {
                try {
                    stream?.close()
                } catch (closeError: Throwable) {
                    cause.addSuppressed(closeError)
                }
            }
        }
    }
}
