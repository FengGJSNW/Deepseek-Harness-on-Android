package dev.deepseek.mobile

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Loopback failure arrives after navigation; it must not replace the new room's state. */
class ChatRefreshNavigationTest {
    @Test fun lateFailureBelongsToTheRoomThatStartedIt() = exercise(navigate = true)

    @Test fun currentRoomFailureStillReportsDisconnection() = exercise(navigate = false)

    private fun exercise(navigate: Boolean) = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = base.getSharedPreferences("chat-refresh-test-" + UUID.randomUUID(), 0)
        val context =
            object : ContextWrapper(base) {
                override fun getSharedPreferences(name: String, mode: Int) =
                    if (name == "role-chat-client") prefs
                    else super.getSharedPreferences(name, mode)
            }
        val service = UUID.randomUUID().toString()
        val failNextRevision = AtomicBoolean(false)
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val owner = SupervisorJob()
        val scope = CoroutineScope(owner + Dispatchers.Main.immediate)
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker =
                thread(isDaemon = true, name = "chat-refresh-fixture") {
                    while (!server.isClosed) {
                        val socket = runCatching { server.accept() }.getOrNull() ?: break
                        socket.use {
                            runCatching {
                                socket.soTimeout = 5000
                                val reader = socket.getInputStream().bufferedReader()
                                val path =
                                    reader.readLine().substringAfter(' ').substringBefore(' ')
                                while (!reader.readLine().isNullOrEmpty()) Unit
                                val fails =
                                    path == "/v1/revision" && failNextRevision.getAndSet(false)
                                if (fails) {
                                    blocked.countDown()
                                    check(release.await(5, TimeUnit.SECONDS))
                                }
                                val body =
                                    when {
                                            fails -> chatJson("error" to "old request failed")
                                            path == "/v1/health" ->
                                                chatJson("protocol" to 1, "service" to service)
                                            path == "/v1/revision" -> chatJson("revision" to 1)
                                            else -> chatJson()
                                        }
                                        .toString()
                                        .toByteArray()
                                val status = if (fails) "500 Internal Server Error" else "200 OK"
                                socket.getOutputStream().apply {
                                    write(
                                        ("HTTP/1.1 $status\r\nContent-Type: application/json\r\n" +
                                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(),
                                    )
                                    write(body)
                                    flush()
                                }
                            }
                        }
                    }
                }
            try {
                prefs
                    .edit()
                    .putString("active", service)
                    .putStringSet("endpoints", setOf(service))
                    .putString("url.$service", "http://127.0.0.1:${server.localPort}")
                    .putString("room.$service", "old")
                    .commit()
                val client = withContext(Dispatchers.Main) { RoleChatClient(context, scope) }
                client.refresh()
                withContext(Dispatchers.Main) { assertTrue(client.online) }
                failNextRevision.set(true)
                val request = scope.launch { client.refresh() }
                withContext(Dispatchers.IO) { assertTrue(blocked.await(5, TimeUnit.SECONDS)) }
                withContext(Dispatchers.Main) {
                    if (navigate) client.open("new")
                    client.compose("preserve this draft")
                }
                release.countDown()
                withTimeout(5000) { request.join() }
                withContext(Dispatchers.Main) {
                    assertEquals(if (navigate) "new" else "old", client.room)
                    assertEquals("preserve this draft", client.draft)
                    assertEquals(navigate, client.online)
                    if (navigate) assertEquals("", client.status)
                    else assertTrue(client.status.contains("old request failed"))
                }
                client.refresh()
                withContext(Dispatchers.Main) { assertTrue(client.online) }
            } finally {
                release.countDown()
                owner.cancelAndJoin()
                server.close()
                withContext(Dispatchers.IO) { worker.join(2000) }
                prefs.edit().clear().commit()
            }
        }
    }
}
