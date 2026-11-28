package dev.deepseek.mobile

import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.*
import dev.deepseek.mobile.runtime.RuntimeTerminal
import dev.deepseek.mobile.runtime.SandboxManager
import kotlinx.coroutines.*
import org.json.JSONObject

internal object LocalTerminalState {
    var sessionId by mutableStateOf("")
    var sandboxId by mutableStateOf("")
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
internal fun LocalTerminalPane(
    conversation: Conversation,
    sandboxId: String = LocalTerminalState.sandboxId,
) {
    val foreground = Color(0xFFF5F5F5)
    val muted = Color(0xFFB0B0B0)
    val id = conversation.id
    val context = LocalContext.current
    val harness = remember(context) { HarnessCoordinator.get(context) }
    val task =
        remember(id) {
            PhoneTask(
                sessionId = id,
                projectId = conversation.projectId,
                text = "本地用户终端",
                images = emptyList(),
                model = conversation.model,
                effort = "low",
                access = "full",
                phoneTools = false,
                fileTools = true,
                workspace = "",
                terminalEnabled = true,
                terminalConfig = "{\"level\":\"sandbox\"}",
            )
        }
    val scope = rememberCoroutineScope()
    val info by harness.runtimes.states.collectAsState()
    val domain = WorkspaceScope("sandbox", sandboxId)
    var terminal by remember { mutableStateOf<RuntimeTerminal?>(null) }
    var view by remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var rows by remember { mutableIntStateOf(24) }
    var cols by remember { mutableIntStateOf(80) }
    var error by remember { mutableStateOf("") }
    var closing by remember { mutableStateOf(false) }
    var processExited by remember { mutableStateOf<Int?>(null) }
    var receivedOutput by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val fontScale = LocalDensity.current.fontScale
    LaunchedEffect(view, ready, attempt) {
        if (view != null && !ready) {
            delay(15000)
            if (error.isBlank()) error = "终端显示组件加载超时"
        }
    }
    LaunchedEffect(id, sandboxId, ready, attempt) {
        if (!ready) return@LaunchedEffect
        try {
            val permission =
                harness.permissions.evaluate(
                    PermissionContext(sessionId = id, projectId = task.projectId, actor = "user"),
                    Capability.SANDBOX_EXEC,
                    "interactive",
                )
            check(permission.effect == PermissionEffect.ALLOW) { permission.reason }
            terminal =
                harness.runtimes.openTerminal(
                    task,
                    sandboxId = sandboxId,
                    onData = { _, bytes ->
                        scope.launch(Dispatchers.Main.immediate) {
                            val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                            view?.evaluateJavascript(
                                "window.consoleOutput(${JSONObject.quote(encoded)})",
                                null,
                            )
                            if (bytes.isNotEmpty()) receivedOutput = true
                        }
                    },
                    onExit = { _, code ->
                        scope.launch(Dispatchers.Main.immediate) { processExited = code }
                    },
                )
            terminal?.let { it.vm.resize(it.id, rows, cols) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            error = "连接 Sandbox Shell 超时"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("DSHA-Console", "Local terminal initialization failed", e)
            error = e.message ?: e.javaClass.simpleName
        }
    }
    fun sendInput(text: String) {
        val target = terminal ?: return
        if (processExited != null || closing) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (offset in bytes.indices step 8192) target.vm.input(
            target.id,
            bytes.copyOfRange(offset, minOf(offset + 8192, bytes.size)),
        )
    }
    suspend fun save(active: RuntimeTerminal) {
        harness.runtimes.closeTerminal(active)
        val tree = active.tree ?: return
        val merged =
            withContext(Dispatchers.IO) {
                harness.runtimes.resolveWorktree(
                    harness.workspaces.load(tree.scope, tree.taskId),
                    true,
                    PermissionContext(sessionId = id, projectId = task.projectId, actor = "user"),
                ) {
                    true
                }
            }
        if (!merged.getBoolean("merged")) AssistantState.error = "终端工作区发生冲突，改动已保留，请在运行环境中查看"
    }
    fun close() {
        if (closing) return
        closing = true
        scope.launch {
            try {
                withContext(NonCancellable) {
                    terminal?.let { save(it) }
                    terminal = null
                }
                if (WorkspaceState.sessionId == id) WorkspaceState.close(WorkspaceTab.Terminal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                closing = false
            }
        }
    }
    var fullscreen by remember { mutableStateOf(false) }
    val active =
        WorkspaceState.visible &&
            WorkspaceState.selected == WorkspaceTab.Terminal &&
            WorkspaceState.sessionId == id
    BackHandler(fullscreen && active) { fullscreen = false }
    LaunchedEffect(active, processExited, error) {
        if (!active || processExited != null || error.isNotEmpty()) fullscreen = false
    }
    DisposableEffect(fullscreen, active) {
        val window = MainActivity.current?.window
        val statusBars = android.view.WindowInsets.Type.statusBars()
        val hide =
            fullscreen &&
                active &&
                window?.decorView?.rootWindowInsets?.isVisible(statusBars) == true
        if (hide) window?.insetsController?.hide(statusBars)
        onDispose { if (hide) window?.insetsController?.show(statusBars) }
    }
    val systemFont = FontSettings.preset == FontPreset.SYSTEM
    LaunchedEffect(
        view,
        ready,
        terminal,
        processExited,
        closing,
        fontScale,
        systemFont,
        fullscreen,
    ) {
        if (ready) {
            val options =
                JSONObject()
                    .put("size", 13f * fontScale)
                    .put("system", systemFont)
                    .put("connected", terminal != null && processExited == null && !closing)
                    .put("fullscreen", fullscreen)
            view?.evaluateJavascript("window.consoleConfigure($options)", null)
        }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).testTag("local-terminal")) {
        Row(
            Modifier.fillMaxWidth().height(40.dp).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DshaIconButton("保存并关闭终端", ::close, size = 40.dp) {
                Icon(AppIcons.ArrowBack, null, Modifier.size(17.dp), tint = foreground)
            }
            val name =
                remember(context, sandboxId) { SandboxManager.get(context).get(sandboxId)?.name }
            Text(
                name ?: "Sandbox",
                Modifier.weight(1f),
                fontSize = 13.sp,
                color = muted,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            DshaIconButton(
                "全屏终端",
                { fullscreen = true },
                enabled = ready && terminal != null && processExited == null,
                size = 40.dp,
            ) {
                Icon(AppIcons.Fullscreen, null, Modifier.size(19.dp), tint = foreground)
            }
        }
        val status =
            when {
                error.isNotBlank() -> error
                closing -> "正在保存工作区与环境…"
                processExited != null -> "进程已退出 · $processExited"
                !ready -> "正在加载终端…"
                terminal == null -> info[domain.key]?.detail ?: "正在连接 Sandbox…"
                !receivedOutput -> "Shell 已连接，正在等待提示符…"
                else -> null
            }
        if (status != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    status,
                    Modifier.weight(1f).padding(vertical = 4.dp).testTag("terminal-status"),
                    color = if (error.isBlank()) muted else Color(0xFFFFB9AD),
                    fontSize = 12.sp,
                )
                if (terminal == null && error.isNotBlank() && !closing)
                    DshaTextButton(
                        onClick = {
                            error = ""
                            attempt++
                            if (!ready) view?.reload()
                        },
                    ) {
                        DshaButtonLabel("重试", color = foreground)
                    }
            }
        }
        TerminalViewport(
            active = active,
            fullscreen = fullscreen,
            factory = {
                val c = context
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    isSaveEnabled = false
                    webViewClient =
                        LocalDocumentClient(
                            c,
                            "console",
                            setOf("console.html", "console.js", "console.css", "xterm.css"),
                            setOf("jetbrains_mono.ttf", "noto_sans_sc.ttf"),
                        )
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun ready() {
                                scope.launch(Dispatchers.Main.immediate) {
                                    if (!ready) {
                                        error = ""
                                        ready = true
                                    }
                                }
                            }

                            @JavascriptInterface
                            fun restoreSize() {
                                scope.launch(Dispatchers.Main.immediate) { fullscreen = false }
                            }

                            @JavascriptInterface
                            fun failed(message: String) {
                                scope.launch(Dispatchers.Main.immediate) {
                                    error = "终端显示组件加载失败 · ${message.take(180)}"
                                }
                            }

                            @JavascriptInterface
                            fun input(text: String) {
                                if (text.length <= 65536)
                                    scope.launch(Dispatchers.Main.immediate) { sendInput(text) }
                            }

                            @JavascriptInterface
                            fun resize(height: Int, width: Int) {
                                scope.launch(Dispatchers.Main.immediate) {
                                    if (
                                        height in 4..200 &&
                                            width in 10..300 &&
                                            (rows != height || cols != width)
                                    ) {
                                        rows = height
                                        cols = width
                                        terminal?.let { it.vm.resize(it.id, rows, cols) }
                                    }
                                }
                            }
                        },
                        "ConsoleNative",
                    )
                    view = this
                    loadUrl("https://document.dsha.invalid/assets/console.html#sandbox")
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("terminal-emulator"),
            release = {
                it.removeJavascriptInterface("ConsoleNative")
                it.destroy()
                view = null
            },
        )
    }
    DisposableEffect(id, sandboxId) {
        onDispose {
            if (!closing)
                terminal?.let { active ->
                    CoroutineScope(Dispatchers.Main.immediate).launch {
                        try {
                            save(active)
                        } catch (e: Exception) {
                            AssistantState.error = e.message.orEmpty()
                        }
                    }
                }
        }
    }
}
