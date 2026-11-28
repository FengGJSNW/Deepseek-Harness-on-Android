package dev.deepseek.mobile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.deepseek.mobile.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Only metadata and request identities: no actual instances are created, imported or deleted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SandboxStorageRevisionTest {
    private fun cache() = SandboxStorageCache(ApplicationProvider.getApplicationContext())

    private fun record(id: String) =
        SandboxRecord(
            id = id,
            name = id,
            base = RuntimeKind.LIGHT,
            owner = SandboxOwner.GLOBAL,
            ownerId = "",
            createdAt = 1L,
        )

    @Test
    fun manualRefreshSharesRequestAcrossPagesAndDoesNotInvalidateOtherInstances() {
        val cache = cache()
        val a = record("a")
        val b = record("b")
        cache.updateInstances(listOf(a, b), emptySet(), 0)
        val before = cache.instanceRequest(a, null)
        val other = cache.instanceRequest(b, null)
        cache.refreshInstance(a.id)
        val detail = cache.instanceRequest(a, null)
        assertNotSame(before, detail)
        assertSame(detail, cache.instanceRequest(a, null)) // Advanced and reentry share this.
        assertSame(other, cache.instanceRequest(b, null))
    }

    @Test
    fun operationCompletionIncludingFailureOrCancelAndImportInvalidateOldSizes() {
        val cache = cache()
        val a = record("a")
        val records = listOf(a)
        cache.updateInstances(records, emptySet(), 0)
        // End states may have identical RuntimeInfo, including a cancelled or failed preparation.
        repeat(3) {
            val before = cache.instanceRequest(a, null)
            cache.updateInstances(records, setOf(a.id), 0)
            val during = cache.instanceRequest(a, null)
            assertNotSame(before, during)
            cache.updateInstances(records, emptySet(), 0)
            assertNotSame(during, cache.instanceRequest(a, null))
        }
        val beforeImport = cache.instanceRequest(a, null)
        cache.updateInstances(records, emptySet(), 1)
        val afterImport = cache.instanceRequest(a, null)
        assertNotSame(beforeImport, afterImport)
        cache.updateInstances(records, emptySet(), 1)
        assertSame(afterImport, cache.instanceRequest(a, null))
    }

    @Test
    fun deletionRejectsOldRequestBeforeFileAccessAndRecreationGetsAFreshSlot() = runBlocking {
        val cache = cache()
        val a = record("not-a-real-instance-uuid")
        cache.updateInstances(listOf(a), emptySet(), 0)
        val old = cache.instanceRequest(a, null)
        cache.updateInstances(listOf(a.copy(deleting = true)), setOf(a.id), 0)
        try {
            cache.instance(a, old)
            fail("deleted requests must not reach UUID validation or disk reads")
        } catch (_: CancellationException) {}
        cache.updateInstances(emptyList(), emptySet(), 0)
        val recreated = a.copy(createdAt = 2L)
        cache.updateInstances(listOf(recreated), emptySet(), 0)
        assertNotSame(old, cache.instanceRequest(recreated, null))
    }

    @Test
    fun checkpointsGenerationAndPhaseArePartOfTheInstanceVersion() {
        val cache = cache()
        val a = record("00000000-0000-4000-8000-000000000001")
        val initial = RuntimeInfo(scope = a.scope)
        val sources =
            listOf(
                initial,
                initial.copy(savedAt = 10),
                initial.copy(generation = 2),
                initial.copy(phase = "ready"),
            )
        var previous: SandboxUsageCache.Request<Long>? = null
        sources.forEach { source ->
            val request = cache.instanceRequest(a, source)
            assertNotSame(previous, request)
            assertSame(request, cache.instanceRequest(a, source))
            previous = request
        }
    }
}
