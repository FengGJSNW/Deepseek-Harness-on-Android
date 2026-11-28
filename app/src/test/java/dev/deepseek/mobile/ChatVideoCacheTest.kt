package dev.deepseek.mobile

import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatVideoCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val small =
        ChatVideoPolicy(maxInputBytes = 16, maxCacheBytes = 32, cacheTtlMillis = 1000)

    @Test
    fun oversizedAndIncompleteSourcesNeverBecomeUsableCacheEntries() {
        val directory = temp.newFolder()
        val cache = ChatVideoCache(directory, small)
        var closed = false
        val input =
            object : ByteArrayInputStream(ByteArray(17)) {
                override fun close() {
                    closed = true
                    super.close()
                }
            }
        assertEquals(
            "skipped_too_large",
            assertThrows(ChatVideoException::class.java) {
                    cache.importVideo(ChatTurnRequest(), input)
                }
                .status,
        )
        assertTrue(closed)
        assertEquals(0, directory.listFiles()!!.size)
        assertThrows(ChatVideoException::class.java) {
            cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(3)), 4)
        }
        assertEquals(0, directory.listFiles()!!.size)
    }

    @Test
    fun cancellationDuringCopyPropagatesAndRemovesPartialVideo() {
        val directory = temp.newFolder()
        val cache = ChatVideoCache(directory, small)
        val turn = ChatTurnRequest()
        val input =
            object : ByteArrayInputStream(ByteArray(8)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    val count = super.read(bytes, offset, length)
                    turn.cancel()
                    return count
                }
            }
        assertThrows(CancellationException::class.java) { cache.importVideo(turn, input) }
        assertEquals(0, directory.listFiles()!!.size)
    }

    @Test
    fun leasedVideoSurvivesPressureAndExpiresAfterRelease() {
        var clock = 10_000L
        val directory = temp.newFolder()
        val cache = ChatVideoCache(directory, small) { clock }
        fun add() = cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(16)))
        val first = add()
        val lease = cache.acquire(first.id)
        clock += 1
        val second = add()
        clock += 1
        val third = add()
        assertNotNull(cache.metadata(first.id))
        assertNull(cache.metadata(second.id))
        assertNotNull(cache.metadata(third.id))
        assertTrue(directory.listFiles()!!.sumOf { it.length() } <= 32)
        clock += 1001
        cache.prune()
        assertTrue(first.file.isFile)
        assertFalse(third.file.exists())
        lease.close()
        lease.close()
        assertNull(cache.metadata(first.id))
    }

    @Test
    fun busyCacheDoesNotEvictActiveVideoOrLeavePartialFile() {
        val directory = temp.newFolder()
        val cache = ChatVideoCache(directory, small.copy(maxCacheBytes = 16))
        val first = cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(16)))
        cache.acquire(first.id).use {
            assertEquals(
                "cache_busy",
                assertThrows(ChatVideoException::class.java) {
                        cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(1)))
                    }
                    .status,
            )
            assertEquals(1, directory.listFiles()!!.size)
            assertArrayEquals(ByteArray(16), cache.readBytes(ChatTurnRequest(), first.id))
        }
    }

    @Test
    fun playbackHandoffSurvivesTtlAndPressureButExpiresByMonotonicTime() {
        var clock = 10_000L
        var uptime = 0L
        val directory = temp.newFolder()
        val cache =
            ChatVideoCache(directory, small.copy(maxCacheBytes = 16), uptimeNanos = { uptime }) {
                clock
            }
        val entry = cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(16)))
        clock += 999
        val file = cache.borrowForPlayback(entry.id)
        clock += 500_000
        uptime = TimeUnit.SECONDS.toNanos(119)
        cache.prune()
        assertTrue(file.isFile)
        cache.acquire(entry.id).use { assertEquals(file, it.entry.file) }
        assertTrue(file.isFile)
        assertEquals(
            "cache_busy",
            assertThrows(ChatVideoException::class.java) {
                    cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(1)))
                }
                .status,
        )
        assertEquals(16L, directory.listFiles()!!.sumOf { it.length() })
        // A wall-clock correction must neither end nor prolong the bounded playback handoff.
        clock = 1
        cache.prune()
        assertTrue(file.isFile)
        uptime = TimeUnit.MINUTES.toNanos(2)
        cache.prune()
        assertFalse(file.exists())
        assertNull(cache.metadata(entry.id))
    }

    @Test
    fun playbackImportProtectsCommittedFileAndCancellationStillCleansIt() {
        var uptime = 0L
        var timeReads = 0
        val turn = ChatTurnRequest()
        val directory = temp.newFolder()
        val cache =
            ChatVideoCache(directory, small.copy(maxCacheBytes = 16), uptimeNanos = { uptime }) {
                // Cancel just as the partial file is being committed, after the copy has finished.
                if (++timeReads == 2) turn.cancel()
                10_000L
            }
        assertThrows(CancellationException::class.java) {
            cache.importVideo(turn, ByteArrayInputStream(ByteArray(16)), forPlayback = true)
        }
        assertTrue(directory.listFiles()!!.isEmpty())
        val entry =
            cache.importVideo(
                ChatTurnRequest(),
                ByteArrayInputStream(ByteArray(16)),
                forPlayback = true,
            )
        assertTrue(entry.file.isFile)
        assertThrows(ChatVideoException::class.java) {
            cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(1)))
        }
        assertEquals(16L, directory.listFiles()!!.sumOf { it.length() })
        uptime = TimeUnit.MINUTES.toNanos(2)
        cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(1)))
        assertFalse(entry.file.exists())
        assertEquals(1L, directory.listFiles()!!.sumOf { it.length() })
    }

    @Test
    fun startupCleansOnlyOwnedAbandonedFilesAndRejectsPaths() {
        val directory = temp.newFolder()
        val abandoned = File(directory, "00000000000000000000000000000000.part")
        abandoned.writeText("incomplete")
        val unrelated = File(directory, "keep.txt").apply { writeText("keep") }
        val cache = ChatVideoCache(directory, small)
        assertFalse(abandoned.exists())
        assertTrue(unrelated.exists())
        assertNull(cache.metadata("../keep.txt"))
        assertEquals(
            "expired",
            assertThrows(ChatVideoException::class.java) {
                    cache.acquire("../keep.txt")
                }
                .status,
        )
    }

    @Test
    fun slowImportDoesNotBlockMetadataAndSecondImportDoesNotQueue() {
        val directory = temp.newFolder()
        val cache = ChatVideoCache(directory, small)
        val existing = cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(8)))
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val turn = ChatTurnRequest()
        val executor = Executors.newSingleThreadExecutor()
        val input =
            object : ByteArrayInputStream(ByteArray(8)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    started.countDown()
                    check(resume.await(3, TimeUnit.SECONDS))
                    return super.read(bytes, offset, length)
                }
            }
        try {
            val copying =
                executor.submit<Throwable?> {
                    runCatching { cache.importVideo(turn, input) }.exceptionOrNull()
                }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertNotNull(cache.metadata(existing.id))
            assertEquals(
                "cache_busy",
                assertThrows(ChatVideoException::class.java) {
                        cache.importVideo(ChatTurnRequest(), ByteArrayInputStream(ByteArray(1)))
                    }
                    .status,
            )
            turn.cancel()
            resume.countDown()
            assertTrue(copying.get(2, TimeUnit.SECONDS) is CancellationException)
            assertEquals(listOf(existing.file), directory.listFiles()!!.toList())
        } finally {
            turn.cancel()
            resume.countDown()
            executor.shutdownNow()
        }
    }
}
