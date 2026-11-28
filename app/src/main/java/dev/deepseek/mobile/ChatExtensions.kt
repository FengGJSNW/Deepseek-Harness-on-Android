package dev.deepseek.mobile

import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal sealed interface ChatExtensionDecision {
    data object Continue : ChatExtensionDecision

    data object Stop : ChatExtensionDecision

    data class AppendContext(val text: String) : ChatExtensionDecision
}

internal interface ChatExtension {
    val id: String

    /** Runs on the calling Chat worker. Trusted implementations must be brief and thread-safe. */
    fun onEvent(event: ChatExtensionEvent, context: ChatExtensionContext): ChatExtensionDecision
}

internal class ChatExtensionContext internal constructor(private val active: () -> Unit) {
    fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Chat interrupted")
        active()
    }
}

internal data class ChatExtensionOutcome(
    val stoppedBy: String? = null,
    val additionalContext: String = "",
) {
    val stopped: Boolean
        get() = stoppedBy != null
}

internal enum class ChatExtensionFailureKind {
    CALLBACK,
    INVALID_DECISION,
    SLOW_CALLBACK,
}

internal data class ChatExtensionFailure(
    val extensionId: String,
    val stage: ChatExtensionStage,
    val kind: ChatExtensionFailureKind,
)

/**
 * In-process development hooks, not a sandbox or Python plugin loader. Empty unless native code
 * explicitly registers an extension for an exact target. No executor, network listener or replay.
 */
internal class ChatExtensions(private val nanoTime: () -> Long = System::nanoTime) {
    private class Entry(val target: ChatExtensionTarget, val extension: ChatExtension) {
        val id = extension.id
        val disabled = AtomicBoolean(false)
        val failures = AtomicInteger(0)
    }

    private val entries = mutableListOf<Entry>()
    private val failures = ArrayDeque<ChatExtensionFailure>()
    private val dispatching = ThreadLocal<Boolean>()

    @Synchronized
    fun register(target: ChatExtensionTarget, extension: ChatExtension): AutoCloseable {
        val entry = Entry(target, extension)
        require(entry.id.matches(Regex("[a-z][a-z0-9_.-]{0,63}"))) {
            "Invalid Chat extension identifier"
        }
        require(entries.size < MAX_REGISTRATIONS) { "Too many Chat extensions" }
        require(entries.none { it.target == target && it.id == entry.id }) {
            "Chat extension already registered for this target"
        }
        entries.add(entry)
        return AutoCloseable {
            entry.disabled.set(true)
            synchronized(this) { entries.remove(entry) }
        }
    }

    fun dispatch(
        event: ChatExtensionEvent,
        checkActive: () -> Unit = {},
    ): ChatExtensionOutcome {
        check(dispatching.get() != true) { "Recursive Chat extension dispatch is not supported" }
        val context = ChatExtensionContext(checkActive)
        context.checkActive()
        val matching = synchronized(this) { entries.filter { it.target == event.target } }
        if (matching.isEmpty()) return ChatExtensionOutcome()
        val additions = StringBuilder()
        dispatching.set(true)
        try {
            for (entry in matching) {
                context.checkActive()
                if (entry.disabled.get()) continue
                val started = nanoTime()
                val decision =
                    try {
                        entry.extension.onEvent(event, context)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw CancellationException("Chat extension interrupted")
                    } catch (_: Exception) {
                        context.checkActive()
                        failed(entry, event.stage, ChatExtensionFailureKind.CALLBACK)
                        continue
                    }
                context.checkActive()
                // This detects and disables a slow trusted callback after it returns. It cannot
                // preempt arbitrary code, which is why external/untrusted plugins are not loaded.
                if (nanoTime() - started > CALLBACK_BUDGET_NANOS) {
                    entry.disabled.set(true)
                    record(entry, event.stage, ChatExtensionFailureKind.SLOW_CALLBACK)
                    continue
                }
                if (entry.disabled.get()) continue
                val valid =
                    when (decision) {
                        ChatExtensionDecision.Continue -> true
                        ChatExtensionDecision.Stop -> event.stage in STOPPABLE_STAGES
                        is ChatExtensionDecision.AppendContext ->
                            event.stage == ChatExtensionStage.BEFORE_MODEL &&
                                decision.text.isNotBlank() &&
                                decision.text.length <= MAX_ADDITION &&
                                additions.length +
                                    decision.text.length +
                                    (if (additions.isEmpty()) 0 else 2) <= MAX_CONTEXT
                    }
                if (!valid) {
                    failed(entry, event.stage, ChatExtensionFailureKind.INVALID_DECISION)
                    continue
                }
                entry.failures.set(0)
                when (decision) {
                    ChatExtensionDecision.Continue -> Unit
                    ChatExtensionDecision.Stop ->
                        return ChatExtensionOutcome(entry.id, additions.toString())
                    is ChatExtensionDecision.AppendContext -> {
                        if (additions.isNotEmpty()) additions.append("\n\n")
                        additions.append(decision.text)
                    }
                }
            }
        } finally {
            dispatching.remove()
        }
        return ChatExtensionOutcome(additionalContext = additions.toString())
    }

    /** Bounded diagnostics with no exception messages, credentials or conversation payloads. */
    @Synchronized fun failures(): List<ChatExtensionFailure> = failures.toList()

    private fun failed(entry: Entry, stage: ChatExtensionStage, kind: ChatExtensionFailureKind) {
        if (entry.failures.incrementAndGet() >= MAX_FAILURES) entry.disabled.set(true)
        record(entry, stage, kind)
    }

    @Synchronized
    private fun record(entry: Entry, stage: ChatExtensionStage, kind: ChatExtensionFailureKind) {
        if (failures.size == MAX_DIAGNOSTICS) failures.removeFirst()
        failures.addLast(ChatExtensionFailure(entry.id, stage, kind))
    }

    companion object {
        const val MAX_REGISTRATIONS = 32
        const val MAX_ADDITION = 4096
        const val MAX_CONTEXT = 8192
        const val MAX_DIAGNOSTICS = 64
        private const val MAX_FAILURES = 3
        private const val CALLBACK_BUDGET_NANOS = 25_000_000L
        private val STOPPABLE_STAGES =
            setOf(
                ChatExtensionStage.INPUT,
                ChatExtensionStage.BEFORE_MODEL,
                ChatExtensionStage.BEFORE_SEND,
            )
    }
}
