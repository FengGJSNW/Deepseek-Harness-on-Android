package dev.deepseek.mobile

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class ChatOneBotDownloadTest {
    private fun withServer(block: (String, ServerSocket, OkHttpClient) -> Unit) {
        val client = OkHttpClient()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            try {
                block("http://127.0.0.1:${server.localPort}/media", server, client)
            } finally {
                client.dispatcher.cancelAll()
                client.dispatcher.executorService.shutdownNow()
                client.connectionPool.evictAll()
            }
        }
    }

    private fun Socket.readHeaders() {
        soTimeout = 5000
        val input = getInputStream().bufferedReader()
        while (!input.readLine().isNullOrEmpty()) Unit
    }

    @Test
    fun cancellationClosesStalledHeadersAndBodyBeforeTransportTimeout() {
        for (sendHeaders in listOf(false, true)) {
            withServer { url, server, client ->
                val worker = Executors.newSingleThreadExecutor()
                val cancelled = AtomicBoolean(false)
                try {
                    val download =
                        worker.submit<ByteArray> {
                            downloadChatOneBotMedia(client, url, 1024) {
                                if (cancelled.get()) throw CancellationException("cancelled")
                            }
                        }
                    server.accept().use { socket ->
                        socket.readHeaders()
                        if (sendHeaders) {
                            socket.getOutputStream().apply {
                                write(
                                    "HTTP/1.1 200 OK\r\nContent-Length: 1024\r\n\r\nx"
                                        .toByteArray(),
                                )
                                flush()
                            }
                        }
                        cancelled.set(true)
                        val error =
                            assertThrows(java.util.concurrent.ExecutionException::class.java) {
                                download.get(2, TimeUnit.SECONDS)
                            }
                        assertTrue(error.cause is CancellationException)
                        // The action returning is insufficient: the HTTP socket must also close.
                        socket.soTimeout = 2000
                        try {
                            assertEquals(-1, socket.getInputStream().read())
                        } catch (_: java.net.SocketException) {
                            // Closing an unread response can send RST instead of FIN on Windows.
                        }
                    }
                } finally {
                    worker.shutdownNow()
                }
            }
        }
    }

    @Test
    fun bodyWithoutContentLengthStillHonorsRemainingBatchBudget() =
        withServer { url, server, client ->
            val ready = CountDownLatch(1)
            val responder = Executors.newSingleThreadExecutor()
            try {
                val response = responder.submit {
                    server.accept().use { socket ->
                        socket.readHeaders()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n12345".toByteArray())
                            flush()
                        }
                        ready.countDown()
                    }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    downloadChatOneBotMedia(client, url, 4) {}
                }
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                response.get(2, TimeUnit.SECONDS)
            } finally {
                responder.shutdownNow()
            }
        }

    @Test
    fun exactBudgetBodyIsDeliveredIntact() = withServer { url, server, client ->
        val responder = Executors.newSingleThreadExecutor()
        try {
            val response = responder.submit {
                server.accept().use { socket ->
                    socket.readHeaders()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n1234".toByteArray())
                        flush()
                    }
                }
            }
            assertArrayEquals("1234".toByteArray(), downloadChatOneBotMedia(client, url, 4) {})
            response.get(2, TimeUnit.SECONDS)
        } finally {
            responder.shutdownNow()
        }
    }
}
