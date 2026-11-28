package dev.deepseek.mobile.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import android.webkit.*
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.deepseek.mobile.harness.boundedBytes
import dev.deepseek.mobile.terminal.MAX_TERMINAL_COMMAND_LENGTH
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * A complete x86 Linux machine, executed in a WASM Worker, with no host syscall passthrough. Each
 * instance is bound to one trusted runtime directory before any guest code runs. All asset paths
 * are constants; the guest can only exchange bytes, TCP and its own state.
 */
internal class LinuxVm(
    private val context: Context,
    private val directory: File,
    private val sharedBase: File? = null,
    publicNetworkOnly: Boolean = false,
    private val release: AlpineRelease = AlpineRelease.V324,
    private val publicDnsFallback: () -> Boolean = { false },
    private val networkAllowed: () -> Boolean = { true },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pageReady = CompletableDeferred<Unit>()
    private val bootReady = CompletableDeferred<JSONObject>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val startedCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val outputCallbacks = ConcurrentHashMap<String, (String, String) -> Unit>()
    private val ptyExits = ConcurrentHashMap<String, CompletableDeferred<Int>>()
    private val commandLock = Mutex()
    private val stateWriteLock = Mutex()
    private var view: WebView? = null
    private var snapshotListenerRegistered = false
    @Volatile private var binaryFileReadsAvailable = false
    private val snapshotListenerName = "DshaSnapshot"
    private val fileListenerName = "DshaFile"
    private val fileSequence = AtomicInteger()

    private data class FileFrame(
        val offset: Int,
        val limit: Int,
        val result: CompletableDeferred<Pair<Long, ByteArray>>,
    )

    private val fileFrames = ConcurrentHashMap<Int, FileFrame>()
    private var stateStream: FileOutputStream? = null
    private var stateOffset = 0L
    private var stateSize = 0L
    private val state = AtomicFile(File(directory, "machine.state"))
    private val network =
        RuntimeNetwork(scope, networkAllowed, ::send, publicNetworkOnly, publicDnsFallback) {
            dev.deepseek.mobile.proxy.FlClashRuntime.get(context).terminalPort()
        }
    var onPty: (String, ByteArray) -> Unit = { _, _ -> }
    var onPtyExit: (String, Int) -> Unit = { _, _ -> }
    var bootLog = ""
        private set

    @Volatile
    var failed = ""
        private set

    suspend fun start(progress: (String) -> Unit = {}): JSONObject {
        RuntimeArtifacts.ensure(context, progress, release)
        progress("启动虚拟机并等待 Shell 就绪")
        withContext(Dispatchers.Main.immediate) { createView() }
        withTimeout(30000) { pageReady.await() }
        send(
            JSONObject()
                .put("type", "boot")
                .put(
                    "restore",
                    withContext(Dispatchers.IO) {
                        state.baseFile.isFile || sharedBase?.isFile == true
                    },
                ),
        )
        val result = withTimeout(90000) { bootReady.await() }
        if (result.optBoolean("restored")) {
            // NIC state is restored, but the JS network backend is fresh. Reacquire the virtual
            // lease/ARP state instead of trusting a saved DHCP lease from another backend.
            // This only configures the emulated machine; it never changes Android networking.
            configureGuestNetwork(restored = true)
            prepareAlpineTemp()
            result.put("virtualNetworkReinitialized", true)
        }
        return result
    }

    suspend fun configureGuestNetwork(restored: Boolean = false) {
        // Loopback is local to the guest and works even when external networking is disabled.
        val resetEthernet = if (restored) "ifconfig eth0 down; ifconfig eth0 up;" else ""
        val result =
            execute(
                "set -e; ifconfig lo 127.0.0.1 netmask 255.0.0.0 up; $resetEthernet TMPDIR=/tmp udhcpc -i eth0 -q -n",
                timeout = 30,
            )
        check(result.optInt("exitCode", -1) == 0) { "配置虚拟网络失败：${result.optString("stderr")}" }
    }

    suspend fun prepareAlpineTemp() {
        // The Alpine root is 9P. Python's default HTTP cache needs mmap on temporary files.
        val setup =
            execute(
                """
                set -eu
                test ! -L /dev/shm
                mkdir -p /dev/shm
                if ! grep -q ' /dev/shm ' /proc/self/mounts; then
                    mount -t tmpfs -o nodev,nosuid,mode=1777 tmpfs /dev/shm
                fi
                """
                    .trimIndent(),
                cwd = "/",
                root = "/mnt/alpine",
            )
        check(setup.optInt("exitCode", -1) == 0) { "无法准备 Alpine 临时目录：${setup.optString("stderr")}" }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createView() {
        check(view == null)
        directory.mkdirs()
        view =
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                isSaveEnabled = false
                addJavascriptInterface(Events(), "AndroidVM")
                if (
                    WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
                ) {
                    WebViewCompat.addWebMessageListener(
                        this,
                        snapshotListenerName,
                        setOf("https://sandbox.dsha.invalid"),
                    ) { _, message, sourceOrigin, isMainFrame, _ ->
                        if (
                            !isMainFrame ||
                                sourceOrigin.scheme != "https" ||
                                sourceOrigin.host != "sandbox.dsha.invalid" ||
                                (sourceOrigin.port != -1 && sourceOrigin.port != 443)
                        )
                            return@addWebMessageListener
                        if (message.type != WebMessageCompat.TYPE_ARRAY_BUFFER)
                            return@addWebMessageListener
                        val frame = message.arrayBuffer
                        if (frame.size < 8) return@addWebMessageListener
                        val id = uint32LE(frame, 0)
                        val offset = uint32LE(frame, 4)
                        val count = frame.size - 8
                        scope.launch {
                            val result =
                                try {
                                    withContext(Dispatchers.IO) {
                                        stateWriteLock.withLock {
                                            writeState(offset, frame, 8, count)
                                        }
                                    }
                                    JSONObject()
                                } catch (error: Exception) {
                                    JSONObject()
                                        .put("error", error.message ?: error.javaClass.simpleName)
                                }
                            send(result.put("type", "rpc").put("id", id))
                        }
                    }
                    WebViewCompat.addWebMessageListener(
                        this,
                        fileListenerName,
                        setOf("https://sandbox.dsha.invalid"),
                    ) { _, message, origin, main, _ ->
                        if (
                            !main ||
                                origin.scheme != "https" ||
                                origin.host != "sandbox.dsha.invalid" ||
                                (origin.port != -1 && origin.port != 443) ||
                                message.type != WebMessageCompat.TYPE_ARRAY_BUFFER
                        )
                            return@addWebMessageListener
                        val frame = message.arrayBuffer
                        if (frame.size < 12) return@addWebMessageListener
                        val token = uint32LE(frame, 0).toInt()
                        val pendingFrame = fileFrames.remove(token) ?: return@addWebMessageListener
                        try {
                            val offset = uint32LE(frame, 4)
                            val size = uint32LE(frame, 8)
                            val count = frame.size - 12
                            require(
                                offset == pendingFrame.offset.toLong() &&
                                    count <= pendingFrame.limit &&
                                    offset <= size &&
                                    count.toLong() <= size - offset,
                            ) {
                                "Invalid guest file frame"
                            }
                            pendingFrame.result.complete(size to frame.copyOfRange(12, frame.size))
                        } catch (error: Exception) {
                            pendingFrame.result.completeExceptionally(error)
                        }
                    }
                    snapshotListenerRegistered = true
                    binaryFileReadsAvailable = true
                }
                webViewClient =
                    object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ) = true

                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: RenderProcessGoneDetail,
                        ): Boolean {
                            fail("Linux renderer stopped; saved state remains available")
                            scope.launch { close() }
                            return true
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse {
                            val uri = request.url
                            val path = uri.path.orEmpty()
                            fun refuse() =
                                WebResourceResponse(
                                    "text/plain",
                                    "UTF-8",
                                    403,
                                    "Forbidden",
                                    emptyMap(),
                                    ByteArrayInputStream(ByteArray(0)),
                                )
                            if (
                                uri.scheme != "https" ||
                                    uri.host != "sandbox.dsha.invalid" ||
                                    request.method != "GET"
                            )
                                return refuse()
                            return try {
                                val input =
                                    when (path) {
                                        "/",
                                        "/assets/linux.html" ->
                                            context.assets.open("linux/linux.html")
                                        "/assets/linux-worker.js",
                                        "/assets/linux-page.js" ->
                                            context.assets.open(
                                                "linux/${path.substringAfterLast('/')}",
                                            )
                                        "/runtime/v86.wasm" -> context.assets.open("linux/v86.wasm")
                                        "/runtime/dsha-guest" ->
                                            context.assets.open("linux/dsha-guest")
                                        "/runtime/kernel.bin",
                                        "/runtime/seabios.bin",
                                        "/runtime/vgabios.bin" ->
                                            File(
                                                    RuntimeArtifacts.directory(context),
                                                    path.substringAfterLast('/'),
                                                )
                                                .inputStream()
                                        "/runtime/alpine.tar.gz" ->
                                            File(
                                                    RuntimeArtifacts.directory(context),
                                                    release.artifact().name,
                                                )
                                                .inputStream()
                                        "/runtime/state.bin" ->
                                            if (state.baseFile.isFile) state.openRead()
                                            else requireNotNull(sharedBase).inputStream()
                                        else -> return refuse()
                                    }
                                val mime =
                                    when {
                                        path.endsWith(".js") -> "application/javascript"
                                        path.endsWith(".wasm") -> "application/wasm"
                                        path.startsWith("/runtime/") -> "application/octet-stream"
                                        else -> "text/html"
                                    }
                                WebResourceResponse(
                                    mime,
                                    if (mime.contains("text") || mime.contains("javascript"))
                                        "UTF-8"
                                    else null,
                                    200,
                                    "OK",
                                    buildMap {
                                        put(
                                            "Content-Security-Policy",
                                            "default-src 'none'; script-src 'self' 'wasm-unsafe-eval' blob:; worker-src blob:; connect-src 'self'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'",
                                        )
                                        put("X-Content-Type-Options", "nosniff")
                                        if (
                                            path == "/runtime/state.bin" &&
                                                input is java.io.FileInputStream
                                        ) {
                                            put("Content-Length", input.channel.size().toString())
                                        }
                                    },
                                    input,
                                )
                            } catch (_: Exception) {
                                refuse()
                            }
                        }
                    }
                loadUrl("https://sandbox.dsha.invalid/assets/linux.html")
            }
    }

    private fun send(message: JSONObject) {
        scope.launch(Dispatchers.Main.immediate) {
            view?.evaluateJavascript("window.vmSend(${message});", null)
        }
    }

    private inner class Events {
        @JavascriptInterface
        fun event(raw: String) {
            if (raw.length > 1_500_000) {
                fail("Runtime message too large")
                return
            }
            val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
            scope.launch {
                try {
                    when (message.optString("type")) {
                        "pageReady" -> pageReady.complete(Unit)
                        "ready" -> {
                            bootLog = message.optString("boot")
                            bootReady.complete(message)
                        }
                        "processStarted" -> startedCallbacks[message.getString("id")]?.invoke()
                        "processOutput" ->
                            outputCallbacks[message.getString("id")]?.invoke(
                                message.getString("channel"),
                                message.getString("text"),
                            )
                        "result" -> pending.remove(message.optString("id"))?.complete(message)
                        "fault" -> {
                            val error = IllegalStateException(message.optString("error"))
                            val id = message.optString("id")
                            if (id.startsWith("file:")) {
                                id.removePrefix("file:").toIntOrNull()?.let {
                                    fileFrames.remove(it)?.result?.completeExceptionally(error)
                                }
                            } else
                                pending.remove(id)?.completeExceptionally(error)
                                    ?: fail(error.message.orEmpty())
                        }
                        "networkOpen" -> network.open()
                        "network" -> network.receive(message.getString("data"))
                        "dns" ->
                            reply(message) {
                                JSONObject().put("data", network.dns(message.getString("data")))
                            }
                        "pty" -> {
                            val id = message.getString("id")
                            if (id in ptyExits.keys)
                                onPty(id, Base64.decode(message.getString("data"), Base64.DEFAULT))
                        }
                        "ptyExit" -> {
                            val id = message.getString("id")
                            val code = message.getInt("exitCode")
                            ptyExits.remove(id)?.let {
                                it.complete(code)
                                onPtyExit(id, code)
                            }
                        }
                        "stateBegin" ->
                            reply(message) {
                                withContext(Dispatchers.IO) {
                                    stateWriteLock.withLock { beginState(message.getLong("size")) }
                                }
                                JSONObject()
                            }
                        "stateAbort" ->
                            reply(message) {
                                withContext(Dispatchers.IO) {
                                    stateWriteLock.withLock { abortState() }
                                }
                                JSONObject()
                            }
                        "stateChunk" ->
                            reply(message) {
                                withContext(Dispatchers.IO) {
                                    stateWriteLock.withLock { appendState(message) }
                                }
                                JSONObject()
                            }
                        "stateCommit" ->
                            reply(message) {
                                withContext(Dispatchers.IO) {
                                    stateWriteLock.withLock {
                                        check(
                                            stateOffset == stateSize &&
                                                stateSize == message.getLong("size") &&
                                                stateSize > 0,
                                        ) {
                                            "Runtime state size mismatch; previous snapshot retained"
                                        }
                                        state.finishWrite(checkNotNull(stateStream))
                                        stateStream = null
                                        stateOffset = 0
                                        stateSize = 0
                                    }
                                }
                                JSONObject()
                            }
                    }
                } catch (error: Exception) {
                    fail(error.message ?: error.javaClass.simpleName)
                }
            }
        }
    }

    private suspend fun reply(request: JSONObject, block: suspend () -> JSONObject) {
        val result =
            try {
                block()
            } catch (error: Exception) {
                JSONObject().put("error", error.message)
            }
        send(result.put("type", "rpc").put("id", request.getInt("id")))
    }

    private fun abortState() {
        stateStream?.let { state.failWrite(it) }
        stateStream = null
        stateOffset = 0L
        stateSize = 0L
    }

    private fun beginState(size: Long) {
        abortState()
        validateSnapshotCapacity(size, directory.usableSpace)
        stateStream = state.startWrite()
        stateSize = size
        stateOffset = 0L
    }

    private fun appendState(message: JSONObject) {
        val offset = message.getLong("offset")
        val payload = Base64.decode(message.getString("data"), Base64.DEFAULT)
        val rawSize = message.optInt("rawSize", payload.size)
        require(rawSize in 1..768 * 1024 && offset in 0..(MAX_STATE_BYTES - rawSize))
        val bytes =
            if (message.has("rawSize")) {
                require(payload.size <= 512 * 1024)
                GZIPInputStream(payload.inputStream())
                    .use { it.boundedBytes(rawSize) }
                    .also {
                        check(it.size == rawSize) { "Runtime state block length mismatch" }
                    }
            } else {
                require(payload.size <= 192 * 1024)
                payload
            }
        writeState(offset, bytes, 0, bytes.size)
    }

    private fun writeState(offset: Long, bytes: ByteArray, start: Int, count: Int) {
        require(start >= 0 && count in 1..768 * 1024 && start <= bytes.size - count)
        require(offset in 0..(MAX_STATE_BYTES - count))
        check(stateSize > 0 && offset + count <= stateSize) {
            "Runtime state exceeds declared size; previous snapshot retained"
        }
        require(offset == stateOffset) {
            "Runtime state chunk order mismatch; previous snapshot retained"
        }
        checkNotNull(stateStream).write(bytes, start, count)
        stateOffset += count
    }

    private fun uint32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)

    private suspend fun request(
        message: JSONObject,
        timeout: Long = 60000,
        id: String = UUID.randomUUID().toString(),
    ): JSONObject {
        check(failed.isEmpty()) { failed }
        val response = CompletableDeferred<JSONObject>()
        pending[id] = response
        return try {
            send(message.put("id", id))
            withTimeout(timeout) { response.await() }
        } finally {
            pending.remove(id)
        }
    }

    suspend fun execute(
        command: String,
        cwd: String = "/workspace",
        timeout: Int = 30,
        limit: Int = 65536,
        root: String = "-",
        tree: String = "-",
        onStarted: () -> Unit = {},
        onOutput: (String, String) -> Unit = { _, _ -> },
        useMihomo: Boolean = false,
        preparingBase: Boolean = false,
    ): JSONObject = commandLock.withLock {
        require(command.isNotBlank() && command.length <= MAX_TERMINAL_COMMAND_LENGTH) {
            "Sandbox 命令须为 1–$MAX_TERMINAL_COMMAND_LENGTH 个字符"
        }
        val budget = timeout.coerceIn(1, if (preparingBase) 900 else 300)
        val proxy = if (useMihomo) dev.deepseek.mobile.proxy.FlClashRuntime.get(context) else null
        val shell =
            dev.deepseek.mobile.proxy.MihomoManager.withProxyEnvironment(
                command,
                proxy?.terminalPort(),
                guest = true,
            )
        val id = UUID.randomUUID().toString()
        startedCallbacks[id] = onStarted
        outputCallbacks[id] = onOutput
        val result =
            try {
                request(
                    JSONObject()
                        .put("type", "exec")
                        .put(
                            "command",
                            if (root == "/mnt/alpine") "export TMPDIR=\${TMPDIR:-/dev/shm}\n$shell"
                            else shell,
                        )
                        .put("cwd", cwd)
                        .put("root", root)
                        .put("tree", tree)
                        .put("timeout", budget * 1000)
                        .put("limit", limit),
                    budget * 1000L + 10000,
                    id = id,
                )
            } catch (error: CancellationException) {
                close()
                throw error
            } finally {
                startedCallbacks.remove(id)
                outputCallbacks.remove(id)
            }
        result.put(
            "stdout",
            String(Base64.decode(result.optString("stdout"), Base64.DEFAULT), Charsets.UTF_8),
        )
        result.put(
            "stderr",
            String(Base64.decode(result.optString("stderr"), Base64.DEFAULT), Charsets.UTF_8),
        )
        result.put("environment", "wasm-linux").put("androidRoot", false).put("guestUid", 0)
    }

    suspend fun put(name: String, data: ByteArray) =
        request(
            JSONObject()
                .put("type", "put")
                .put("name", name)
                .put("data", Base64.encodeToString(data, Base64.NO_WRAP)),
        )

    suspend fun get(name: String): ByteArray =
        Base64.decode(
            request(JSONObject().put("type", "get").put("name", name)).getString("data"),
            Base64.DEFAULT,
        )

    suspend fun diagnostics() = request(JSONObject().put("type", "diagnostics"))

    suspend fun snapshot(): JSONObject = commandLock.withLock {
        request(JSONObject().put("type", "snapshot"), 600000)
    }

    /** These paths belong only to the guest's in-memory 9P filesystem, never Android paths. */
    suspend fun guestDirectory(path: String) =
        request(JSONObject().put("type", "fs").put("action", "mkdir").put("path", path))

    suspend fun guestList(path: String) =
        request(JSONObject().put("type", "fs").put("action", "list").put("path", path))
            .getJSONArray("entries")

    suspend fun guestRead(path: String, maximum: Int = 256 * 1024 * 1024): ByteArray {
        val chunks = GuestReadBuffer(maximum)
        do {
            if (binaryFileReadsAvailable) {
                check(failed.isEmpty()) { failed }
                val limit = if (chunks.offset == 0) 192 * 1024 else 768 * 1024
                val token = fileSequence.updateAndGet { if (it == Int.MAX_VALUE) 1 else it + 1 }
                val frame = FileFrame(chunks.offset, limit, CompletableDeferred())
                check(fileFrames.putIfAbsent(token, frame) == null)
                try {
                    send(
                        JSONObject()
                            .put("type", "fs")
                            .put("action", "read")
                            .put("path", path)
                            .put("offset", chunks.offset)
                            .put("length", limit)
                            .put("binary", true)
                            .put("token", token)
                            .put("id", "file:$token"),
                    )
                    val (size, bytes) = withTimeout(60000) { frame.result.await() }
                    chunks.append(size, bytes)
                } catch (error: IllegalStateException) {
                    // Fall back only when the JS bridge cannot post an ArrayBuffer. Guest file,
                    // quota and cancellation failures must retain their original result.
                    if (
                        error is CancellationException ||
                            error.message?.startsWith("BINARY_BRIDGE_UNAVAILABLE: ") != true
                    )
                        throw error
                    binaryFileReadsAvailable = false
                } finally {
                    fileFrames.remove(token, frame)
                }
            } else {
                val result =
                    request(
                        JSONObject()
                            .put("type", "fs")
                            .put("action", "read")
                            .put("path", path)
                            .put("offset", chunks.offset)
                            .put("length", chunks.nextChunkSize),
                    )
                chunks.append(
                    result.getLong("size"),
                    Base64.decode(result.getString("data"), Base64.DEFAULT),
                )
            }
        } while (!chunks.complete)
        if (dev.deepseek.mobile.BuildConfig.DEBUG && chunks.offset >= 16 * 1024 * 1024)
            android.util.Log.d(
                "DSHA-GuestRead",
                "bytes=${chunks.offset} arrayBuffer=$binaryFileReadsAvailable",
            )
        return chunks.bytes()
    }

    suspend fun guestPreview(path: String, lines: Int, limit: Int): JSONObject {
        val result =
            request(
                JSONObject()
                    .put("type", "fs")
                    .put("action", "preview")
                    .put("path", path)
                    .put("lines", lines)
                    .put("limit", limit),
            )
        return JSONObject()
            .put(
                "stdout",
                String(Base64.decode(result.getString("data"), Base64.DEFAULT), Charsets.UTF_8),
            )
            .put("stderr", "")
            .put("exitCode", 0)
            .put("truncated", result.optBoolean("truncated"))
            .put("timedOut", false)
    }

    suspend fun guestWrite(path: String, bytes: ByteArray, executable: Boolean = false) {
        var offset = 0
        do {
            val count = minOf(196608, bytes.size - offset)
            request(
                JSONObject()
                    .put("type", "fs")
                    .put("action", "write")
                    .put("path", path)
                    .put("offset", offset)
                    .put("executable", executable)
                    .put(
                        "data",
                        Base64.encodeToString(
                            bytes.copyOfRange(offset, offset + count),
                            Base64.NO_WRAP,
                        ),
                    ),
            )
            offset += count
        } while (offset < bytes.size)
    }

    suspend fun guestSymlink(path: String, target: String) =
        request(
            JSONObject()
                .put("type", "fs")
                .put("action", "symlink")
                .put("path", path)
                .put("link", target),
        )

    suspend fun openPty(
        cwd: String = "/workspace",
        root: String = "-",
        tree: String = "-",
        rows: Int = 32,
        cols: Int = 90,
    ): String {
        val id = UUID.randomUUID().toString()
        ptyExits[id] = CompletableDeferred()
        try {
            request(
                JSONObject()
                    .put("type", "ptyOpen")
                    .put("cwd", cwd)
                    .put("root", root)
                    .put("tree", tree)
                    .put("rows", rows.coerceIn(4, 200))
                    .put("cols", cols.coerceIn(10, 300)),
                id = id,
            )
        } catch (error: Throwable) {
            ptyExits.remove(id)
            // An open frame can reach the guest even if its acknowledgement times out.
            send(JSONObject().put("type", "ptyClose").put("id", id))
            throw error
        }
        return id
    }

    fun input(id: String, bytes: ByteArray) =
        send(
            JSONObject()
                .put("type", "ptyInput")
                .put("id", id)
                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)),
        )

    fun resize(id: String, rows: Int, cols: Int) =
        send(
            JSONObject()
                .put("type", "ptyResize")
                .put("id", id)
                .put("rows", rows.coerceIn(4, 200))
                .put("cols", cols.coerceIn(10, 300)),
        )

    suspend fun closePty(id: String) {
        val ended = ptyExits[id] ?: return
        send(JSONObject().put("type", "ptyClose").put("id", id))
        withTimeout(10000) { ended.await() }
    }

    fun interrupt() = send(JSONObject().put("type", "interrupt"))

    private fun fail(reason: String) {
        failed = reason
        val error = IllegalStateException(reason)
        pageReady.completeExceptionally(error)
        bootReady.completeExceptionally(error)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        fileFrames.values.forEach { it.result.completeExceptionally(error) }
        fileFrames.clear()
        ptyExits.keys.toList().forEach { id ->
            ptyExits.remove(id)?.completeExceptionally(error)
            onPtyExit(id, 137)
        }
    }

    suspend fun close() =
        withContext(Dispatchers.Main.immediate) {
            network.close()
            pending.values.forEach { it.cancel() }
            pending.clear()
            ptyExits.values.forEach { it.cancel() }
            ptyExits.clear()
            if (snapshotListenerRegistered) {
                view?.let {
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                        runCatching {
                            WebViewCompat.removeWebMessageListener(it, snapshotListenerName)
                        }
                        runCatching { WebViewCompat.removeWebMessageListener(it, fileListenerName) }
                    }
                }
                fileFrames.values.forEach { it.result.cancel() }
                fileFrames.clear()
                snapshotListenerRegistered = false
                binaryFileReadsAvailable = false
            }
            view?.removeJavascriptInterface("AndroidVM")
            view?.destroy()
            view = null
            scope.cancel()
            withContext(NonCancellable + Dispatchers.IO) {
                stateWriteLock.withLock {
                    abortState()
                }
            }
        }
}

private const val MAX_STATE_BYTES = 1024L * 1024 * 1024
private const val STATE_DISK_RESERVE = 16L * 1024 * 1024

internal fun validateSnapshotCapacity(size: Long, usable: Long) {
    require(size in 1..MAX_STATE_BYTES) {
        "Snapshot exceeds 1 GiB limit; previous snapshot retained"
    }
    check(usable >= size + STATE_DISK_RESERVE) {
        "Insufficient storage for snapshot; previous snapshot retained"
    }
}
