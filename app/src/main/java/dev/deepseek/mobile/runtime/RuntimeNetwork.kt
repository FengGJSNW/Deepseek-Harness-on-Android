package dev.deepseek.mobile.runtime

import android.util.Base64
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/** Outgoing TCP broker for one VM. No filesystem, App tools, Shell or Root entry points. */
internal class RuntimeNetwork(
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
    private val send: (JSONObject) -> Unit,
    private val publicOnly: Boolean = false,
    private val publicDnsFallback: () -> Boolean = { false },
    private val proxyPort: () -> Int?,
) {
    private data class Stream(val socket: Socket, val queue: Channel<ByteArray>, val job: Job)

    private val streams = ConcurrentHashMap<Int, Stream>()
    private val dnsCache = LinkedHashMap<String, Pair<Long, List<ByteArray>>>()

    private fun externalDns(host: String): List<ByteArray> {
        check(allowed() && publicDnsFallback())
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(dnsCache) {
            dnsCache[host]?.let { if (it.first > now) return it.second }
            dnsCache.remove(host)
        }
        val encoded = java.net.URLEncoder.encode(host, "UTF-8")
        val connection = java.net.URL("https://dns.google/resolve?name=$encoded&type=A")
            .openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != 200) throw java.io.IOException("Public DNS request failed")
            val bytes = connection.inputStream.use { it.readNBytesLimited(32768) }
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            when (json.optInt("Status", -1)) {
                0 -> Unit
                3 -> throw java.net.UnknownHostException(host)
                else -> throw java.io.IOException("Public DNS returned an error")
            }
            val answers = json.optJSONArray("Answer") ?: org.json.JSONArray()
            val accepted = mutableListOf<ByteArray>()
            var ttl = 60L
            for (i in 0 until minOf(answers.length(), 64)) {
                val row = answers.optJSONObject(i) ?: continue
                if (row.optInt("type") != 1) continue
                val address = parseIpv4Literal(row.optString("data")) ?: continue
                if (!publicIpv4(address) || java.net.NetworkInterface.getByInetAddress(java.net.InetAddress.getByAddress(address)) != null) continue
                accepted.add(address)
                ttl = minOf(ttl, row.optLong("TTL", 0).coerceIn(0, 60))
            }
            check(allowed() && publicDnsFallback())
            if (accepted.isNotEmpty() && ttl > 0) synchronized(dnsCache) {
                if (dnsCache.size >= 64) dnsCache.remove(dnsCache.keys.first())
                dnsCache[host] = (now + ttl * 1000) to accepted
            }
            return accepted.take(16)
        } finally { connection.disconnect() }
    }

    private fun java.io.InputStream.readNBytesLimited(max: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            check(output.size() + n <= max) { "Public DNS response too large" }
            output.write(buffer, 0, n)
        }
        return output.toByteArray()
    }

    private fun frame(type: Int, id: Int, body: ByteArray) =
        ByteBuffer.allocate(5 + body.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(type.toByte())
            .putInt(id)
            .put(body)
            .array()

    private fun emit(bytes: ByteArray) =
        send(
            JSONObject()
                .put("type", "network")
                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)),
        )

    private fun credit(id: Int) =
        emit(frame(3, id, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(32).array()))

    fun open() {
        credit(0)
    }

    fun receive(encoded: String) {
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        require(bytes.size in 5..131072)
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = data.get().toInt() and 255
        val id = data.int
        if (!allowed()) {
            close(id, 0x48)
            return
        }
        when (type) {
            1 -> {
                if (
                    id <= 0 ||
                        streams.containsKey(id) ||
                        streams.size >= 32 ||
                        bytes.size < 9 ||
                        bytes[5].toInt() != 1
                ) {
                    close(id, 0x41)
                    return
                }
                data.get()
                val port = data.short.toInt() and 65535
                val host = String(bytes, 8, bytes.size - 8, Charsets.UTF_8)
                require(
                    host.length in 1..253 &&
                        host.none { it.isWhitespace() || it == '\u0000' } &&
                        port > 0,
                )
                val socket = Socket()
                val queue = Channel<ByteArray>(32)
                val job =
                    scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                        try {
                            check(allowed())
                            val destination =
                                if (
                                    host == dev.deepseek.mobile.proxy.MihomoManager.guestProxyHost
                                ) {
                                    check(proxyPort() == port) { "当前代理未启用" }
                                    "127.0.0.1"
                                } else host
                            val endpoint =
                                if (publicOnly) {
                                    val address =
                                        java.net.InetAddress.getAllByName(destination).firstOrNull {
                                            publicIpv4(it.address) &&
                                                java.net.NetworkInterface.getByInetAddress(it) ==
                                                    null
                                        } ?: error("Sandbox 仅可连接公网 IPv4 地址")
                                    InetSocketAddress(address, port)
                                } else InetSocketAddress(destination, port)
                            socket.connect(endpoint, 15000)
                            socket.tcpNoDelay = true
                            socket.soTimeout = 1000
                            coroutineScope {
                                val writer = launch {
                                    var received = 0
                                    for (chunk in queue) {
                                        check(allowed())
                                        socket.getOutputStream().write(chunk)
                                        if (++received % 16 == 0) credit(id)
                                    }
                                }
                                try {
                                    val buffer = ByteArray(16384)
                                    while (isActive && allowed()) {
                                        val n =
                                            try {
                                                socket.getInputStream().read(buffer)
                                            } catch (_: java.net.SocketTimeoutException) {
                                                continue
                                            }
                                        if (n < 0 || !allowed()) break
                                        emit(frame(2, id, buffer.copyOf(n)))
                                    }
                                } finally {
                                    writer.cancel()
                                    queue.close()
                                    socket.close()
                                }
                            }
                        } catch (error: Exception) {
                            if (dev.deepseek.mobile.BuildConfig.DEBUG && error !is CancellationException) {
                                val reason = if (error is IllegalStateException) error.message else error.javaClass.simpleName
                                android.util.Log.d("DSHA-Network", "Guest TCP connection closed: $reason")
                            }
                        } finally {
                            close(id, 3)
                        }
                    }
                streams[id] = Stream(socket, queue, job)
                job.start()
            }
            2 -> {
                val stream = streams[id] ?: return
                if (!stream.queue.trySend(bytes.copyOfRange(5, bytes.size)).isSuccess)
                    close(id, 0x49)
            }
            4 -> close(id, 2)
        }
    }

    suspend fun dns(encoded: String): String =
        withContext(Dispatchers.IO) {
            check(allowed()) { "Sandbox network is disabled" }
            val query = Base64.decode(encoded, Base64.DEFAULT)
            if (dev.deepseek.mobile.BuildConfig.DEBUG)
                android.util.Log.d("DSHA-Network", "Guest DNS query received (${query.size} bytes)")
            require(query.size in 17..4096)
            val input = java.nio.ByteBuffer.wrap(query).order(java.nio.ByteOrder.BIG_ENDIAN)
            val identifier = input.short
            val flags = input.short.toInt() and 65535
            require(flags and 0xF800 == 0 && input.short.toInt() == 1)
            input.position(12)
            val labels = mutableListOf<String>()
            while (true) {
                val n = input.get().toInt() and 255
                if (n == 0) break
                require(n in 1..63 && input.remaining() >= n + 5)
                val bytes = ByteArray(n)
                input.get(bytes)
                val label = String(bytes, Charsets.US_ASCII)
                require(label.all { it.isLetterOrDigit() || it == '-' || it == '_' })
                labels += label
            }
            val type = input.short.toInt() and 65535
            val klass = input.short.toInt() and 65535
            require(klass == 1)
            val end = input.position()
            val host = labels.joinToString(".")
            require(host.length in 1..253)
            var code = 0
            val addresses =
                try {
                    val system = java.net.InetAddress.getAllByName(host).map { it.address }
                    val fallback = publicOnly && type == 1 && publicDnsFallback() &&
                        publicDnsFallbackEligible(host, system)
                    val selected = if (fallback) {
                        externalDns(host)
                    } else system
                    check(allowed()) { "Sandbox network is disabled" }
                    (if (fallback && !publicDnsFallback()) emptyList() else selected).filter { !publicOnly || publicIpv4(it) }
                        .filter { (type == 1 && it.size == 4) || (type == 28 && it.size == 16) }
                        .take(16)
                } catch (_: java.net.UnknownHostException) {
                    code = 3
                    emptyList()
                } catch (_: java.io.IOException) {
                    code = 2
                    emptyList()
                } catch (_: org.json.JSONException) {
                    code = 2
                    emptyList()
                }
            val bytes = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(bytes).use { out ->
                out.writeShort(identifier.toInt())
                out.writeShort(0x8080 or (flags and 0x0100) or code)
                out.writeShort(1)
                out.writeShort(addresses.size)
                out.writeShort(0)
                out.writeShort(0)
                out.write(query, 12, end - 12)
                addresses.forEach { address ->
                    out.writeShort(0xC00C)
                    out.writeShort(type)
                    out.writeShort(1)
                    out.writeInt(60)
                    out.writeShort(address.size)
                    out.write(address)
                }
            }
            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        }

    private fun close(id: Int, reason: Int) {
        streams.remove(id)?.let { stream ->
            stream.queue.close()
            runCatching { stream.socket.close() }
            stream.job.cancel()
        }
        emit(frame(4, id, byteArrayOf(reason.toByte())))
    }

    fun close() {
        streams.keys.toList().forEach { close(it, 2) }
    }

    private fun publicIpv4(address: ByteArray): Boolean {
        if (address.size != 4) return false
        val a = address[0].toInt() and 255
        val b = address[1].toInt() and 255
        val c = address[2].toInt() and 255
        return a in 1..223 &&
            a !in setOf(10, 127) &&
            !(a == 100 && b in 64..127) &&
            !(a == 169 && b == 254) &&
            !(a == 172 && b in 16..31) &&
            !(a == 192 && (b == 168 || b == 0 && c in setOf(0, 2) || b == 88 && c == 99)) &&
            !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
            !(a == 203 && b == 0 && c == 113)
    }
}

/** The fallback is deliberately limited to proxy synthetic IPv4-only answers. */
internal fun publicDnsFallbackEligible(host: String, addresses: List<ByteArray>): Boolean {
    val name = host.lowercase(java.util.Locale.ROOT).trimEnd('.')
    val labels = name.split('.')
    if (labels.size < 2 || labels.any { it.isEmpty() || it in setOf("local", "internal", "localhost", "localdomain", "lan", "home", "arpa", "corp", "intranet", "private", "test", "invalid", "example", "onion") }) return false
    if (labels.all { it.all(Char::isDigit) }) return false
    return addresses.isNotEmpty() && addresses.all {
        it.size == 4 && (it[0].toInt() and 255) == 198 && (it[1].toInt() and 255) in 18..19
    }
}

internal fun parseIpv4Literal(value: String): ByteArray? {
    val parts = value.split('.')
    if (parts.size != 4) return null
    val nums = parts.map { if (it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } || it.length > 1 && it[0] == '0') return null else it.toIntOrNull() ?: return null }
    if (nums.any { it !in 0..255 }) return null
    return ByteArray(4) { nums[it].toByte() }
}
