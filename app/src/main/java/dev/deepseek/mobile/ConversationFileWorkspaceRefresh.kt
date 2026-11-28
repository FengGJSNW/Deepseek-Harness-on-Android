package dev.deepseek.mobile

import android.content.Context
import android.database.ContentObserver
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/** Only visible workspace pages collect this flow; text-only streaming never emits a refresh. */
internal fun conversationFileWorkspaceChanges(context: Context, sessionId: String): Flow<Unit> =
    callbackFlow {
        val resolver = context.contentResolver
        val observer =
            object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    trySend(Unit)
                }
            }
        resolver.registerContentObserver(AttachmentDocuments.rootUri(context), false, observer)
        val messages = launch {
            // Subscribe after the observer: the first message signal also performs the initial
            // read.
            snapshotFlow {
                val session = AssistantState.sessions.firstOrNull { it.id == sessionId }
                val last = session?.messages?.lastOrNull()
                Triple(session?.messages?.size ?: 0, last?.type, last?.taskId)
            }
                .collect { trySend(Unit) }
        }
        awaitClose {
            messages.cancel()
            resolver.unregisterContentObserver(observer)
        }
    }
    .conflate()
