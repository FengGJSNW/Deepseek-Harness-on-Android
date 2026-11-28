package dev.deepseek.mobile

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/** SnapshotStateList.toList() is O(1); equality must not traverse each message on the UI thread. */
internal class ConversationFileMessages(val entries: List<ChatEntry>) {
    override fun equals(other: Any?): Boolean =
        other is ConversationFileMessages && entries === other.entries

    override fun hashCode(): Int = System.identityHashCode(entries)
}

internal data class ConversationFileSessionChange(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messages: ConversationFileMessages,
)

/** O(session count) snapshot capture, with no message scan, Markdown parse or sorting. */
internal fun captureConversationFileSessions(sessions: List<Conversation>) = sessions.map {
    ConversationFileSessionChange(
        it.id,
        it.title,
        it.updatedAt,
        ConversationFileMessages(it.messages.toList()),
    )
}

/** Run after coalescing on Default, retaining absolute source positions before any filtering. */
internal fun recentConversationFileSessions(changes: List<ConversationFileSessionChange>) =
    changes
        .sortedByDescending { it.updatedAt }
        .take(100)
        .map {
            val messages = it.messages.entries
            val offset = (messages.size - 200).coerceAtLeast(0)
            ConversationFilesSession(it.id, it.title, messages.takeLast(200), offset)
        }

/** Leading + trailing coalescing: a continuous stream cannot starve the first or next scan. */
internal fun <T> Flow<T>.coalesceConversationFileChanges(windowMillis: Long = 150): Flow<T> {
    require(windowMillis >= 0)
    return conflate().transform {
        emit(it)
        delay(windowMillis)
    }
}

@Composable
internal fun conversationFileRestoreRevision(): Long {
    val revision by BackupRestoreEvents.revision.collectAsStateWithLifecycle()
    return revision
}

/** Only collected by a resumed file page; disposal always unregisters the listener. */
internal fun conversationFileHistoryChanges(context: Context, service: String): Flow<Unit> =
    callbackFlow {
        val preferences = context.getSharedPreferences("role-chat-client", Context.MODE_PRIVATE)
        val prefix = "history.$service."
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith(prefix)) trySend(Unit)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        // Register before the initial value: a cache write cannot be lost during subscription.
        trySend(Unit)
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    .conflate()
