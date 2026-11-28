package dev.deepseek.mobile

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class OfficialAttachmentStreamTest {
    @Test
    fun cancellationBeforeOpenReturnsStillClosesTheStreamWithoutStartingUpload() = runBlocking {
        val opened = CompletableDeferred<Unit>()
        val releaseOpen = CountDownLatch(1)
        val closes = AtomicInteger()
        val stream =
            object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
                override fun close() {
                    closes.incrementAndGet()
                }
            }
        var uploaded = false
        val sender = launch {
            withOfficialAttachmentStream(
                open = {
                    opened.complete(Unit)
                    check(releaseOpen.await(5, TimeUnit.SECONDS)) { "Open was not released" }
                    stream
                },
            ) {
                uploaded = true
            }
        }
        try {
            withTimeout(5_000) { opened.await() }
            // Cancel while the provider still owns the opening call. Returning to the
            // original dispatcher must discard the value, but cannot discard ownership.
            sender.cancel()
        } finally {
            releaseOpen.countDown()
        }
        withTimeout(5_000) { sender.join() }
        assertTrue(sender.isCancelled)
        assertFalse(uploaded)
        assertEquals(1, closes.get())
    }

    @Test
    fun successfulUploadReadsTheOriginalBytesAndClosesOnce() = runBlocking {
        val original = byteArrayOf(0, 1, 127, -1)
        var closes = 0
        val stream =
            object : ByteArrayInputStream(original) {
                override fun close() {
                    closes++
                }
            }
        val sent = withOfficialAttachmentStream({ stream }) { it.readBytes() }
        assertArrayEquals(original, sent)
        assertEquals(1, closes)
    }

    @Test
    fun uploadCancellationRemainsTheCauseWhenClosingAlsoFails() = runBlocking {
        val cancelled = CancellationException("Upload cancelled")
        val closeFailure = IOException("Provider close failed")
        var closes = 0
        val stream =
            object : ByteArrayInputStream(byteArrayOf()) {
                override fun close() {
                    closes++
                    throw closeFailure
                }
            }
        val thrown = runCatching {
            withOfficialAttachmentStream({ stream }) { throw cancelled }
        }
            .exceptionOrNull()
        assertSame(cancelled, thrown)
        assertArrayEquals(arrayOf(closeFailure), cancelled.suppressed)
        assertEquals(1, closes)
    }
}
