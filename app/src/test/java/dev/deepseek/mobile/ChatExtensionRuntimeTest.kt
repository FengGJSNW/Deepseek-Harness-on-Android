package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ChatExtensionRuntimeTest {
    private val target = ChatExtensionTarget("service", "room", "role", "profile")

    private class Host : ChatExtensionHost {
        var allowed = true
        var sends = 0
        var afterSend: () -> Unit = {}
        var sendFailure: Exception? = null
        var cancellations = 0
        var receivedTarget: ChatExtensionTarget? = null
        var receivedOperation = ""
        var history = emptyList<ChatExtensionMessage>()

        override fun authorize(target: ChatExtensionTarget) = allowed

        override fun history(target: ChatExtensionTarget, limit: Int) = history

        override fun sendText(
            target: ChatExtensionTarget,
            operationId: String,
            text: String,
        ): String {
            sendFailure?.let { throw it }
            sends++
            receivedTarget = target
            receivedOperation = operationId
            afterSend()
            return "sent-message"
        }

        override fun cancel(target: ChatExtensionTarget, operationId: String): Boolean {
            cancellations++
            receivedTarget = target
            receivedOperation = operationId
            return true
        }
    }

    @Test
    fun scopeRevocationPreventsFurtherSendsAndCancelCannotTargetAnotherTurn() {
        val host = Host()
        val runtime = ChatExtensionRuntime(target, "turn", host) {}
        assertEquals("sent-message", runtime.sendText("hello"))
        assertEquals(target, host.receivedTarget)
        assertEquals("turn", host.receivedOperation)
        host.allowed = false
        assertThrows(IllegalStateException::class.java) { runtime.sendText("second") }
        assertThrows(IllegalStateException::class.java) { runtime.cancel() }
        assertEquals(1, host.sends)
        assertEquals(0, host.cancellations)
    }

    @Test
    fun cancellationStopsReadsAndSendsButAllowsCancellingTheOwnedOperation() {
        val host = Host()
        val runtime = ChatExtensionRuntime(target, "turn", host) { throw CancellationException() }
        assertThrows(CancellationException::class.java) { runtime.history() }
        assertThrows(CancellationException::class.java) { runtime.sendText("hello") }
        assertTrue(runtime.cancel())
        assertEquals(0, host.sends)
        assertEquals("turn", host.receivedOperation)
    }

    @Test
    fun crossRoomHistoryAndUnboundedOperationsAreRejected() {
        val host = Host()
        val runtime = ChatExtensionRuntime(target, "turn", host) {}
        host.history = listOf(ChatExtensionMessage.snapshot("other", "message", "user", "secret"))
        assertThrows(IllegalArgumentException::class.java) { runtime.history() }
        assertThrows(IllegalArgumentException::class.java) { runtime.history(21) }
        assertThrows(IllegalArgumentException::class.java) { runtime.sendText("x".repeat(4097)) }
        host.history = emptyList()
        repeat(ChatExtensionRuntime.MAX_ACTIONS - 1) { runtime.history() }
        assertThrows(IllegalArgumentException::class.java) { runtime.sendText("exhausted") }
        assertEquals(0, host.sends)
    }

    @Test
    fun aCommittedReceiptSurvivesCancellationButLaterOperationsAreBlocked() {
        val host = Host()
        var cancelled = false
        host.afterSend = { cancelled = true }
        val runtime =
            ChatExtensionRuntime(target, "turn", host) {
                if (cancelled) throw CancellationException()
            }
        assertEquals("sent-message", runtime.sendText("committed"))
        assertTrue(cancelled)
        assertThrows(CancellationException::class.java) { runtime.history() }
        assertThrows(CancellationException::class.java) { runtime.sendText("must not send") }
        assertEquals(1, host.sends)
    }

    @Test
    fun aHostFailureBeforeCommitStillPropagatesWithoutAReceipt() {
        val host = Host()
        val failure = IllegalStateException("send failed")
        host.sendFailure = failure
        val runtime = ChatExtensionRuntime(target, "turn", host) {}
        assertSame(
            failure,
            assertThrows(IllegalStateException::class.java) {
                runtime.sendText("not committed")
            },
        )
        assertEquals(0, host.sends)
    }

    @Test
    fun returnedHistoryIsDetachedFromHostMutation() {
        val host = Host()
        val original =
            mutableListOf(ChatExtensionMessage.snapshot("room", "message", "user", "hello"))
        host.history = original
        val history = ChatExtensionRuntime(target, "turn", host) {}.history()
        original.clear()
        assertEquals(1, history.size)
        assertThrows(UnsupportedOperationException::class.java) {
            (history as MutableList<*>).clear()
        }
    }
}
