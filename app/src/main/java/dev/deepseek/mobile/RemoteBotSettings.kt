package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun relayAddress(raw: String): String {
    val text = raw.trim()
    val uri = java.net.URI(if ("://" in text) text else "wss://" + text)
    require(
        uri.scheme in setOf("ws", "wss") &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null &&
            uri.port in -1..65535 &&
            uri.port != 0 &&
            uri.query == null &&
            uri.fragment == null,
    ) {
        "请输入有效的域名或 IP:端口"
    }
    require(uri.scheme == "wss" || uri.host == "127.0.0.1") { "远程连接需要 WSS；请输入提供 TLS 的域名或 IP 与端口" }
    return if (uri.path.isNullOrEmpty() || uri.path == "/") uri.toString().trimEnd('/') + "/ws"
    else uri.toString()
}

@Composable
internal fun RemoteBotSettings() {
    val chat = LocalRoleChat.current
    var edit by remember { mutableStateOf<String?>(null) }
    val roles = chat.state.items("roles").filter { it.optInt("external") == 1 }
    SettingsGroup {
        roles.forEach { role ->
            SettingsLink(AppIcons.RemoteRelay, role.getString("name"), "OneBot v11") {
                edit = role.getString("id")
            }
        }
        SettingsLink(AppIcons.Add, "添加远程机器人", "域名或 IP 与端口") { edit = "" }
    }
    if (edit != null)
        key(edit) {
            val id = edit.orEmpty()
            var name by remember {
                mutableStateOf(roles.find { it.optString("id") == id }?.optString("name").orEmpty())
            }
            var address by remember { mutableStateOf("") }
            var token by remember { mutableStateOf("") }
            var status by remember { mutableStateOf("") }
            var loaded by remember { mutableStateOf(id.isBlank()) }
            var busy by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(id, chat, lifecycle) {
                if (id.isBlank()) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) {
                        try {
                            val result = chat.get("onebot?role=" + id)
                            if (!loaded) address = result.optString("endpoint")
                            loaded = true
                            status = result.optString("status")
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            status = error.message.orEmpty()
                        }
                        delay(2000)
                    }
                }
            }
            WhaleSheet("远程机器人", close = { edit = null }) {
                ChatField("名称", name, { name = it.take(120) })
                ChatField("域名或 IP:端口", address, { address = it })
                DshaInputField(
                    if (id.isEmpty()) "服务令牌" else "新令牌（留空沿用）",
                    token,
                    { token = it },
                    secret = true,
                )
                ChatAction("生成测试令牌") {
                    val bytes = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
                    token =
                        android.util.Base64.encodeToString(
                            bytes,
                            android.util.Base64.URL_SAFE or
                                android.util.Base64.NO_WRAP or
                                android.util.Base64.NO_PADDING,
                        )
                }
                if (token.isNotEmpty()) {
                    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                    ChatAction("复制令牌以配置转发服务") {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(token))
                    }
                }
                if (status.isNotBlank()) Text(status)
                DshaButton(
                    {
                        val url = runCatching {
                            relayAddress(address)
                        }
                            .getOrElse {
                                status = it.message.orEmpty()
                                return@DshaButton
                            }
                        busy = true
                        scope.launch {
                            try {
                                val result =
                                    chat.post(
                                        "remote-bot",
                                        chatJson(
                                            "role" to id,
                                            "name" to name,
                                            "endpoint" to url,
                                            "secret" to token,
                                        ),
                                    )
                                chat.refresh()
                                edit = result.getString("role")
                                status = result.optString("status")
                                token = ""
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status = e.localizedMessage.orEmpty()
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled =
                        !busy &&
                            loaded &&
                            name.isNotBlank() &&
                            address.isNotBlank() &&
                            (id.isNotBlank() || token.isNotBlank()),
                ) {
                    DshaButtonLabel("保存连接")
                }
            }
        }
}
