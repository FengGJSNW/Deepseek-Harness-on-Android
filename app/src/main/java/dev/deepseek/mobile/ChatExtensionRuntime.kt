package dev.deepseek.mobile

import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adapter implemented by NativeChatService. Each method must revalidate the supplied target using
 * current actor membership/profile assignment inside its ordinary transaction/authorization path.
 * Never implement these methods by exposing ChatDatabase, ChatOneBot or provider credentials.
 */
internal interface ChatExtensionHost {
    fun authorize(target: ChatExtensionTarget): Boolean

    fun history(target: ChatExtensionTarget, limit: Int): List<ChatExtensionMessage>

    /** Return only a committed message ID; cancellation and authorization precede commit. */
    fun sendText(target: ChatExtensionTarget, operationId: String, text: String): String

    /** Cancel only the operation owned by this actor/room/profile; false if no longer running. */
    fun cancel(target: ChatExtensionTarget, operationId: String): Boolean
}

/**
 * Operation-scoped facade for native development extensions invoked by the Chat scheduler. No
 * method accepts a replacement room, actor, profile or operation. Not a persistent global API. Do
 * not call sendText synchronously from a hook: it must traverse the normal send hooks.
 */
internal class ChatExtensionRuntime(
    val target: ChatExtensionTarget,
    val operationId: String,
    private val host: ChatExtensionHost,
    checkActive: () -> Unit,
) {
    private val context = ChatExtensionContext(checkActive)
    private val actions = AtomicInteger(0)

    init {
        checkChatExtensionId(operationId)
    }

    fun history(limit: Int = 10): List<ChatExtensionMessage> {
        require(limit in 1..MAX_HISTORY) { "Invalid history limit" }
        beforeAction()
        val messages = host.history(target, limit).take(limit + 1)
        context.checkActive()
        require(messages.size <= limit && messages.all { it.roomId == target.roomId }) {
            "Host returned history outside the requested scope"
        }
        return Collections.unmodifiableList(ArrayList(messages))
    }

    fun sendText(text: String): String {
        require(text.isNotBlank() && text.length <= MAX_SEND_TEXT) { "Invalid extension reply" }
        beforeAction()
        val id = host.sendText(target, operationId, text)
        // A committed receipt survives later cancellation; the next action checks the token.
        checkChatExtensionId(id)
        return id
    }

    fun cancel(): Boolean {
        // Cancellation is allowed even if this operation's checkActive already throws.
        require(actions.incrementAndGet() <= MAX_ACTIONS) { "Extension action budget exceeded" }
        check(host.authorize(target)) { "Chat extension scope is no longer authorized" }
        return host.cancel(target, operationId)
    }

    private fun beforeAction() {
        context.checkActive()
        require(actions.incrementAndGet() <= MAX_ACTIONS) { "Extension action budget exceeded" }
        check(host.authorize(target)) { "Chat extension scope is no longer authorized" }
        context.checkActive()
    }

    companion object {
        const val MAX_HISTORY = 20
        const val MAX_SEND_TEXT = 4096
        const val MAX_ACTIONS = 8
    }
}
