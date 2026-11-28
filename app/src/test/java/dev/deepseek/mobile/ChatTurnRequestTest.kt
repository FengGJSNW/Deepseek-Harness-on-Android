package dev.deepseek.mobile

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ChatTurnRequestTest {
    private class Connection : HttpURLConnection(URL("https://example.invalid")) {
        val disconnected = CountDownLatch(1)

        override fun connect() {}

        override fun usingProxy() = false

        override fun disconnect() = disconnected.countDown()
    }

    @Test
    fun cancellationDisconnectsTheActiveTransportAndBlocksFurtherCalls() {
        val turn = ChatTurnRequest()
        val connection = Connection()
        val started = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result =
                executor.submit<Throwable?> {
                    runCatching {
                        turn.use(connection) {
                            started.countDown()
                            check(connection.disconnected.await(5, TimeUnit.SECONDS))
                        }
                    }
                        .exceptionOrNull()
                }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            turn.cancel()
            assertTrue(result.get(5, TimeUnit.SECONDS) is CancellationException)
            assertThrows(CancellationException::class.java) {
                turn.use(Connection()) {
                    fail("A cancelled turn started a second provider request")
                }
            }
            assertThrows(CancellationException::class.java) { turn.pause(30_000) }
            assertEquals("retry", ChatTurnRequest().use(Connection()) { "retry" })
        } finally {
            turn.cancel()
            executor.shutdownNow()
        }
    }
}
