package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NativeChatExportTest {
    @get:Rule val directory = TemporaryFolder()

    private class ReachedModelBoundary : RuntimeException()

    private class IsolatedContext(base: Context, private val root: File) : ContextWrapper(base) {
        @Volatile var profileRead: (() -> Unit)? = null

        override fun getFilesDir() = File(root, "files").apply { mkdirs() }

        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val preferences = super.getSharedPreferences("export-${root.name}-$name", mode)
            if (name != "chat-profiles-v1") return preferences
            return object : SharedPreferences by preferences {
                override fun getString(key: String?, defValue: String?): String? {
                    if (key == "profiles") profileRead?.invoke()
                    return preferences.getString(key, defValue)
                }
            }
        }
    }

    private inner class Fixture(val gate: ChatMaintenanceGate = ChatMaintenanceGate()) :
        AutoCloseable {
        val context =
            IsolatedContext(ApplicationProvider.getApplicationContext(), directory.newFolder())
        val native =
            NativeChatService::class
                .java
                .getDeclaredConstructor(
                    Context::class.java,
                    ChatMaintenanceGate::class.java,
                    Boolean::class.javaPrimitiveType,
                )
                .apply { isAccessible = true }
                .newInstance(context, gate, false)
        val store = native.store
        val role = store.tx {
            store.edit("role", chatJson("name" to "export test", "external" to true))
        }
        val room = role.getString("room")
        val audio = store.upload(byteArrayOf(1, 2, 3), "probe.wav", "audio/wav").getString("id")

        @Suppress("UNCHECKED_CAST")
        fun transcriptions() =
            NativeChatService::class
                .java
                .getDeclaredField("transcriptions")
                .apply { isAccessible = true }
                .get(native) as Map<String, ChatTurnRequest>

        fun bots() =
            NativeChatService::class
                .java
                .getDeclaredField("bots")
                .apply { isAccessible = true }
                .get(native) as ChatOneBot

        override fun close() {
            context.profileRead = null
            bots().pauseMaintenance()
            (NativeChatService::class
                    .java
                    .getDeclaredField("workers")
                    .apply { isAccessible = true }
                    .get(native) as ExecutorService)
                .shutdownNow()
            store.db.close()
        }
    }

    @Test
    fun directNativeTranscriptionIsBusyEvenWithoutTheHttpRequestMap() {
        Fixture().use { fixture ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val probe = AtomicBoolean(true)
            val turn = ChatTurnRequest {
                if (probe.get()) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    throw ReachedModelBoundary()
                }
            }
            val executor = Executors.newSingleThreadExecutor()
            try {
                val transcription =
                    executor.submit<String> {
                        fixture.native.transcribe(fixture.room, fixture.audio, turn)
                    }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                assertTrue(fixture.transcriptions().isEmpty())
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    fixture.native.pauseForExport()
                }
                assertFalse(transcription.isDone)
                assertEquals(0L, fixture.gate.openedRevision)
                release.countDown()
                val failure =
                    assertThrows(ExecutionException::class.java) {
                        transcription.get(5, TimeUnit.SECONDS)
                    }
                assertTrue(failure.cause is ReachedModelBoundary)
                probe.set(false)
                turn.checkActive() // Rejected export never cancelled this direct request.
            } finally {
                release.countDown()
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun httpTranscriptionRemainsActiveWhenExportIsRejected() {
        Fixture().use { fixture ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            fixture.context.profileRead = {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                throw ReachedModelBoundary()
            }
            val executor = Executors.newSingleThreadExecutor()
            try {
                val request =
                    executor.submit<ByteArray> {
                        fixture.native.request(
                            "transcribe",
                            chatJson(
                                    "room" to fixture.room,
                                    "file" to fixture.audio,
                                    "request" to "http-probe",
                                )
                                .toString()
                                .toByteArray(),
                            "application/json",
                            "",
                        )
                    }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val active = requireNotNull(fixture.transcriptions()["http-probe"])
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    fixture.native.pauseForExport()
                }
                active.checkActive()
                assertFalse(request.isDone)
                assertEquals(0L, fixture.gate.openedRevision)
                release.countDown()
                val failure =
                    assertThrows(ExecutionException::class.java) {
                        request.get(5, TimeUnit.SECONDS)
                    }
                assertTrue(failure.cause is ReachedModelBoundary)
                assertTrue(fixture.transcriptions().isEmpty())
            } finally {
                release.countDown()
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun remoteClientTranscriptionSurvivesRejectedExportWithoutACancelRequest(): Unit = runBlocking {
        Fixture(ChatMaintenanceGate.shared).use { fixture ->
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5_000
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val responder = Executors.newSingleThreadExecutor()
                val host = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                val client = RoleChatClient(fixture.context, host)
                client.open(fixture.room)
                client.compose("keep my draft")
                RoleChatClient::class
                    .java
                    .getDeclaredField("endpoint")
                    .apply { isAccessible = true }
                    .set(
                        client,
                        ChatEndpoint("test-server", "http://127.0.0.1:${server.localPort}", ""),
                    )
                val response = responder.submit {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        val requestLine = input.readLine()
                        var length = 0
                        while (true) {
                            val line = input.readLine() ?: error("request headers truncated")
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true))
                                length = line.substringAfter(':').trim().toInt()
                        }
                        repeat(length) { check(input.read() >= 0) }
                        check(requestLine.startsWith("POST /v1/transcribe "))
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        val body = """{"text":"remote transcript"}""".toByteArray()
                        socket.getOutputStream().apply {
                            write(
                                "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                    .toByteArray(),
                            )
                            write(body)
                            flush()
                        }
                    }
                }
                val transcription = async(Dispatchers.Default) { client.transcribe(fixture.audio) }
                try {
                    withContext(Dispatchers.IO) { assertTrue(entered.await(5, TimeUnit.SECONDS)) }
                    assertThrows(ChatMaintenanceBusyException::class.java) {
                        fixture.native.pauseForExport()
                    }
                    assertTrue(transcription.isActive)
                    assertEquals("keep my draft", client.draft)
                    release.countDown()
                    assertEquals("remote transcript", withTimeout(5_000) { transcription.await() })
                    response.get(5, TimeUnit.SECONDS)
                    server.soTimeout = 200
                    // A rejected export must never issue /cancel-transcription to the server.
                    assertThrows(SocketTimeoutException::class.java) { server.accept().close() }
                } finally {
                    release.countDown()
                    transcription.cancel()
                    client.close()
                    host.cancel()
                    responder.shutdownNow()
                }
            }
        }
    }

    @Test
    fun suspendedOneBotActionKeepsItsLeaseWithoutCancellationOnExport(): Unit = runBlocking {
        Fixture().use { fixture ->
            val acknowledged = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val action = launch {
                fixture.bots().remoteAction(
                    fixture.role.getString("id"),
                    "get_status",
                    chatJson(),
                ) {
                    acknowledged.complete(Unit)
                    release.await()
                }
            }
            try {
                withTimeout(5_000) { acknowledged.await() }
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    fixture.native.pauseForExport()
                }
                assertTrue(action.isActive)
                release.complete(Unit)
                withTimeout(5_000) { action.join() }
                assertFalse(action.isCancelled)
                fixture.native.pauseForExport().use { it.checkpoint() }
            } finally {
                release.complete(Unit)
                action.cancel()
            }
        }
    }

    @Test
    fun pendingReceptionAndQueuedOneBotEventsPreventExportWithoutMutation() {
        Fixture().use { fixture ->
            fixture.store.tx {
                fixture.store.exec(
                    "INSERT INTO reception VALUES('pending',?,123,NULL)",
                    fixture.room,
                )
            }
            assertThrows(ChatMaintenanceBusyException::class.java) {
                fixture.native.pauseForExport()
            }
            assertEquals(1, fixture.store.rows("SELECT * FROM reception").size)
            fixture.store.tx {
                fixture.store.exec("DELETE FROM reception WHERE event='pending'")
                fixture.store.exec(
                    "INSERT INTO bot_queue VALUES('pending',?,'queued')",
                    fixture.role.getString("id"),
                )
            }
            assertThrows(ChatMaintenanceBusyException::class.java) {
                fixture.native.pauseForExport()
            }
            assertEquals(
                "queued",
                fixture.store.get("SELECT state FROM bot_queue").getString("state"),
            )
            assertFalse(fixture.gate.isPaused)
            assertEquals(0L, fixture.gate.openedRevision)
        }
    }

    @Test
    fun exportPermitCanReopenOriginalDataButCannotInstallRestoredData() {
        Fixture().use { fixture ->
            val identity = fixture.store.id
            fixture.native.pauseForExport().use { session ->
                session.closeDatabase()
                assertThrows(IllegalStateException::class.java) { session.reload(restored = true) }
                assertTrue(fixture.gate.isPaused)
                assertThrows(IllegalStateException::class.java) { session.resume() }
                session.reload(restored = false)
            }
            assertEquals(identity, fixture.store.id)
            assertEquals(1L, fixture.gate.epoch)
            assertEquals(1L, fixture.gate.openedRevision)
            assertTrue(fixture.store.blob(fixture.audio).isFile)
        }
    }
}
