package dev.deepseek.mobile

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun ChatServicePanel() {
    val c = LocalRoleChat.current
    val close = { c.panel = if (c.panel == "onebot") "profile" else "" }
    val context = LocalContext.current
    when (c.panel) {
        "services" ->
            WhaleSheet("Chat 服务", close = close) {
                (listOf("local") + c.endpoints).forEach { id ->
                    ChatAction(c.name(id) + if (id == c.service) "  ✓" else "") {
                        c.select(id)
                        close()
                    }
                }
                ChatAction("消息通知权限") { MainActivity.current?.requestNotifications() }
                ChatAction("连接新服务器") { c.panel = "remote" }
                ChatAction("旧版官方 Chat 历史") { c.panel = "legacy" }
                if (c.status.isNotBlank()) Text(c.status)
            }
        "remote" -> {
            var name by remember { mutableStateOf("") }
            var address by remember { mutableStateOf("") }
            var token by remember { mutableStateOf("") }
            WhaleSheet("连接 Chat 服务器", close = { c.panel = "services" }) {
                ChatField("服务器名称", name, { name = it })
                ChatField("服务地址", address, { address = it })
                DshaInputField("访问令牌", token, { token = it }, secret = true)
                if (c.status.isNotBlank()) Text(c.status)
                DshaButton(
                    { c.addServer(name, address, token) },
                    enabled = name.isNotBlank() && token.isNotBlank(),
                ) {
                    DshaButtonLabel("测试并连接")
                }
            }
        }
        "onebot" -> {
            var url by remember { mutableStateOf("") }
            var token by remember { mutableStateOf("") }
            var result by remember { mutableStateOf("") }
            LaunchedEffect(c.peer) {
                runCatching { c.get("onebot?role=" + c.peer) }
                    .onSuccess {
                        url = it.optString("endpoint")
                        result = it.optString("status")
                    }
            }
            WhaleSheet("OneBot v11", c.identity(c.peer) + " · " + c.peer.take(8), close) {
                ChatField("AstrBot 反向 WebSocket 地址", url, { url = it })
                DshaInputField("Bot 独立令牌", token, { token = it }, secret = true)
                DshaButton(
                    {
                        c.act(
                            "onebot",
                            chatJson("role" to c.peer, "endpoint" to url, "secret" to token),
                        ) {
                            result =
                                "账号 " + it.getLong("self_id") + "\n动作路径 " + it.getString("actions")
                        }
                    },
                ) {
                    DshaButtonLabel("保存连接")
                }
                LaunchedEffect(c.peer, url) {
                    while (true) {
                        kotlinx.coroutines.delay(1800)
                        runCatching { c.get("onebot?role=" + c.peer) }
                            .onSuccess {
                                result = it.optString("status") + " · " + it.optString("self_id")
                            }
                    }
                }
                if (result.isNotBlank()) Text(result)
                if (c.status.isNotBlank()) Text(c.status)
            }
        }
        "legacy" -> LegacyChatHistory(close)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun LegacyChatHistory(close: () -> Unit) {
    val ctx = LocalContext.current
    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient =
                object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ) = request.url.scheme != "https"
                }
            setDownloadListener { url, agent, filename, mime, _ ->
                val uri = android.net.Uri.parse(url)
                if (uri.scheme == "https") {
                    val request =
                        android.app.DownloadManager.Request(uri).apply {
                            CookieManager.getInstance().getCookie(url)?.let {
                                addRequestHeader("Cookie", it)
                            }
                            addRequestHeader("User-Agent", agent)
                            setTitle(android.webkit.URLUtil.guessFileName(url, filename, mime))
                            setNotificationVisibility(
                                android.app.DownloadManager.Request
                                    .VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
                            )
                        }
                    ctx.getSystemService(android.app.DownloadManager::class.java).enqueue(request)
                }
            }
            loadUrl("https://chat.deepseek.com/")
        }
    }
    DisposableEffect(web) {
        onDispose {
            web.stopLoading()
            web.destroy()
        }
    }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        GlassWindowContent {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                DshaButton({ if (web.canGoBack()) web.goBack() else close() }) {
                    DshaButtonLabel("返回")
                }
                AndroidView({ web }, Modifier.fillMaxSize())
            }
        }
    }
}
