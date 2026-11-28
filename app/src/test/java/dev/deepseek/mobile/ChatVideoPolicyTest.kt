package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class ChatVideoPolicyTest {
    @Test
    fun samplingUsesFewFramesWithinDurationAndPreservesAspectRatio() {
        val policy = ChatVideoPolicy()
        assertEquals(listOf(0L, 1750L), policy.frameTimes(2000))
        val times = policy.frameTimes(120_000)
        assertEquals(4, times.size)
        assertEquals(0L, times.first())
        assertTrue(times.last() < 120_000)
        assertEquals(480 to 270, policy.frameSize(1920, 1080))
        assertEquals(270 to 480, policy.frameSize(1080, 1920))
        assertEquals(100 to 80, policy.frameSize(100, 80))
    }

    @Test
    fun invalidAndOversizedInputsAreRejectedBeforeDecoding() {
        val policy = ChatVideoPolicy()
        assertEquals(
            "invalid_media",
            assertThrows(ChatVideoException::class.java) {
                    policy.checkInput(0)
                }
                .status,
        )
        assertEquals(
            "skipped_too_large",
            assertThrows(ChatVideoException::class.java) {
                    policy.checkInput(16L * 1024 * 1024 + 1)
                }
                .status,
        )
        assertEquals(
            "skipped_too_long",
            assertThrows(ChatVideoException::class.java) {
                    policy.frameTimes(120_001)
                }
                .status,
        )
        assertThrows(ChatVideoException::class.java) {
            policy.frameSize(Int.MAX_VALUE, Int.MAX_VALUE)
        }
        assertThrows(ChatVideoException::class.java) { policy.frameSize(0, 1080) }
    }

    @Test
    fun compressionSinkChecksBeforeAcceptingExcessBytes() {
        val sink = ChatVideoFrameBuffer(4)
        sink.write(byteArrayOf(1, 2, 3, 4))
        assertThrows(ChatVideoException::class.java) { sink.write(5) }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), sink.toByteArray())
        assertThrows(IllegalArgumentException::class.java) { ChatVideoPolicy(maxFrames = 30) }
        assertThrows(IllegalArgumentException::class.java) {
            ChatVideoPolicy(maxInputBytes = Long.MAX_VALUE)
        }
    }
}
