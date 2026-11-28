package dev.deepseek.mobile

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SandboxUsageCacheTest {
    @Test
    fun concurrentReadsShareTheResultAndExplicitRevisionRefreshesIt() = runBlocking {
        val cache = SandboxUsageCache<Long>()
        var reads = 0
        val values =
            (1..12)
                .map {
                    async {
                        cache.get("instance:1") {
                            reads++
                            yield()
                            42L
                        }
                    }
                }
                .awaitAll()
        assertEquals(List(12) { 42L }, values)
        assertEquals(1, reads)
        cache.invalidate("instance:1")
        assertEquals(
            55L,
            cache.get("instance:1") {
                reads++
                55L
            },
        )
        assertEquals(2, reads)
    }

    @Test
    fun manualRefreshIsSharedByDetailAdvancedAndReentry() = runBlocking {
        val cache = SandboxUsageCache<Long>()
        var diskBytes = 10L
        var reads = 0
        suspend fun pageRead(): Long =
            cache.get(cache.request("a", "generation:1")) {
                reads++
                diskBytes
            }
        assertEquals(10L, pageRead())
        diskBytes = 25L
        cache.invalidate("a")
        assertEquals(25L, pageRead()) // Refreshed detail.
        assertEquals(25L, pageRead()) // Advanced page.
        assertEquals(25L, pageRead()) // Return and reopen.
        assertEquals(2, reads)
    }

    @Test
    fun staleScansCannotPublishAfterRefreshGenerationChangeOrDeletion() = runBlocking {
        for (change in listOf("refresh", "generation", "delete")) {
            val cache = SandboxUsageCache<Long>()
            val old = cache.request("a", "1")
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val scan = async {
                cache.get(old) {
                    started.complete(Unit)
                    finish.await()
                    10L
                }
            }
            started.await()
            val newVersion = if (change == "generation") "2" else "1"
            when (change) {
                "refresh" -> cache.invalidate("a")
                "delete" -> cache.retainKeys(emptySet())
            }
            val fresh = cache.request("a", newVersion)
            assertNotSame(old, fresh)
            // A fresh scan need not wait for the obsolete disk read.
            assertEquals(25L, cache.get(fresh) { 25L })
            finish.complete(Unit)
            try {
                scan.await()
                fail("an obsolete scan must not succeed: $change")
            } catch (_: CancellationException) {}
            assertEquals(25L, cache.get(cache.request("a", newVersion)) { error("must be cached") })
            try {
                cache.get(old) { error("stale requests must be rejected before disk IO") }
                fail("a stale request must not be reusable")
            } catch (_: CancellationException) {}
        }
    }

    @Test
    fun cancellingAScanDoesNotCacheEvenAValueReturnedByNonCancellableCleanup() = runBlocking {
        val cache = SandboxUsageCache<Int>()
        val request = cache.request("a")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val scan = async {
            cache.get(request) {
                withContext(NonCancellable) {
                    started.complete(Unit)
                    finish.await()
                    1
                }
            }
        }
        started.await()
        scan.cancel()
        finish.complete(Unit)
        scan.join()
        assertTrue(scan.isCancelled)
        assertEquals(2, cache.get(request) { 2 })
    }

    @Test
    fun refreshingOneInstanceDoesNotReplaceOrBlockAnotherScan() = runBlocking {
        val cache = SandboxUsageCache<Int>()
        val other = cache.request("b")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val scan = async {
            cache.get(other) {
                started.complete(Unit)
                finish.await()
                7
            }
        }
        started.await()
        val revision = cache.revision.value
        cache.invalidate("a")
        assertTrue(cache.revision.value > revision)
        assertSame(other, cache.request("b"))
        assertEquals(3, cache.get("a") { 3 })
        finish.complete(Unit)
        assertEquals(7, scan.await())
    }

    @Test
    fun newVersionsReplaceTheSameSlotAndKeepTheCacheBounded() = runBlocking {
        val cache = SandboxUsageCache<Int>(2)
        val other = cache.request("b")
        for (version in 1..30) {
            assertEquals(version, cache.get(cache.request("a", "$version")) { version })
        }
        assertSame(other, cache.request("b"))
        cache.request("c")
        assertNotSame(other, cache.request("b"))
    }

    @Test
    fun failuresAndCancellationAreNotCachedAndTheCacheHasABound() = runBlocking {
        val cache = SandboxUsageCache<Int>(2)
        try {
            cache.get("cancelled") { throw CancellationException("cancelled read") }
            fail("expected cancellation")
        } catch (_: CancellationException) {}
        try {
            cache.get("failed") { error("provider unavailable") }
            fail("expected failure")
        } catch (_: IllegalStateException) {}
        assertEquals(1, cache.get("cancelled") { 1 })
        assertEquals(2, cache.get("failed") { 2 })
        cache.get("third") { 3 }
        assertEquals(4, cache.get("cancelled") { 4 })
    }
}
