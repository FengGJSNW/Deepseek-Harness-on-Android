package dev.deepseek.mobile

/** A UI navigation request; it never grants access to another service or fetches remote history. */
internal data class ChatMessageLocation(
    val serviceId: String,
    val roomId: String,
    val messageId: String,
    val requestId: Long,
)
