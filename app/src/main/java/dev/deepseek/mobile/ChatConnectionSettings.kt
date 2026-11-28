package dev.deepseek.mobile

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun ChatConnectionSettings() {
    val c = LocalRoleChat.current
    val ctx = LocalContext.current
    val jobs = rememberCoroutineScope()
    var editing by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun edit(id: String, title: String, address: String) {
        name = title
        url = address
        token = ""
        error = ""
        editing = id
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null)
                jobs.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val bytes =
                                ctx.contentResolver.openInputStream(uri)!!.use {
                                    it.readApiBytes(32 * 1024)
                                }
                            val config = JSONObject(bytes.toString(Charsets.UTF_8))
                            config.getString("name") to config.getString("url")
                        }
                    }
                        .onSuccess { edit("", it.first, it.second) }
                        .onFailure { error = it.localizedMessage.orEmpty() }
                }
        }
    SettingsSection("聊天连接")
    // refreshTick also changes after editing or forgetting an inactive endpoint.
    val endpoints = remember(c.refreshTick) { listOf("local") + c.endpoints }
    run {
        SettingsGroup {
            endpoints.forEach { id ->
                val labels =
                    listOfNotNull(
                            "当前".takeIf { c.service == id },
                            "默认".takeIf { c.defaultService == id },
                        )
                        .joinToString(" · ")
                SettingsChoice(AppIcons.Globe, c.name(id), labels.ifBlank { c.address(id) }) {
                    dismiss ->
                    GlassMenuRow(AppIcons.Check, "切换到此服务", "", c.service == id) {
                        c.select(id)
                        dismiss()
                    }
                    GlassMenuRow(
                        AppIcons.WorkspaceTabs,
                        "设为默认",
                        "下次进入 App 时使用",
                        c.defaultService == id,
                    ) {
                        c.setDefault(id)
                        dismiss()
                    }
                    if (id != "local") {
                        GlassMenuRow(AppIcons.Edit, "编辑连接", "") {
                            dismiss()
                            edit(id, c.name(id), c.address(id))
                        }
                        GlassMenuRow(AppIcons.Close, "移除连接", "") {
                            dismiss()
                            removing = id
                        }
                    }
                }
            }
            SettingsLink(AppIcons.Add, "创建配置") { edit("", "", "") }
            SettingsLink(AppIcons.Download, "导入配置", "JSON 文件包含 name 和 url；令牌在本机输入") {
                picker.launch(arrayOf("application/json", "text/plain"))
            }
            SettingsLink(AppIcons.Chat, "旧版官方 Chat 历史") { c.panel = "legacy" }
        }
    }
    if (error.isNotBlank() && editing == null) Text(error, color = MaterialTheme.colorScheme.error)
    if (editing != null)
        WhaleSheet(
            if (editing == "") "创建配置" else "编辑连接",
            close = {
                if (!saving) {
                    editing = null
                    token = ""
                }
            },
        ) {
            ChatField("服务器名称", name, { name = it })
            ChatField("服务地址", url, { url = it })
            DshaInputField(
                if (editing == "") "访问令牌" else "新令牌（留空沿用）",
                token,
                { token = it },
                secret = true,
            )
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            DshaButton(
                onClick = {
                    saving = true
                    jobs.launch {
                        try {
                            c.saveServer(name, url, token, editing.orEmpty())
                            editing = null
                            token = ""
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message.orEmpty()
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled =
                    !saving &&
                        name.isNotBlank() &&
                        url.isNotBlank() &&
                        (token.isNotBlank() || !editing.isNullOrEmpty()),
            ) {
                DshaButtonLabel(if (saving) "检查中…" else "测试并保存")
            }
        }
    removing?.let { id ->
        WhaleSheet("移除 " + c.name(id) + "？", "会移除本机连接与令牌。服务器资料和本机草稿会保留。", { removing = null }) {
            DshaActionRow {
                DshaTonalButton(onClick = { removing = null }) { DshaButtonLabel("取消") }
                DshaTonalButton(
                    onClick = {
                        c.forgetServer(id)
                        removing = null
                    },
                ) {
                    DshaButtonLabel("移除连接")
                }
            }
        }
    }
}
