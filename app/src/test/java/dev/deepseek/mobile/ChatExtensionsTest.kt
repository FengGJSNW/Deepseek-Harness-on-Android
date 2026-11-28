package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ChatExtensionsTest {
    private val target = ChatExtensionTarget("service", "group", "role", "profile")

    private fun event(
        stage: ChatExtensionStage = ChatExtensionStage.BEFORE_MODEL,
        target: ChatExtensionTarget = this.target,
    ) = ChatExtensionEvent.snapshot(target, "turn", stage, "hello")

    private fun extension(
        id: String,
        handler: (ChatExtensionEvent, ChatExtensionContext) -> ChatExtensionDecision,
    ): ChatExtension =
        object : ChatExtension {
            override val id = id

            override fun onEvent(event: ChatExtensionEvent, context: ChatExtensionContext) =
                handler(event, context)
        }

    @Test
    fun exactScopeAndRegistrationLifetimePreventCrossRoomOrProfileDelivery() {
        val hooks = ChatExtensions { 0L }
        var calls = 0
        val registration =
            hooks.register(
                target,
                extension("example") { _, _ ->
                    calls++
                    ChatExtensionDecision.Continue
                },
            )
        listOf(
                target.copy(serviceId = "other"),
                target.copy(roomId = "other"),
                target.copy(actorId = "other"),
                target.copy(profileId = "other"),
                target.copy(profileId = null),
            )
            .forEach { hooks.dispatch(event(target = it)) }
        assertEquals(0, calls)
        hooks.dispatch(event())
        assertEquals(1, calls)
        registration.close()
        registration.close()
        hooks.dispatch(event())
        assertEquals(1, calls)
    }

    @Test
    fun stopsOnlyPreCommitStagesAndDoesNotFabricateAfterSendSuccess() {
        val hooks = ChatExtensions { 0L }
        var laterCalls = 0
        hooks.register(target, extension("filter") { _, _ -> ChatExtensionDecision.Stop })
        hooks.register(
            target,
            extension("later") { _, _ ->
                laterCalls++
                ChatExtensionDecision.Continue
            },
        )
        assertTrue(hooks.dispatch(event(ChatExtensionStage.BEFORE_SEND)).stopped)
        assertEquals(0, laterCalls)
        assertFalse(hooks.dispatch(event(ChatExtensionStage.AFTER_SEND)).stopped)
        assertEquals(1, laterCalls)
        assertEquals(ChatExtensionFailureKind.INVALID_DECISION, hooks.failures().single().kind)
    }

    @Test
    fun modelContextIsBoundedAndCannotBeAddedToOtherPhases() {
        val hooks = ChatExtensions { 0L }
        hooks.register(
            target,
            extension("first") { _, _ -> ChatExtensionDecision.AppendContext("a".repeat(4096)) },
        )
        hooks.register(
            target,
            extension("second") { _, _ -> ChatExtensionDecision.AppendContext("b".repeat(4096)) },
        )
        assertEquals(4096, hooks.dispatch(event()).additionalContext.length)
        assertEquals(ChatExtensionFailureKind.INVALID_DECISION, hooks.failures().single().kind)
        assertEquals("", hooks.dispatch(event(ChatExtensionStage.AFTER_MODEL)).additionalContext)
    }

    @Test
    fun callbackFailuresDoNotLeakMessagesOrBlockHealthyExtensions() {
        val hooks = ChatExtensions { 0L }
        var brokenCalls = 0
        var goodCalls = 0
        hooks.register(
            target,
            extension("broken") { _, _ ->
                brokenCalls++
                error("secret-provider-token")
            },
        )
        hooks.register(
            target,
            extension("good") { _, _ ->
                goodCalls++
                ChatExtensionDecision.Continue
            },
        )
        repeat(5) { hooks.dispatch(event()) }
        assertEquals(3, brokenCalls)
        assertEquals(5, goodCalls)
        assertFalse(hooks.failures().toString().contains("secret-provider-token"))
    }

    @Test
    fun cancellationEscapesAndDoesNotRunLaterExtensions() {
        val hooks = ChatExtensions { 0L }
        var laterCalls = 0
        hooks.register(
            target,
            extension("cancel") { _, _ -> throw CancellationException("cancelled") },
        )
        hooks.register(
            target,
            extension("later") { _, _ ->
                laterCalls++
                ChatExtensionDecision.Continue
            },
        )
        assertThrows(CancellationException::class.java) { hooks.dispatch(event()) }
        assertEquals(0, laterCalls)
        assertTrue(hooks.failures().isEmpty())
        assertThrows(CancellationException::class.java) {
            ChatExtensions { 0L }.dispatch(event()) { throw CancellationException() }
        }
    }

    @Test
    fun aCancellationDuringCallbackDiscardsItsDecision() {
        val hooks = ChatExtensions { 0L }
        var cancelled = false
        hooks.register(
            target,
            extension("cancel") { _, _ ->
                cancelled = true
                ChatExtensionDecision.AppendContext("must not be used")
            },
        )
        assertThrows(CancellationException::class.java) {
            hooks.dispatch(event()) {
                if (cancelled) throw CancellationException()
            }
        }
        assertTrue(hooks.failures().isEmpty())
    }

    @Test
    fun interruptionRestoresTheThreadFlagAndPropagatesCancellation() {
        val hooks = ChatExtensions { 0L }
        hooks.register(
            target,
            extension("interrupt") { _, _ -> throw InterruptedException("interrupted") },
        )
        try {
            assertThrows(CancellationException::class.java) { hooks.dispatch(event()) }
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(hooks.failures().isEmpty())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun slowExtensionsAreDisabledAndRecursiveDispatchIsIsolated() {
        var clock = 0L
        val slowHooks = ChatExtensions { clock }
        var calls = 0
        slowHooks.register(
            target,
            extension("slow") { _, _ ->
                calls++
                clock += 26_000_000L
                ChatExtensionDecision.AppendContext("late")
            },
        )
        assertEquals("", slowHooks.dispatch(event()).additionalContext)
        slowHooks.dispatch(event())
        assertEquals(1, calls)
        assertEquals(ChatExtensionFailureKind.SLOW_CALLBACK, slowHooks.failures().single().kind)

        val recursiveHooks = ChatExtensions { 0L }
        recursiveHooks.register(
            target,
            extension("recursive") { _, _ ->
                recursiveHooks.dispatch(event())
                ChatExtensionDecision.Continue
            },
        )
        assertFalse(recursiveHooks.dispatch(event()).stopped)
        assertEquals(ChatExtensionFailureKind.CALLBACK, recursiveHooks.failures().single().kind)
    }

    @Test
    fun snapshotsDetachListsRejectForeignRoomsAndDoNotSplitEmoji() {
        val media = mutableListOf(ChatExtensionMedia(ChatExtensionMediaKind.VIDEO, "attachment"))
        val text = "x".repeat(ChatExtensionMessage.MAX_TEXT - 1) + "😀"
        val message = ChatExtensionMessage.snapshot("group", "message", "user", text, media)
        media.clear()
        assertEquals(1, message.media.size)
        assertEquals(ChatExtensionMessage.MAX_TEXT - 1, message.text.length)
        assertTrue(message.truncated)
        assertThrows(IllegalArgumentException::class.java) {
            ChatExtensionEvent.snapshot(
                target.copy(roomId = "other"),
                "turn",
                ChatExtensionStage.INPUT,
                message = message,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatExtensionMedia(ChatExtensionMediaKind.VIDEO, "https://example.invalid/secret")
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (message.media as MutableList<*>).clear()
        }
    }

    @Test
    fun diagnosticsHaveABoundedRetentionLimit() {
        val hooks = ChatExtensions { 0L }
        repeat(ChatExtensions.MAX_REGISTRATIONS) { index ->
            hooks.register(target, extension("bad-$index") { _, _ -> error("do not retain") })
        }
        repeat(3) { hooks.dispatch(event()) }
        assertEquals(ChatExtensions.MAX_DIAGNOSTICS, hooks.failures().size)
    }
}
