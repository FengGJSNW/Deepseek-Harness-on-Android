package dev.deepseek.mobile

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ChatTransportTest {
    private class Connection : HttpURLConnection(URL("https://example.invalid")) {
        val disconnected = CountDownLatch(1)

        override fun connect() {}

        override fun usingProxy() = false

        override fun disconnect() = disconnected.countDown()
    }

    @Test
    fun cancelledCallerDisconnectsBlockedReadAndNeverPublishesSuccess() = runBlocking {
        val connection = Connection()
        val started = CountDownLatch(1)
        var published = false
        val job = launch {
            withChatTransport { request ->
                request.use(connection) {
                    started.countDown()
                    check(connection.disconnected.await(5, TimeUnit.SECONDS))
                }
            }
            published = true
        }
        try {
            withContext(Dispatchers.IO) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
            job.cancel()
            withTimeout(2000) { job.join() }
            assertFalse(published)
            assertEquals(0L, connection.disconnected.count)
            assertEquals("retry", withChatTransport { it.use(Connection()) { "retry" } })
        } finally {
            job.cancel()
            connection.disconnect()
            job.join()
        }
    }

    @Test
    fun successAndFailureDoNotLeaveCancellationWatchersRunning() = runBlocking {
        withTimeout(2000) {
            assertEquals(42, withChatTransport { 42 })
            try {
                withChatTransport<Int> { throw IllegalStateException("failure") }
                fail("Expected the original failure")
            } catch (error: IllegalStateException) {
                assertEquals("failure", error.message)
            }
        }
    }
}
