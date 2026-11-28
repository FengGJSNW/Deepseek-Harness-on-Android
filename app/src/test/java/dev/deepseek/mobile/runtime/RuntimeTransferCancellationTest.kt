package dev.deepseek.mobile.runtime

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RuntimeTransferCancellationTest {
    private class Connection : HttpURLConnection(URL("https://example.invalid/image")) {
        val disconnected = AtomicBoolean(false)
        val released = CountDownLatch(1)

        override fun connect() = Unit

        override fun usingProxy() = false

        override fun disconnect() {
            disconnected.set(true)
            released.countDown()
        }
    }

    @Test
    fun cancelClosesBlockedReadAndCannotBeMistakenForDownloadSuccess() = runBlocking {
        val connection = Connection()
        val reading = CompletableDeferred<Unit>()
        val successful = AtomicBoolean(false)
        val job =
            launch(Dispatchers.IO) {
                withRuntimeConnection(connection) {
                    reading.complete(Unit)
                    check(connection.released.await(5, TimeUnit.SECONDS)) { "socket not closed" }
                    throw IOException("socket closed")
                }
                successful.set(true)
            }
        withTimeout(3000) { reading.await() }
        withTimeout(3000) { job.cancelAndJoin() }
        assertTrue(connection.disconnected.get())
        assertTrue(job.isCancelled)
        assertFalse(successful.get())
    }

    @Test
    fun failureAndNormalCompletionBothReleaseOnlyTheirOwnConnection() = runBlocking {
        val unrelated = Connection()
        val ok = Connection()
        assertEquals(42, withRuntimeConnection(ok) { 42 })
        assertTrue(ok.disconnected.get())
        val failed = Connection()
        try {
            withRuntimeConnection(failed) { throw IOException("checksum mismatch") }
            fail("expected failure")
        } catch (expected: IOException) {
            assertEquals("checksum mismatch", expected.message)
        }
        assertTrue(failed.disconnected.get())
        assertFalse(unrelated.disconnected.get())
    }
}
