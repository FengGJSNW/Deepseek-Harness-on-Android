package dev.deepseek.mobile

import java.io.Closeable
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.*
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/** Disposable, pinned loopback HTTPS endpoint. Exercises the real DSHA provider/stream decoder. */
internal class RoleChatTestModel(
    private val completionHandler: ((JSONObject, Int) -> JSONObject?)? = null,
) : Closeable {
    private val previousSocket = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val previousVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    private val server: SSLServerSocket
    val retrievalPaths = java.util.concurrent.CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<JSONArray>()
    val chatPaths = CopyOnWriteArrayList<String>()
    val imageEdits = CopyOnWriteArrayList<ByteArray>()
    val generatedPng =
        android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAFAAAAA4CAIAAADl1OjNAAAAc0lEQVR4nOXOQQEAIBCAMKStOYxhWVucD5Zga99DicRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjMRIjL8D0x5EPAH3UGez4gAAAABJRU5ErkJggg==",
            android.util.Base64.DEFAULT,
        )
    val address: String
        get() = "https://127.0.0.1:" + server.localPort

    init {
        val cert =
            okhttp3.tls.HeldCertificate.Builder()
                .commonName("DSHA loopback test")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverTls = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(cert).build()
        server =
            serverTls
                .sslContext()
                .serverSocketFactory
                .createServerSocket(
                    0,
                    10,
                    InetAddress.getByName("127.0.0.1"),
                ) as SSLServerSocket
        val client =
            okhttp3.tls.HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate)
                .addPlatformTrustedCertificates()
                .build()
        HttpsURLConnection.setDefaultSSLSocketFactory(client.sslSocketFactory())
        thread(isDaemon = true, name = "test-chat-provider") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    runCatching { respond(it) }
                        .onFailure { e -> android.util.Log.e("IMFixture", "HTTPS request", e) }
                }
            }
        }
    }

    private fun respond(socket: Socket) {
        socket.soTimeout = 8000
        val input = socket.getInputStream().buffered()
        fun line(): String {
            val bytes = java.io.ByteArrayOutputStream()
            while (bytes.size() < 16000) {
                val b = input.read()
                if (b < 0 || b == 10) break
                if (b != 13) bytes.write(b)
            }
            return bytes.toString("UTF-8")
        }
        val path = line().substringAfter(" ").substringBefore(" ")
        var length = 0
        while (true) {
            val h = line()
            if (h.isEmpty()) break
            if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt()
        }
        val body = ByteArray(length)
        java.io.DataInputStream(input).readFully(body)
        if (path.endsWith("/images/edits") || path.endsWith("/audio/speech")) {
            val (mime, bytes) =
                if (path.endsWith("/images/edits")) {
                    imageEdits += body
                    val data =
                        android.util.Base64.encodeToString(
                            generatedPng,
                            android.util.Base64.NO_WRAP,
                        )
                    "application/json" to
                        chatJson("data" to JSONArray().put(chatJson("b64_json" to data)))
                            .toString()
                            .toByteArray()
                } else {
                    val audio =
                        java.nio.ByteBuffer.allocate(1644).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    audio
                        .put("RIFF".toByteArray())
                        .putInt(1636)
                        .put("WAVEfmt ".toByteArray())
                        .putInt(16)
                        .putShort(1)
                        .putShort(1)
                        .putInt(8000)
                        .putInt(16000)
                        .putShort(2)
                        .putShort(16)
                        .put("data".toByteArray())
                        .putInt(1600)
                    "audio/wav" to audio.array()
                }
            socket.getOutputStream().apply {
                write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: " +
                            mime +
                            "\r\nContent-Length: " +
                            bytes.size +
                            "\r\nConnection: close\r\n\r\n")
                        .toByteArray(),
                )
                write(bytes)
                flush()
            }
            return
        }
        val posted = JSONObject(body.toString(Charsets.UTF_8))
        if (path.endsWith("/embeddings") || path.endsWith("/rerank")) {
            retrievalPaths.add(path)
            val json =
                if (path.endsWith("/embeddings"))
                    chatJson(
                        "data" to
                            JSONArray()
                                .put(
                                    chatJson(
                                        "embedding" to
                                            JSONArray(
                                                listOf(
                                                    1.0,
                                                    if (posted.optString("input").contains("列车"))
                                                        1.0
                                                    else 0.0,
                                                ),
                                            ),
                                    ),
                                ),
                    )
                else
                    chatJson(
                        "results" to
                            JSONArray().put(chatJson("index" to 0, "relevance_score" to 0.99)),
                    )
            val bytes = json.toString().toByteArray()
            socket.getOutputStream().apply {
                write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " +
                            bytes.size +
                            "\r\nConnection: close\r\n\r\n")
                        .toByteArray(),
                )
                write(bytes)
                flush()
            }
            return
        }
        val messages = posted.getJSONArray("messages")
        chatPaths.add(path)
        requests.add(messages)
        completionHandler?.invoke(posted, requests.size)?.let { response ->
            streamCompletion(socket, response)
            return
        }
        val streamPhoto = messages.toString().contains("发送站台照片")
        val statement =
            if (messages.toString().contains("消息包装验收")) {
                chatJson(
                        "message" to
                            JSONArray()
                                .put(
                                    chatJson(
                                        "type" to "text",
                                        "data" to chatJson("text" to "第一句正确显示。"),
                                    ),
                                )
                                .put(
                                    chatJson(
                                        "type" to "text",
                                        "data" to chatJson("text" to "第二句也保留。"),
                                    ),
                                ),
                    )
                    .toString()
            } else if (messages.toString().contains("事件格式验收")) {
                chatJson(
                        "time" to 1795649539,
                        "self_id" to 10001,
                        "user_id" to 10001,
                        "post_type" to "message",
                        "message_type" to "private",
                        "message" to
                            JSONArray()
                                .put(
                                    chatJson(
                                        "type" to "text",
                                        "data" to chatJson("text" to "事件正文正确显示"),
                                    ),
                                ),
                        "raw_message" to "不应重复显示的原始字段",
                    )
                    .toString()
            } else if (messages.toString().contains("自拍验收角色")) {
                val types =
                    if (
                        messages
                            .getJSONObject(messages.length() - 1)
                            .optString("content")
                            .contains("新自拍和语音")
                    )
                        listOf("generate_image", "generate_voice")
                    else listOf("generate_image")
                chatJson(
                        "messages" to
                            JSONArray(
                                types.map { kind ->
                                    JSONArray()
                                        .put(
                                            chatJson(
                                                "type" to kind,
                                                "data" to chatJson("text" to "站台问候"),
                                            ),
                                        )
                                },
                            ),
                    )
                    .toString()
            } else if (messages.toString().contains("验收回声")) {
                val latest =
                    JSONObject(messages.getJSONObject(messages.length() - 1).getString("content"))
                val media =
                    latest.items("message").filter {
                        it.optString("type") in listOf("record", "image", "file")
                    }
                if (media.isEmpty()) "Hello, 用户"
                else
                    chatJson(
                            "messages" to
                                JSONArray()
                                    .put(
                                        JSONArray()
                                            .put(
                                                chatJson(
                                                    "type" to "text",
                                                    "data" to chatJson("text" to "收到原件"),
                                                ),
                                            ),
                                    )
                                    .put(JSONArray(media)),
                        )
                        .toString()
            } else if (streamPhoto) "这张照片拍于站台，下一班列车马上就到。"
            else if (messages.toString().contains("到站了吗")) {
                if (messages.toString().contains("我先去站台看看")) "我也到了，在二号站台见。" else "我先去站台看看。"
            } else "记住了，我们检票时再用。"
        val out = socket.getOutputStream().bufferedWriter()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
        if (messages.toString().contains("工具连发验收")) {
            check(
                posted.items("tools").any {
                    it.optJSONObject("function")?.optString("name") == "send_message"
                },
            )
            val calls =
                JSONArray(
                    (0..1).map { i ->
                        chatJson(
                            "index" to i,
                            "id" to "send-" + i,
                            "type" to "function",
                            "function" to
                                chatJson(
                                    "name" to "send_message",
                                    "arguments" to
                                        chatJson(
                                                "message" to
                                                    JSONArray()
                                                        .put(
                                                            chatJson(
                                                                "type" to "text",
                                                                "data" to
                                                                    chatJson("text" to "工具回复 " + i),
                                                            ),
                                                        ),
                                            )
                                            .toString(),
                                ),
                        )
                    },
                )
            val frame =
                chatJson(
                    "choices" to
                        JSONArray()
                            .put(
                                chatJson(
                                    "delta" to chatJson("tool_calls" to calls),
                                    "finish_reason" to "tool_calls",
                                ),
                            ),
                    "usage" to
                        chatJson(
                            "prompt_tokens" to 20,
                            "completion_tokens" to 11,
                            "total_tokens" to 31,
                        ),
                )
            out.write("data: " + frame + "\n\ndata: [DONE]\n\n")
            out.flush()
            return
        }
        for (part in statement.chunked(4)) {
            val delta =
                chatJson(
                    "choices" to JSONArray().put(chatJson("delta" to chatJson("content" to part))),
                )
            out.write("data: " + delta + "\n\n")
            out.flush()
            Thread.sleep(if (streamPhoto) 950L else 8L)
        }
        val end =
            chatJson(
                "choices" to
                    JSONArray().put(chatJson("delta" to JSONObject(), "finish_reason" to "stop")),
            )
        out.write("data: " + end + "\n\ndata: [DONE]\n\n")
        out.flush()
    }

    /** Converts a normal non-streaming chat-completion fixture to the provider's SSE contract. */
    private fun streamCompletion(socket: Socket, response: JSONObject) {
        val choice = response.optJSONArray("choices")?.optJSONObject(0)
            ?: error("回环模型响应缺少 choices[0]")
        val message = choice.optJSONObject("message") ?: error("回环模型响应缺少 message")
        val delta = JSONObject()
        if (!message.isNull("content")) delta.put("content", message.opt("content"))
        message.optJSONArray("tool_calls")?.let { calls ->
            delta.put(
                "tool_calls",
                JSONArray((0 until calls.length()).map { index ->
                    val call = calls.getJSONObject(index)
                    val function = call.getJSONObject("function")
                    val arguments = function.opt("arguments")
                    JSONObject()
                        .put("index", call.optInt("index", index))
                        .put("id", call.optString("id", "luna-call-$index"))
                        .put("type", call.optString("type", "function"))
                        .put(
                            "function",
                            JSONObject()
                                .put("name", function.getString("name"))
                                .put(
                                    "arguments",
                                    if (arguments is String) arguments else arguments?.toString().orEmpty(),
                                ),
                        )
                }),
            )
        }
        val calls = message.optJSONArray("tool_calls")
        val frame =
            JSONObject()
                .put(
                    "choices",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("delta", delta)
                                .put(
                                    "finish_reason",
                                    choice.optString(
                                        "finish_reason",
                                        if (calls != null && calls.length() > 0) "tool_calls" else "stop",
                                    ),
                                ),
                        ),
                )
        response.optJSONObject("usage")?.let { frame.put("usage", it) }
        socket.getOutputStream().bufferedWriter().use { out ->
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
            out.write("data: $frame\n\ndata: [DONE]\n\n")
            out.flush()
        }
    }

    override fun close() {
        server.close()
        HttpsURLConnection.setDefaultSSLSocketFactory(previousSocket)
        HttpsURLConnection.setDefaultHostnameVerifier(previousVerifier)
    }
}
