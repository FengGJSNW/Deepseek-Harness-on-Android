package dev.deepseek.mobile

import org.json.JSONObject

/** Converts only visible, bounded fields, never provider configuration or attachment bytes. */
internal fun chatExtensionSnapshot(store: ChatDatabase, message: JSONObject): ChatExtensionMessage {
    val media =
        message.items("parts").mapNotNull { part ->
            val kind =
                when (part.optString("type")) {
                    "image",
                    "sticker" -> ChatExtensionMediaKind.IMAGE
                    "audio" -> ChatExtensionMediaKind.AUDIO
                    "video" -> ChatExtensionMediaKind.VIDEO
                    "file" -> ChatExtensionMediaKind.FILE
                    else -> null
                }
            kind?.let { ChatExtensionMedia(it, part.getString("id")) }
        }
    return ChatExtensionMessage.snapshot(
        message.getString("room"),
        message.getString("id"),
        message.getString("author"),
        store.summary(message.getJSONArray("parts")),
        media,
    )
}

/** All extension calls are tied to one current role/profile and pass the ordinary send pipeline. */
internal class NativeChatExtensions(
    private val store: ChatDatabase,
    private val profiles: ChatProfiles,
    private val send: (ChatExtensionTarget, String, String) -> String,
    private val cancelOperation: (ChatExtensionTarget, String) -> Boolean,
) : ChatExtensionHost {
    override fun authorize(target: ChatExtensionTarget): Boolean =
        target.serviceId == store.id &&
            target.actorId in store.members(target.roomId) &&
            profiles.active(target.actorId).getString("id") == target.profileId

    override fun history(target: ChatExtensionTarget, limit: Int): List<ChatExtensionMessage> {
        require(limit in 1..ChatExtensionRuntime.MAX_HISTORY)
        check(authorize(target)) { "聊天扩展作用域已失效" }
        val messages =
            store
                .rows(
                    "SELECT * FROM messages WHERE room=? AND status='sent' ORDER BY seq DESC LIMIT ?",
                    target.roomId,
                    limit,
                )
                .asReversed()
                .map { chatExtensionSnapshot(store, store.unpack(it)) }
        check(authorize(target)) { "聊天扩展作用域已失效" }
        return messages
    }

    override fun sendText(target: ChatExtensionTarget, operationId: String, text: String): String {
        check(authorize(target)) { "聊天扩展作用域已失效" }
        require(text.isNotBlank() && text.length <= ChatExtensionRuntime.MAX_SEND_TEXT)
        return send(target, operationId, text)
    }

    override fun cancel(target: ChatExtensionTarget, operationId: String): Boolean {
        check(authorize(target)) { "聊天扩展作用域已失效" }
        return cancelOperation(target, operationId)
    }
}
