package dev.deepseek.mobile

/** Work has no persistent message ID; never reinterpret a stale index as a different message. */
internal fun conversationWorkFileSource(
    file: ConversationFileItem,
    sessionId: String,
    messages: List<ChatEntry>,
): ChatEntry? {
    if (file.workSession != sessionId || file.workMessageIndex < 0) return null
    val entry = messages.getOrNull(file.workMessageIndex) ?: return null
    if (entry.taskId != file.workTaskId || entry.type != file.workMessageType) return null
    if ((entry.type == "user") != file.uploaded) return null
    return entry.takeIf { file.id in conversationFileIds(it) }
}

internal data class ConversationWorkFileSource(
    val file: ConversationFileItem,
    val entry: ChatEntry,
)
