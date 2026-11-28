package dev.deepseek.mobile

import kotlinx.coroutines.*

/** Disconnect blocking HTTP reads when their caller leaves, before releasing its refresh mutex. */
internal suspend fun <T> withChatTransport(block: (ChatTurnRequest) -> T): T =
    withContext(Dispatchers.IO) {
        coroutineScope {
            val request = ChatTurnRequest()
            val cancellation =
                launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        request.cancel()
                    }
                }
            try {
                ensureActive()
                block(request).also { ensureActive() }
            } finally {
                cancellation.cancel()
            }
        }
    }
