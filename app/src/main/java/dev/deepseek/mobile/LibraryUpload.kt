package dev.deepseek.mobile

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * User-picked local copies only. No Agent request, remote upload, or changes to existing drafts.
 */
internal suspend fun importLibraryFiles(
    context: Context,
    uris: List<Uri>,
    valid: () -> Boolean,
): String {
    val session = Conversation(title = "上传的资料")
    val store = AttachmentStore(context)
    val imported = mutableListOf<LocalAttachment>()
    var failures = 0
    var attached = false
    try {
        withContext(Dispatchers.IO) {
            for (uri in uris.distinct().take(16)) {
                currentCoroutineContext().ensureActive()
                try {
                    imported.add(store.import(uri, session.id))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failures++
                }
            }
        }
        currentCoroutineContext().ensureActive()
        check(valid()) { "资料来源已切换" }
        if (imported.isNotEmpty()) {
            session.messages.add(ChatEntry("user", "上传的资料", files = imported.map { it.id }))
            AssistantState.sessions.add(0, session)
            attached = true
            AssistantState.persist()
        }
        return listOfNotNull(
                if (failures == 0) null
                else if (imported.isEmpty()) "$failures 个文件导入失败，请检查文件是否可读取后重试。"
                else "$failures 个文件导入失败，已导入的文件仍保留，可重试失败文件。",
                if (uris.distinct().size > 16) "每次最多导入16个文件，请分批添加。" else null,
            )
            .joinToString(" ")
    } finally {
        if (!attached)
            withContext(NonCancellable + Dispatchers.IO) {
                // Only copies created by this request, never any existing instance/user files.
                imported.forEach { runCatching { store.discardUnpublished(it) } }
            }
    }
}
