package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConversationFileRefreshTest {
    @Test
    fun captureEqualityNeverComparesMessageContents() {
        val entries =
            object : AbstractList<ChatEntry>() {
                override val size = 20_000

                override fun get(index: Int): ChatEntry =
                    error("UI capture must not traverse messages")
            }
        assertEquals(ConversationFileMessages(entries), ConversationFileMessages(entries))
        assertEquals(
            ConversationFileMessages(entries).hashCode(),
            ConversationFileMessages(entries).hashCode(),
        )
        assertNotEquals(ConversationFileMessages(entries), ConversationFileMessages(emptyList()))
    }

    @Test
    fun recentWindowKeepsAbsolutePositionsBeforeFiltering() {
        val changes =
            (0..100).map { index ->
                ConversationFileSessionChange(
                    "$index",
                    "Session $index",
                    index.toLong(),
                    ConversationFileMessages(List(205) { ChatEntry("user", "$it") }),
                )
            }
        val recent = recentConversationFileSessions(changes)
        assertEquals(100, recent.size)
        assertEquals("100", recent.first().id)
        assertEquals("1", recent.last().id)
        assertTrue(recent.all { it.messageOffset == 5 && it.messages.size == 200 })
        assertEquals("5", recent.first().messages.first().text)
    }

    @Test
    fun firstScanIsImmediateAndBusyChangesKeepTheirLatestTrailingValue() = runBlocking {
        val firstObserved = CompletableDeferred<Unit>()
        val values = mutableListOf<Int>()
        withTimeout(3000) {
            flow {
                    emit(0)
                    firstObserved.await()
                    repeat(100) { emit(it + 1) }
                }
                .coalesceConversationFileChanges(20)
                .collect {
                    values += it
                    if (it == 0) firstObserved.complete(Unit)
                }
        }
        assertEquals(listOf(0, 100), values)
    }

    @Test
    fun historyListenerOnlySignalsItsServiceAndIsRemovedOnCancellation() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs =
            TrackingPreferences(app.getSharedPreferences("file-refresh-test", Context.MODE_PRIVATE))
        val context =
            object : ContextWrapper(app) {
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                    assertEquals("role-chat-client", name)
                    return prefs
                }
            }
        val received = Channel<Unit>(Channel.UNLIMITED)
        val job = launch {
            conversationFileHistoryChanges(context, "service-a").collect { received.send(it) }
        }
        withTimeout(3000) { received.receive() }
        val listener = checkNotNull(prefs.listener)
        listener.onSharedPreferenceChanged(prefs, "history.service-b.room")
        assertTrue(received.tryReceive().isFailure)
        listener.onSharedPreferenceChanged(prefs, "history.service-a.room")
        withTimeout(3000) { received.receive() }
        job.cancelAndJoin()
        assertTrue(prefs.removed)
        listener.onSharedPreferenceChanged(prefs, "history.service-a.room")
        assertTrue(received.tryReceive().isFailure)
    }

    private class TrackingPreferences(base: SharedPreferences) : SharedPreferences by base {
        var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        var removed = false

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            this.listener = listener
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            assertSame(this.listener, listener)
            removed = true
        }
    }

    @Test
    fun workSourceRejectsShiftedForeignOrChangedMessagesInsteadOfGuessing() {
        val id = UUID.randomUUID().toString()
        val entry = ChatEntry("assistant", "[Report](dsha://file/$id)", taskId = "task")
        val file =
            ConversationFileItem(
                "work:$id",
                id,
                "report",
                "text/plain",
                10,
                "Work",
                0,
                false,
                workSession = "owner",
                workMessageIndex = 1,
                workTaskId = "task",
                workMessageType = "assistant",
            )
        val messages = listOf(ChatEntry("user", "request"), entry)
        assertSame(entry, conversationWorkFileSource(file, "owner", messages))
        assertNull(conversationWorkFileSource(file, "other", messages))
        assertNull(conversationWorkFileSource(file, "owner", listOf(entry)))
        assertNull(
            conversationWorkFileSource(
                file,
                "owner",
                listOf(messages[0], entry.copy(taskId = "other")),
            ),
        )
        assertNull(
            conversationWorkFileSource(
                file,
                "owner",
                listOf(messages[0], entry.copy(text = "No delivery")),
            ),
        )
        assertNull(conversationWorkFileSource(file.copy(uploaded = true), "owner", messages))
    }
}
