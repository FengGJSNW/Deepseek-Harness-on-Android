package dev.deepseek.mobile

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun statusRevision(): Int {
    var n by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) n++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return n
}

@Composable
internal fun Info(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = PrismTypography.body)
        Text(
            value,
            style = PrismTypography.footnote,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun Context.openAppSettings(action: String = Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
    runCatching { startActivity(Intent(action, Uri.fromParts("package", packageName, null))) }
        .onFailure { AssistantState.error = it.localizedMessage.orEmpty() }
}

@Composable
internal fun RuntimePermissionsList() {
    val ctx = LocalContext.current
    val stamp = statusRevision()
    val declared = remember {
        ctx.packageManager
            .getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()
            .toSet()
    }
    SettingsSection("Android 权限")
    SettingsGroup {
        listOf(
                "位置" to Manifest.permission.ACCESS_FINE_LOCATION,
                "相机" to Manifest.permission.CAMERA,
                "麦克风" to Manifest.permission.RECORD_AUDIO,
                "图片与存储" to
                    (if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
                    else Manifest.permission.READ_EXTERNAL_STORAGE),
                "日历" to Manifest.permission.READ_CALENDAR,
                "电话" to Manifest.permission.READ_PHONE_STATE,
                "短信" to Manifest.permission.READ_SMS,
                "通讯录" to Manifest.permission.READ_CONTACTS,
            )
            .forEach { (label, permission) ->
                val granted =
                    remember(stamp, permission) {
                        ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                    }
                if (permission in declared)
                    SettingsLink(AppIcons.Shield, label, if (granted) "已授权" else "未授权") {
                        ctx.openAppSettings()
                    }
                else Info(label, "未申请此权限")
            }
    }
}

@Composable
internal fun SettingsDestination(target: String, go: (String) -> Unit) {
    val ctx = LocalContext.current
    val chat = LocalRoleChat.current
    val p = SettingsPreferences
    when (target) {
        "usage" -> PersonalDataPanel()
        "limits" -> ProviderQuotaSettings(go)
        "personas",
        "knowledge" -> {
            var edit by rememberSaveable(target, chat.service) { mutableStateOf<String?>(null) }
            ChatSettingsState(chat) {
                val templates = chat.state.items("templates")
                SettingsSection(
                    if (target == "knowledge") "角色知识 · " + chat.serviceName else chat.serviceName,
                )
                SettingsGroup {
                    if (templates.isEmpty())
                        Info(if (target == "knowledge") "暂无角色知识" else "暂无人格", "新建人格后可添加文本文档与参考资料")
                    templates.forEach { t ->
                        SettingsLink(
                            if (target == "knowledge") AppIcons.Description else AppIcons.Agents,
                            t.optString("name"),
                            if (target == "knowledge") t.items("knowledge").size.toString() + " 条知识"
                            else "v" + t.optInt("version") + " · #" + t.optString("id").take(8),
                        ) {
                            edit = t.getString("id")
                        }
                    }
                    SettingsLink(AppIcons.Add, "新建人格") { edit = "" }
                    if (target == "personas")
                        SettingsLink(AppIcons.ContentCopy, "复制人格或提示词") { chat.panel = "library" }
                }
                if (edit != null) {
                    val t = templates.find { it.optString("id") == edit }
                    key(edit, chat.service) {
                        TemplateEditor(t ?: JSONObject(), { edit = null }) { data ->
                            chat.act("template", data) { edit = null }
                        }
                    }
                }
            }
        }
        "chatConfigs" -> ChatSettingsState(chat) { ChatProfileSettings() }
        "chatExtensions" -> {
            SettingsGroup {
                SettingsLink(AppIcons.Image, "表情包", "管理集合、标签和角色可用表情") { go("stickers") }
            }
            SettingsGroup {
                SettingsLink(AppIcons.TouchApp, "戳一戳", "反戳、概率与冷却") { go("chatPoke") }
            }
        }
        "chatPoke" -> ChatPokeSettings()
        "stickers" -> ChatSettingsState(chat) { StickerLibrary() }
        "remoteBots" -> ChatSettingsState(chat) { RemoteBotSettings() }
        "special" -> {
            val connections = AgentService.current?.terminal?.connections
            for ((level, label) in
                listOf(
                    dev.deepseek.mobile.terminal.TerminalLevel.ROOT to "ROOT · su",
                    dev.deepseek.mobile.terminal.TerminalLevel.SHELL to "Shell · Shizuku",
                )) {
                val state = connections?.state(level)
                SettingsGroup {
                    Info(
                        label,
                        when {
                            state?.ready == true -> "已连接 · UID " + state.uid
                            state?.pending == true -> "正在连接"
                            else -> "未连接"
                        },
                    )
                }
            }
        }
        "notifications" -> {
            val rev = statusRevision()
            val manager = ctx.getSystemService(NotificationManager::class.java)
            SettingsGroup {
                val enabled = remember(rev) { manager.areNotificationsEnabled() }
                SettingsLink(AppIcons.NotificationsNone, "应用通知", if (enabled) "已开启" else "未开启") {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName),
                    )
                }
                val channels =
                    remember(rev) { manager.notificationChannels.sortedBy { it.name.toString() } }
                channels.forEach { ch ->
                    SettingsLink(
                        AppIcons.NotificationsNone,
                        ch.name.toString(),
                        if (ch.importance == 0) "关闭" else "已开启",
                    ) {
                        ctx.startActivity(
                            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                .putExtra(Settings.EXTRA_CHANNEL_ID, ch.id),
                        )
                    }
                }
            }
        }
        "privacy" -> {
            SettingsGroup {
                Info("模型与聊天数据", "发送消息时，所选模型服务或外部 Bot 将收到本次会话需要的内容。")
                SettingsLink(AppIcons.Description, "管理记忆") { go("memory") }
                SettingsLink(AppIcons.Download, "导出会话数据") { go("data") }
                SettingsLink(AppIcons.Shield, "Android 应用信息", "系统管理权限与应用数据") {
                    ctx.openAppSettings()
                }
            }
        }
        "storage" -> {
            val rev = statusRevision()
            val sizes by
                produceState<List<Pair<String, Long>>?>(null, rev) {
                    value =
                        withContext(Dispatchers.IO) {
                            fun bytes(f: java.io.File): Long {
                                if (!f.exists()) return 0L
                                return java.nio.file.Files.walk(f.toPath()).use { stream ->
                                    stream
                                        .filter {
                                            java.nio.file.Files.isRegularFile(
                                                it,
                                                java.nio.file.LinkOption.NOFOLLOW_LINKS,
                                            )
                                        }
                                        .mapToLong { it.toFile().length() }
                                        .sum()
                                }
                            }
                            val stats = runCatching {
                                ctx.getSystemService(
                                        android.app.usage.StorageStatsManager::class.java,
                                    )
                                    .queryStatsForUid(
                                        android.os.storage.StorageManager.UUID_DEFAULT,
                                        android.os.Process.myUid(),
                                    )
                            }
                                .getOrNull()
                            buildList {
                                if (stats != null) add("应用总占用" to stats.appBytes + stats.dataBytes)
                                add(
                                    "Work 会话记录" to
                                        bytes(java.io.File(ctx.filesDir, "conversations-v3.json")),
                                )
                                add("本机角色聊天及附件" to bytes(java.io.File(ctx.filesDir, "role-chat")))
                                add(
                                    "Sandbox 磁盘" to
                                        bytes(java.io.File(ctx.filesDir, "sandbox-disks")),
                                )
                                add("缓存" to (stats?.cacheBytes ?: bytes(ctx.cacheDir)))
                            }
                        }
                }
            SettingsGroup {
                if (sizes == null) Info("存储占用", "正在统计…")
                sizes?.forEach { (name, bytes) -> Info(name, Formatter.formatFileSize(ctx, bytes)) }
                SettingsLink(AppIcons.FolderOpen, "系统存储管理", "由 Android 确认清理范围") {
                    ctx.openAppSettings()
                }
            }
        }
    }
}

@Composable
private fun ChatSettingsState(chat: RoleChatClient, content: @Composable () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember(chat.service) { mutableStateOf(true) }
    LaunchedEffect(chat.service, attempt) {
        loading = true
        try {
            chat.refresh()
        } finally {
            loading = false
        }
    }
    if (loading && chat.state.items("templates").isEmpty())
        Text("正在读取…", style = PrismTypography.footnote)
    else {
        if (!chat.online)
            SettingsLink(AppIcons.Reset, "重新连接", chat.status.ifBlank { "离线 · 显示本机缓存" }) {
                attempt++
            }
        content()
    }
}
