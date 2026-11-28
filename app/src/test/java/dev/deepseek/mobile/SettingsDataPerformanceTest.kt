package dev.deepseek.mobile

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SettingsDataPerformanceTest {
    @Test
    fun blockingReadsRunAwayFromTheCallerAndKeepOrdinaryFailures() = runBlocking {
        val caller = Thread.currentThread()
        val reader = loadSettingsData { Thread.currentThread() }.getOrThrow()
        assertNotSame(caller, reader)
        val failure = IllegalStateException("unreadable settings")
        assertSame(failure, loadSettingsData<String> { throw failure }.exceptionOrNull())
    }

    @Test
    fun cancellationNeverBecomesASettingsFailureResult() {
        assertThrows(CancellationException::class.java) {
            runBlocking { loadSettingsData<String> { throw CancellationException("page closed") } }
        }
    }

    @Test
    fun usageCacheTracksInnerUsageTitlesAndSessionMembership() {
        val conversation = Conversation(title = "Original")
        val sessions = mutableStateListOf(conversation)
        val cached = personalWorkUsageState(sessions)
        val original = cached.value
        assertSame(original, cached.value)
        Snapshot.withMutableSnapshot { conversation.draft = "unrelated input" }
        assertSame(original, cached.value)

        Snapshot.withMutableSnapshot {
            conversation.usage =
                conversation.usage.activity(
                    day = "2026-11-27",
                    model = "test-model",
                    kind = "会话",
                    tokens = 42,
                )
        }
        assertEquals(42L, cached.value.single().usage.history.single().tokens)
        assertTrue(original.single().usage.history.isEmpty())
        Snapshot.withMutableSnapshot { conversation.title = "Renamed" }
        assertEquals("Renamed", cached.value.single().title)

        val added = Conversation(title = "Second")
        Snapshot.withMutableSnapshot { sessions.add(added) }
        assertEquals(listOf(conversation, added), cached.value.map { it.conversation })
        Snapshot.withMutableSnapshot { sessions.remove(conversation) }
        assertSame(added, cached.value.single().conversation)
    }
}
