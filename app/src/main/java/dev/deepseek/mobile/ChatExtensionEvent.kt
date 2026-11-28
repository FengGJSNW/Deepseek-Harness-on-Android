package dev.deepseek.mobile

import java.util.Collections

/** An exact Chat authority boundary. Null profile means no role profile was selected yet. */
internal data class ChatExtensionTarget(
    val serviceId: String,
    val roomId: String,
    val actorId: String,
    val profileId: String?,
) {
    init {
        listOf(serviceId, roomId, actorId).forEach(::checkChatExtensionId)
        profileId?.let(::checkChatExtensionId)
    }
}

internal enum class ChatExtensionStage {
    INPUT,
    BEFORE_MODEL,
    AFTER_MODEL,
    BEFORE_SEND,
    AFTER_SEND,
    CANCELLED,
    FAILED,
}

internal enum class ChatExtensionMediaKind {
    IMAGE,
    AUDIO,
    VIDEO,
    FILE,
}

/** Only a service-owned opaque attachment identifier; never a path or signed/provider URL. */
internal data class ChatExtensionMedia(val kind: ChatExtensionMediaKind, val id: String) {
    init {
        require(id.matches(Regex("[A-Za-z0-9_.-]{1,128}"))) { "Invalid attachment identifier" }
    }
}

/** Bounded, detached message view shared by hooks and scoped history. */
internal class ChatExtensionMessage
private constructor(
    val roomId: String,
    val messageId: String,
    val authorId: String,
    val text: String,
    val media: List<ChatExtensionMedia>,
    val truncated: Boolean,
) {
    companion object {
        const val MAX_TEXT = 8192
        const val MAX_MEDIA = 16

        fun snapshot(
            roomId: String,
            messageId: String,
            authorId: String,
            text: String,
            media: List<ChatExtensionMedia> = emptyList(),
        ): ChatExtensionMessage {
            listOf(roomId, messageId, authorId).forEach(::checkChatExtensionId)
            return ChatExtensionMessage(
                roomId,
                messageId,
                authorId,
                chatExtensionPrefix(text, MAX_TEXT),
                Collections.unmodifiableList(ArrayList(media.take(MAX_MEDIA))),
                text.length > MAX_TEXT || media.size > MAX_MEDIA,
            )
        }
    }
}

/**
 * Payloads contain visible message/model text only. Do not pass role snapshots, provider request
 * objects, credential settings, connection URLs, headers or database handles.
 */
internal class ChatExtensionEvent
private constructor(
    val target: ChatExtensionTarget,
    val operationId: String,
    val stage: ChatExtensionStage,
    val text: String,
    val message: ChatExtensionMessage?,
    val truncated: Boolean,
) {
    companion object {
        const val MAX_TEXT = 32768

        fun snapshot(
            target: ChatExtensionTarget,
            operationId: String,
            stage: ChatExtensionStage,
            text: String = "",
            message: ChatExtensionMessage? = null,
        ): ChatExtensionEvent {
            checkChatExtensionId(operationId)
            require(message == null || message.roomId == target.roomId) {
                "Message belongs to another room"
            }
            return ChatExtensionEvent(
                target,
                operationId,
                stage,
                chatExtensionPrefix(text, MAX_TEXT),
                message,
                text.length > MAX_TEXT || message?.truncated == true,
            )
        }
    }
}

internal fun checkChatExtensionId(value: String) {
    require(value.isNotBlank() && value.length <= 128 && value.none { it.isISOControl() }) {
        "Invalid Chat scope identifier"
    }
}

/** Preserve paired UTF-16 characters when truncating a snapshot for an extension. */
internal fun chatExtensionPrefix(text: String, maximum: Int): String {
    if (text.length <= maximum) return text
    val end =
        if (maximum > 0 && text[maximum - 1].isHighSurrogate() && text[maximum].isLowSurrogate())
            maximum - 1
        else maximum
    return text.substring(0, end)
}
