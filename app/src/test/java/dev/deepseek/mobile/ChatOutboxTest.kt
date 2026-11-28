package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatOutboxTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val service = "synthetic-" + UUID.randomUUID()
    private val room = "test-room"
    private val server = "synthetic-server"
    private val prefs = context.getSharedPreferences("outbox-fixture-" + UUID.randomUUID(), 0)
    private val outbox = ChatOutbox(prefs)
    private val attempts = mutableListOf<ChatOutboxAttempt>()

    private fun key(id: String, owner: String = service) = "out.$owner.$id"

    private fun stored(id: String): JSONObject? = prefs.getString(key(id), null)?.let(::JSONObject)

    private fun request(id: String = UUID.randomUUID().toString(), targetRoom: String = room) =
        chatJson(
            "id" to id,
            "room" to targetRoom,
            "service" to server,
            "stamp" to 1L,
            "parts" to JSONArray().put(textPart("待发正文")),
        )

    private fun enqueue(message: JSONObject = request()): String {
        outbox.enqueue(service, message, clearDraft = false)
        return message.getString("id")
    }

    private fun claim(id: String): ChatOutboxAttempt =
        requireNotNull(outbox.claim(key(id), server)).also(attempts::add)

    private fun current(id: String): JSONObject =
        outbox.snapshot(service, room).single { it.getString("id") == id }

    /**
     * Android can update memory before reporting a disk-write failure. Keep fluent Editor calls on
     * this proxy so chained put/remove calls cannot accidentally bypass the failure injection.
     */
    private class CommitFalseAfterWrite(private val delegate: SharedPreferences) :
        SharedPreferences by delegate {
        private var armed = false
        var stateAtFailure: Map<String, *>? = null
            private set

        var injectedFailures = 0
            private set

        fun failNextCommit() {
            check(!armed)
            armed = true
        }

        override fun edit(): SharedPreferences.Editor {
            val editor = delegate.edit()
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, args ->
                if (method.name == "commit") {
                    val saved = editor.commit()
                    if (armed) {
                        armed = false
                        injectedFailures++
                        stateAtFailure = delegate.all.toMap()
                        false
                    } else saved
                } else {
                    val result = method.invoke(editor, *(args ?: emptyArray()))
                    if (result === editor) proxy else result
                }
            } as SharedPreferences.Editor
        }
    }

    /** Pause after the delegate has returned a snapshot, before its caller can write it back. */
    private class PausedPreferenceRead(
        private val delegate: SharedPreferences,
        private val target: String,
    ) : SharedPreferences by delegate {
        private val armed = AtomicBoolean(false)
        val captured = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun arm() {
            check(armed.compareAndSet(false, true))
        }

        override fun getString(key: String?, defValue: String?): String? {
            val value = delegate.getString(key, defValue)
            if (key == target && armed.compareAndSet(true, false)) {
                captured.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            return value
        }
    }

    private fun assertWaitingForOutboxLock(thread: Thread, work: Future<*>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (
            !work.isDone && thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline
        ) Thread.yield()
        assertFalse("Room clearing ran while the older operation still held the lock", work.isDone)
        assertEquals(Thread.State.BLOCKED, thread.state)
    }

    @After
    fun cleanSyntheticAttempts() {
        for (attempt in attempts) outbox.finish(attempt, accepted = false, rejected = true)
        prefs.edit().clear().commit()
    }

    @Test
    fun queuedCancellationRemovesEntryBeforeAnyClaimCanStart() {
        val id = enqueue()
        val result = outbox.cancel(service, room, id)
        assertTrue(result.done)
        assertTrue(result.message.contains("取消"))
        assertNull(stored(id))
        assertNull(outbox.claim(key(id), server))
        assertFalse(outbox.cancel(service, room, id).done)
    }

    @Test
    fun simultaneousCancelAndClaimHaveOnlyOneWinner() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            repeat(20) {
                val id = enqueue()
                val ready = CountDownLatch(2)
                val start = CountDownLatch(1)
                val claimant =
                    workers.submit<ChatOutboxAttempt?> {
                        ready.countDown()
                        check(start.await(5, TimeUnit.SECONDS))
                        outbox.claim(key(id), server)
                    }
                val canceller =
                    workers.submit<ChatOutboxResult> {
                        ready.countDown()
                        check(start.await(5, TimeUnit.SECONDS))
                        outbox.cancel(service, room, id)
                    }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                val attempt = claimant.get(5, TimeUnit.SECONDS)
                val result = canceller.get(5, TimeUnit.SECONDS)
                assertTrue(result.done)
                if (attempt == null) {
                    assertNull(stored(id))
                    assertNull(outbox.claim(key(id), server))
                } else {
                    attempts.add(attempt)
                    assertEquals(attempt.token, stored(id)!!.getString("_attempt"))
                    assertTrue(stored(id)!!.getBoolean("_paused"))
                    assertTrue(result.message.contains("在途"))
                    assertTrue(result.message.contains("不代表远端撤回"))
                    outbox.finish(attempt, accepted = false, error = "test connection dropped")
                    assertEquals("send_held", current(id).getString("status"))
                    assertNull(outbox.claim(key(id), server))
                }
            }
        } finally {
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun inFlightCancelStopsRetryButCannotRestoreDraftOrPretendRemoteWithdrawal() {
        val id = enqueue()
        val attempt = claim(id)
        assertNull(outbox.claim(key(id), server))
        val result = outbox.cancel(service, room, id)
        assertTrue(result.done)
        assertTrue(result.message.contains("不代表远端撤回"))
        assertEquals("sending", current(id).getString("status"))
        assertFalse(outbox.toDraft(service, room, id).done)
        outbox.finish(attempt, accepted = false, error = "synthetic timeout")
        assertEquals("send_held", current(id).getString("status"))
        assertFalse(current(id).getBoolean("can_restore_draft"))
        assertNull(outbox.claim(key(id), server))
        assertFalse(outbox.toDraft(service, room, id).done)
        assertNotNull(stored(id))
    }

    @Test
    fun successReceiptStillRemovesRecordAfterInFlightCancel() {
        val id = enqueue()
        val attempt = claim(id)
        outbox.cancel(service, room, id)
        outbox.finish(attempt, accepted = true)
        assertNull(stored(id))
        assertTrue(outbox.snapshot(service, room).isEmpty())
        assertFalse(outbox.retry(service, room, id).done)
    }

    @Test
    fun unknownNetworkResultRetriesSameWireIdAndIgnoresStaleReceipt() {
        val id = enqueue()
        val first = claim(id)
        outbox.finish(first, accepted = false, error = "synthetic timeout")
        assertEquals("send_unknown", current(id).getString("status"))
        assertFalse(current(id).getBoolean("can_restore_draft"))
        val second = claim(id) // Automatic retry needs no new outbox entry or user-generated ID.
        assertEquals(id, second.request.getString("id"))
        assertEquals(first.key, second.key)
        assertNotEquals(first.token, second.token)
        assertEquals(
            first.request.getJSONArray("parts").toString(),
            second.request.getJSONArray("parts").toString(),
        )
        outbox.finish(first, accepted = true)
        assertEquals(second.token, stored(id)!!.getString("_attempt"))
        outbox.finish(second, accepted = true)
        assertNull(stored(id))
    }

    @Test
    fun definiteFirstAttempt400RejectionCanReturnToDraft() {
        val id = enqueue()
        outbox.finish(claim(id), accepted = false, rejected = true, error = "HTTP 400")
        assertEquals("send_failed", current(id).getString("status"))
        assertTrue(current(id).getBoolean("can_restore_draft"))
        assertTrue(outbox.toDraft(service, room, id).done)
        assertEquals("待发正文", prefs.getString("draft.$service.$room", null))
        assertNull(stored(id))
    }

    @Test
    fun later400DoesNotEraseUncertaintyFromPreviousAttempt() {
        val id = enqueue()
        outbox.finish(claim(id), accepted = false, error = "connection closed before receipt")
        outbox.finish(claim(id), accepted = false, rejected = true, error = "HTTP 400")
        assertEquals("send_held", current(id).getString("status"))
        assertTrue(requireNotNull(stored(id)).getBoolean("_uncertain"))
        assertNull(outbox.claim(key(id), server))
        assertFalse(current(id).getBoolean("can_restore_draft"))
        assertFalse(outbox.toDraft(service, room, id).done)
        assertTrue(outbox.retry(service, room, id).done)
        assertEquals(id, claim(id).request.getString("id"))
    }

    @Test
    fun draftOverwriteRequiresCurrentFingerprintAndReconfirmationAfterEveryEdit() {
        val id = enqueue()
        outbox.compose(
            service,
            room,
            "existing",
            listOf(chatJson("type" to "at", "id" to "old-role")),
        )
        val first = outbox.toDraft(service, room, id)
        assertFalse(first.done)
        assertNotNull(first.draftConflict)
        assertEquals("existing", prefs.getString("draft.$service.$room", null))
        assertNotNull(stored(id))
        outbox.compose(service, room, "edited again", emptyList())
        val second = outbox.toDraft(service, room, id, first.draftConflict)
        assertFalse(second.done)
        assertNotEquals(first.draftConflict, second.draftConflict)
        assertEquals("edited again", prefs.getString("draft.$service.$room", null))
        outbox.compose(service, room, "", emptyList())
        val third = outbox.toDraft(service, room, id, second.draftConflict)
        assertFalse(third.done)
        assertNotEquals(second.draftConflict, third.draftConflict)
        assertTrue(outbox.toDraft(service, room, id, third.draftConflict).done)
        assertEquals("待发正文", prefs.getString("draft.$service.$room", null))
        assertNull(stored(id))
    }

    @Test
    fun savedDraftRestoresExactTextAttachmentAtAndReplyFromDeepSnapshot() {
        val parts =
            JSONArray()
                .put(
                    chatJson(
                        "type" to "file",
                        "id" to "fixture-file",
                        "name" to "notes.txt",
                        "meta" to chatJson("size" to 12, "flags" to JSONArray(listOf("kept"))),
                    ),
                )
                .put(chatJson("type" to "at", "id" to "fixture-role", "name" to "角色"))
                .put(chatJson("type" to "reply", "id" to "fixture-message", "text" to "引用正文"))
        val expectedParts = parts.toString()
        val text = "  第一行\n第二行  "
        val message = request().put("_draft_text", text).put("_draft_parts", parts)
        val id = enqueue(message)
        message.put("_draft_text", "mutated by caller")
        parts.getJSONObject(0).getJSONObject("meta").put("size", 999)
        parts.getJSONObject(1).put("id", "changed-role")
        assertTrue(outbox.toDraft(service, room, id).done)
        assertEquals(text, prefs.getString("draft.$service.$room", null))
        assertEquals(expectedParts, prefs.getString("parts.$service.$room", null))
        assertNull(stored(id))
    }

    @Test
    fun legacyQueuedMessageWithoutDraftSnapshotRestoresTextAndNonTextParts() {
        val attachment = chatJson("type" to "image", "id" to "legacy-image")
        val mention = chatJson("type" to "at", "id" to "legacy-role")
        val reply = chatJson("type" to "reply", "id" to "legacy-reply")
        val message =
            request()
                .put(
                    "parts",
                    JSONArray(
                        listOf(
                            textPart("first"),
                            attachment,
                            textPart("second"),
                            mention,
                            reply,
                        ),
                    ),
                )
        val id = enqueue(message)
        assertTrue(outbox.toDraft(service, room, id).done)
        assertEquals("first\nsecond", prefs.getString("draft.$service.$room", null))
        assertEquals(
            JSONArray(listOf(attachment, mention, reply)).toString(),
            prefs.getString("parts.$service.$room", null),
        )
    }

    @Test
    fun restoredOutboxesAcrossServicesRemainHeldAndCannotAutoClaim() {
        val stages = listOf("queued", "sending", "unknown", "failed")
        val keys = stages.mapIndexed { index, stage ->
            val id = "restored-$index"
            val owner = if (index % 2 == 0) service else "other-$service"
            val key = key(id, owner)
            prefs.edit().putString(key, request(id).put("_delivery", stage).toString()).commit()
            key
        }
        outbox.compose(service, room, "keep draft", emptyList())
        outbox.holdAfterRestore()
        for (key in keys) {
            val raw = JSONObject(prefs.getString(key, null)!!)
            assertEquals("held", raw.getString("_delivery"))
            assertTrue(raw.getBoolean("_paused"))
            assertTrue(raw.getBoolean("_uncertain"))
            assertNull(outbox.claim(key, server))
        }
        assertEquals("keep draft", prefs.getString("draft.$service.$room", null))
        assertTrue(
            outbox.snapshot(service, room).all {
                it.getString("status") == "send_held" && !it.getBoolean("can_restore_draft")
            },
        )
    }

    @Test
    fun orphanedSendingIsUnknownWhileLegacyErrorsWaitForExplicitRetry() {
        for ((id, delivery) in listOf("orphaned" to "sending", "old-error" to null)) {
            val message = request(id).put("error", "old network error without receipt")
            if (delivery != null) message.put("_delivery", delivery)
            prefs.edit().putString(key(id), message.toString()).commit()
            assertEquals(
                if (delivery == null) "send_held" else "send_unknown",
                current(id).getString("status"),
            )
            assertFalse(current(id).getBoolean("can_restore_draft"))
            assertFalse(outbox.toDraft(service, room, id).done)
            if (delivery == null) {
                assertNull(outbox.claim(key(id), server))
                assertTrue(outbox.retry(service, room, id).done)
            }
            val attempt = claim(id)
            assertEquals(id, attempt.request.getString("id"))
            assertTrue(stored(id)!!.getBoolean("_uncertain"))
            outbox.finish(attempt, accepted = true)
            assertNull(stored(id))
        }
    }

    @Test
    fun enqueueCommitFalseAfterMemoryWriteRestoresDraftAndLeavesNothingSendable() {
        val draftParts = listOf(chatJson("type" to "at", "id" to "existing-role"))
        outbox.compose(service, room, "keep original draft", draftParts)
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        val message = request()
        val id = message.getString("id")
        failing.failNextCommit()
        val failure =
            assertThrows(IllegalStateException::class.java) {
                guarded.enqueue(service, message, clearDraft = true)
            }
        assertTrue(failure.message.orEmpty().contains("保存失败"))
        assertEquals(1, failing.injectedFailures)
        assertTrue(failing.stateAtFailure!!.containsKey(key(id)))
        assertFalse(failing.stateAtFailure!!.containsKey("draft.$service.$room"))
        assertNull(stored(id))
        assertEquals("keep original draft", prefs.getString("draft.$service.$room", null))
        assertEquals(
            JSONArray(draftParts).toString(),
            prefs.getString("parts.$service.$room", null),
        )
        assertNull(guarded.claim(key(id), server))
        assertTrue(guarded.queuedKeys(service).isEmpty())
    }

    @Test
    fun toDraftCommitFalseRestoresQueueAndCurrentDraftAndBlocksAutomaticClaim() {
        val id = enqueue()
        val originalQueue = prefs.getString(key(id), null)
        val draftParts = listOf(chatJson("type" to "reply", "id" to "existing-reply"))
        outbox.compose(service, room, "keep current editing", draftParts)
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        val conflict = guarded.toDraft(service, room, id)
        assertNotNull(conflict.draftConflict)
        failing.failNextCommit()
        assertThrows(IllegalStateException::class.java) {
            guarded.toDraft(service, room, id, conflict.draftConflict)
        }
        assertEquals(1, failing.injectedFailures)
        assertFalse(failing.stateAtFailure!!.containsKey(key(id)))
        assertEquals("待发正文", failing.stateAtFailure!!["draft.$service.$room"])
        assertEquals(originalQueue, prefs.getString(key(id), null))
        assertEquals("keep current editing", prefs.getString("draft.$service.$room", null))
        assertEquals(
            JSONArray(draftParts).toString(),
            prefs.getString("parts.$service.$room", null),
        )
        assertEquals("send_held", current(id).getString("status"))
        assertNull(guarded.claim(key(id), server))
        assertNull(outbox.claim(key(id), server))
    }

    @Test
    fun cancelledQueueCommitFalseRestoresRecordAndBlocksAutomaticSend() {
        val id = enqueue()
        val before = prefs.getString(key(id), null)
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        failing.failNextCommit()
        assertThrows(IllegalStateException::class.java) { guarded.cancel(service, room, id) }
        assertEquals(1, failing.injectedFailures)
        assertFalse(failing.stateAtFailure!!.containsKey(key(id)))
        assertEquals(before, prefs.getString(key(id), null))
        assertEquals("send_held", current(id).getString("status"))
        assertNull(guarded.claim(key(id), server))
        assertTrue(guarded.retry(service, room, id).done)
        val resumed = requireNotNull(guarded.claim(key(id), server)).also(attempts::add)
        assertEquals(id, resumed.request.getString("id"))
    }

    @Test
    fun failedInFlightCancelStaysBlockedAfterUnknownReceiptUntilExplicitRetry() {
        val id = enqueue()
        val attempt = claim(id)
        val before = prefs.getString(key(id), null)
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        failing.failNextCommit()
        assertThrows(IllegalStateException::class.java) { guarded.cancel(service, room, id) }
        assertEquals(before, prefs.getString(key(id), null))
        assertFalse(stored(id)!!.optBoolean("_paused"))
        guarded.finish(attempt, accepted = false, error = "synthetic timeout")
        assertEquals("send_held", current(id).getString("status"))
        assertNull(guarded.claim(key(id), server))
        assertFalse(guarded.toDraft(service, room, id).done)
        assertTrue(guarded.retry(service, room, id).done)
        val resumed = requireNotNull(guarded.claim(key(id), server)).also(attempts::add)
        assertEquals(id, resumed.request.getString("id"))
    }

    @Test
    fun clearRoomRemovesOnlyItsPendingRecordsAndDraftAcrossAllDeliveryPhases() {
        val queued = enqueue()
        val unknown = enqueue()
        outbox.finish(claim(unknown), accepted = false, error = "unknown delivery")
        val held = enqueue()
        outbox.finish(claim(held), accepted = false, error = "unknown delivery")
        outbox.finish(claim(held), accepted = false, rejected = true, error = "HTTP 400")
        val inFlight = enqueue()
        val oldAttempt = claim(inFlight)
        val otherRoom = "$room-other"
        val other = enqueue(request(targetRoom = otherRoom))
        val otherService = "$service.child"
        val external = request()
        outbox.enqueue(otherService, external, clearDraft = false)
        outbox.compose(service, room, "remove me", listOf(chatJson("type" to "at", "id" to "one")))
        outbox.compose(service, otherRoom, "keep other room", emptyList())
        outbox.compose(otherService, room, "keep other service", emptyList())
        val kept =
            prefs.all.filterKeys {
                it == key(other) ||
                    it == key(external.getString("id"), otherService) ||
                    it == "draft.$service.$otherRoom" ||
                    it == "parts.$service.$otherRoom" ||
                    it == "draft.$otherService.$room" ||
                    it == "parts.$otherService.$room"
            }
        outbox.clearRoom(service, room)
        for (id in listOf(queued, unknown, held, inFlight)) assertNull(stored(id))
        assertNull(prefs.getString("draft.$service.$room", null))
        assertNull(prefs.getString("parts.$service.$room", null))
        kept.forEach { (key, value) -> assertEquals(value, prefs.all[key]) }
        outbox.finish(oldAttempt, accepted = false, error = "late timeout")
        outbox.finish(oldAttempt, accepted = true)
        assertNull(stored(inFlight))
        val stillSendable = claim(other)
        assertEquals(otherRoom, stillSendable.request.getString("room"))
        outbox.finish(stillSendable, accepted = true)
        outbox.clearRoom(service, room)
        assertNotNull(prefs.getString(key(external.getString("id"), otherService), null))
    }

    @Test
    fun clearRoomWaitsForAlreadyReadReceiptAndRemovesItsFinalWrite() {
        for (accepted in listOf(false, true)) {
            val id = enqueue()
            val attempt = claim(id)
            outbox.compose(service, room, "clear after receipt", emptyList())
            val barrier = PausedPreferenceRead(prefs, key(id))
            val guarded = ChatOutbox(barrier)
            val workers = Executors.newFixedThreadPool(2)
            val clearStarted = CountDownLatch(1)
            val clearThread = AtomicReference<Thread>()
            barrier.arm()
            try {
                val receipt = workers.submit {
                    guarded.finish(attempt, accepted = accepted, error = "controlled timeout")
                }
                assertTrue(barrier.captured.await(5, TimeUnit.SECONDS))
                val clearing = workers.submit {
                    clearThread.set(Thread.currentThread())
                    clearStarted.countDown()
                    outbox.clearRoom(service, room)
                }
                assertTrue(clearStarted.await(5, TimeUnit.SECONDS))
                assertWaitingForOutboxLock(clearThread.get(), clearing)
                assertEquals(attempt.token, stored(id)!!.getString("_attempt"))
                barrier.release.countDown()
                receipt.get(5, TimeUnit.SECONDS)
                clearing.get(5, TimeUnit.SECONDS)
                assertNull(stored(id))
                assertNull(prefs.getString("draft.$service.$room", null))
                assertNull(prefs.getString("parts.$service.$room", null))
                assertNull(outbox.claim(key(id), server))
            } finally {
                barrier.release.countDown()
                workers.shutdownNow()
                assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun clearRoomInvalidatesOldAttemptWithoutTouchingANewerAttemptWithTheSameId() {
        val id = enqueue()
        val oldAttempt = claim(id)
        outbox.clearRoom(service, room)
        enqueue(request(id))
        val currentAttempt = claim(id)
        assertNotEquals(oldAttempt.token, currentAttempt.token)
        outbox.finish(oldAttempt, accepted = false, error = "stale unknown result")
        outbox.finish(oldAttempt, accepted = true)
        assertEquals(currentAttempt.token, stored(id)!!.getString("_attempt"))
        assertEquals("sending", current(id).getString("status"))
        outbox.finish(currentAttempt, accepted = true)
        assertNull(stored(id))
    }

    @Test
    fun clearRoomCommitFalseRestoresDraftAndRecordsBlocksRetryAndPreservesSuccessReceipts() {
        val queued = enqueue()
        val unknown = enqueue()
        val unknownAttempt = claim(unknown)
        val accepted = enqueue()
        val acceptedAttempt = claim(accepted)
        val other = enqueue(request(targetRoom = "$room-other"))
        val draftParts = listOf(chatJson("type" to "reply", "id" to "keep-reply"))
        outbox.compose(service, room, "keep complete draft", draftParts)
        val before = prefs.all.toMap()
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        failing.failNextCommit()
        val failure =
            assertThrows(IllegalStateException::class.java) {
                guarded.clearRoom(service, room)
            }
        assertTrue(failure.message.orEmpty().contains("保存失败"))
        assertEquals(1, failing.injectedFailures)
        for (id in listOf(queued, unknown, accepted)) assertFalse(
            failing.stateAtFailure!!.containsKey(key(id)),
        )
        assertFalse(failing.stateAtFailure!!.containsKey("draft.$service.$room"))
        assertFalse(failing.stateAtFailure!!.containsKey("parts.$service.$room"))
        assertEquals(before, prefs.all)
        assertNull(guarded.claim(key(queued), server))
        guarded.finish(unknownAttempt, accepted = false, error = "late unknown receipt")
        assertTrue(stored(unknown)!!.getBoolean("_uncertain"))
        assertEquals("send_held", current(unknown).getString("status"))
        assertNull(guarded.claim(key(unknown), server))
        assertFalse(guarded.toDraft(service, room, unknown).done)
        guarded.finish(acceptedAttempt, accepted = true)
        assertNull(stored(accepted))
        assertEquals("keep complete draft", prefs.getString("draft.$service.$room", null))
        assertEquals(
            JSONArray(draftParts).toString(),
            prefs.getString("parts.$service.$room", null),
        )
        assertEquals(other, claim(other).request.getString("id"))
        assertTrue(guarded.retry(service, room, queued).done)
        assertEquals(queued, claim(queued).request.getString("id"))
    }

    @Test
    fun clearRoomWaitsForDraftRestorationAndDeletesTheDraftInTheSameCriticalSection() {
        val id = enqueue()
        val barrier = PausedPreferenceRead(prefs, "draft.$service.$room")
        val guarded = ChatOutbox(barrier)
        val workers = Executors.newFixedThreadPool(2)
        val clearStarted = CountDownLatch(1)
        val clearThread = AtomicReference<Thread>()
        barrier.arm()
        try {
            val restoration =
                workers.submit<ChatOutboxResult> { guarded.toDraft(service, room, id) }
            assertTrue(barrier.captured.await(5, TimeUnit.SECONDS))
            val clearing = workers.submit {
                clearThread.set(Thread.currentThread())
                clearStarted.countDown()
                outbox.clearRoom(service, room)
            }
            assertTrue(clearStarted.await(5, TimeUnit.SECONDS))
            assertWaitingForOutboxLock(clearThread.get(), clearing)
            assertNotNull(stored(id))
            barrier.release.countDown()
            assertTrue(restoration.get(5, TimeUnit.SECONDS).done)
            clearing.get(5, TimeUnit.SECONDS)
            assertNull(stored(id))
            assertNull(prefs.getString("draft.$service.$room", null))
            assertNull(prefs.getString("parts.$service.$room", null))
        } finally {
            barrier.release.countDown()
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
        outbox.compose(service, room, "new editing after clear", emptyList())
        assertEquals("new editing after clear", prefs.getString("draft.$service.$room", null))
    }

    @Test
    fun pendingDeliveryCheckIsReadOnlyAcrossRetryAndHeldPhases() {
        val readOnly =
            ChatOutbox(
                object : SharedPreferences by prefs {
                    override fun edit(): SharedPreferences.Editor =
                        error("read-only check wrote state")
                },
            )
        assertFalse(readOnly.hasPendingDelivery())
        val id = "phase-fixture"
        for ((phase, paused, busy) in
            listOf(
                Triple("queued", false, true),
                Triple("unknown", false, true),
                Triple("sending", false, true),
                Triple("held", false, false),
                Triple("failed", false, false),
                Triple("queued", true, false),
                Triple("unknown", true, false),
                Triple("sending", true, false),
            )) {
            val record = request(id).put("_delivery", phase).put("_paused", paused)
            prefs.edit().putString(key(id), record.toString()).commit()
            val before = prefs.all.toMap()
            assertEquals("phase=$phase paused=$paused", busy, readOnly.hasPendingDelivery())
            assertEquals(before, prefs.all)
        }
        prefs.edit().putString(key(id), request(id).toString()).commit()
        assertTrue(readOnly.hasPendingDelivery())
        prefs
            .edit()
            .putString(key(id), request(id).put("error", "legacy error").toString())
            .commit()
        assertFalse(readOnly.hasPendingDelivery())
    }

    @Test
    fun pendingDeliveryIncludesActiveAttemptsEvenWhenPausedAndBlocked() {
        val id = enqueue()
        val attempt = claim(id)
        assertTrue(outbox.hasPendingDelivery())
        assertTrue(outbox.cancel(service, room, id).done)
        assertTrue(stored(id)!!.getBoolean("_paused"))
        assertTrue(outbox.hasPendingDelivery())
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        failing.failNextCommit()
        assertThrows(IllegalStateException::class.java) { guarded.cancel(service, room, id) }
        val before = prefs.all.toMap()
        assertTrue(guarded.hasPendingDelivery())
        assertEquals(before, prefs.all)
        guarded.finish(attempt, accepted = true)
        assertFalse(guarded.hasPendingDelivery())
    }

    @Test
    fun pendingDeliveryExcludesBlockedRetryUntilAnExplicitRetrySucceeds() {
        val id = enqueue()
        val failing = CommitFalseAfterWrite(prefs)
        val guarded = ChatOutbox(failing)
        failing.failNextCommit()
        assertThrows(IllegalStateException::class.java) { guarded.cancel(service, room, id) }
        assertEquals("queued", stored(id)!!.getString("_delivery"))
        assertFalse(guarded.hasPendingDelivery())
        assertTrue(guarded.retry(service, room, id).done)
        assertTrue(guarded.hasPendingDelivery())
        val attempt = claim(id)
        failing.failNextCommit()
        assertThrows(IllegalStateException::class.java) { guarded.cancel(service, room, id) }
        guarded.finish(attempt, accepted = false, error = "unknown receipt")
        assertEquals("unknown", stored(id)!!.getString("_delivery"))
        assertTrue(stored(id)!!.getBoolean("_uncertain"))
        val before = prefs.all.toMap()
        assertFalse(guarded.hasPendingDelivery())
        assertEquals(before, prefs.all)
    }

    @Test
    fun pendingDeliveryIgnoresOtherPreferenceStoresAndNonOutboxKeys() {
        val otherPrefs = context.getSharedPreferences("other-outbox-" + UUID.randomUUID(), 0)
        val other = ChatOutbox(otherPrefs)
        val message = request()
        val id = message.getString("id")
        other.enqueue(service, message, clearDraft = false)
        val attempt = requireNotNull(other.claim(key(id), server))
        try {
            prefs.edit().putString("draft.$service.$room", "not JSON").commit()
            assertFalse(outbox.hasPendingDelivery())
            assertTrue(other.hasPendingDelivery())
            // An identical preference key is not this store's active attempt without its token.
            val held = request(id).put("_delivery", "held")
            prefs.edit().putString(key(id), held.toString()).commit()
            assertFalse(outbox.hasPendingDelivery())
            enqueue()
            assertTrue(outbox.hasPendingDelivery())
        } finally {
            other.finish(attempt, accepted = true)
            otherPrefs.edit().clear().commit()
        }
    }

    @Test
    fun pendingDeliveryRejectsDamagedRecordsInsteadOfReportingIdle() {
        val id = "damaged-fixture"
        for (raw in
            listOf("not JSON", "{}", request(id).put("_delivery", "unexpected").toString())) {
            prefs.edit().putString(key(id), raw).commit()
            val before = prefs.all.toMap()
            assertThrows(Exception::class.java) { outbox.hasPendingDelivery() }
            assertEquals(before, prefs.all)
        }
        prefs.edit().putInt(key(id), 1).commit()
        val before = prefs.all.toMap()
        assertThrows(IllegalStateException::class.java) { outbox.hasPendingDelivery() }
        assertEquals(before, prefs.all)
    }

    @Test
    fun transportRequestDoesNotExposeDraftSnapshotsOrLocalAttemptMetadata() {
        val message =
            request()
                .put("_draft_text", "private draft snapshot")
                .put(
                    "_draft_parts",
                    JSONArray().put(chatJson("type" to "at", "id" to "draft-role")),
                )
        val id = enqueue(message)
        val attempt = claim(id)
        assertEquals(id, attempt.request.getString("id"))
        assertEquals(
            message.getJSONArray("parts").toString(),
            attempt.request.getJSONArray("parts").toString(),
        )
        assertTrue(attempt.request.keys().asSequence().none { it.startsWith("_") || it == "error" })
        assertEquals("private draft snapshot", stored(id)!!.getString("_draft_text"))
    }

    @Test
    fun wrongRoomOrChangedServerCannotTakeOwnershipOfQueuedMessage() {
        val id = enqueue()
        assertThrows(IllegalStateException::class.java) { outbox.cancel(service, "other-room", id) }
        assertNotNull(stored(id))
        assertNull(outbox.claim(key(id), "different-server"))
        assertEquals("send_held", current(id).getString("status"))
        assertNull(outbox.claim(key(id), server))
    }
}
