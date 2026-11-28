package dev.deepseek.mobile.runtime

import org.junit.Assert.*
import org.junit.Test

class GuestReadBufferTest {
    @Test fun collectsChunksAndEmptyFile() {
        val buffer = GuestReadBuffer(4)
        buffer.append(4, byteArrayOf(1, 2))
        assertFalse(buffer.complete)
        buffer.append(4, byteArrayOf(3, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), buffer.bytes())
        val empty = GuestReadBuffer(4)
        empty.append(0, byteArrayOf())
        assertArrayEquals(byteArrayOf(), empty.bytes())
    }

    @Test fun chunkSizingUsesBoundedRequests() {
        val buffer = GuestReadBuffer(2_000_000)
        assertEquals(192 * 1024, buffer.nextChunkSize)
        buffer.append(400_000, ByteArray(192 * 1024))
        assertEquals(400_000 - 192 * 1024, buffer.nextChunkSize)
        val large = GuestReadBuffer(2_000_000)
        large.append(2_000_000, ByteArray(192 * 1024))
        assertEquals(384 * 1024, large.nextChunkSize)
    }

    @Test fun rejectsInvalidOrChangingLengthsAndTruncation() {
        assertThrows(IllegalArgumentException::class.java) { GuestReadBuffer(4).append(5, byteArrayOf()) }
        assertThrows(IllegalStateException::class.java) { GuestReadBuffer(4).append(4, byteArrayOf()) }
        assertThrows(IllegalStateException::class.java) { GuestReadBuffer(4).append(1, byteArrayOf(1, 2)) }
        val buffer = GuestReadBuffer(4)
        buffer.append(4, byteArrayOf(1))
        assertThrows(IllegalStateException::class.java) { buffer.append(3, byteArrayOf(2)) }
        assertThrows(IllegalStateException::class.java) { buffer.bytes() }
    }
}
