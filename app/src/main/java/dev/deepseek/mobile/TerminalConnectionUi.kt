package dev.deepseek.mobile

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.terminal.*
import kotlinx.coroutines.*

internal fun selectTerminalLevel(
    context: android.content.Context,
    conversation: Conversation,
    level: TerminalLevel,
) {
    val selected =
        try {
            PhoneTerminalPolicy(context).select(conversation.id, conversation.terminalLevel, level)
        } catch (error: Exception) {
            android.widget.Toast.makeText(
                    context,
                    error.message ?: "终端策略保存失败",
                    android.widget.Toast.LENGTH_LONG,
                )
                .show()
            return
        }
    conversation.terminalEnabled = true
    conversation.terminalLevel = selected.key
    AssistantState.persist()
    val connections = AgentService.current?.terminal?.connections ?: return
    when (selected) {
        TerminalLevel.SHELL -> connections.connectShell()
        TerminalLevel.ROOT,
        TerminalLevel.ROOT_GUARDED -> connections.connectRoot()
        else -> Unit
    }
}

@Composable
internal fun TerminalConnectionPanel(level: TerminalLevel, connections: TerminalConnections) {
    val context = LocalContext.current
    val state = connections.state(level)
    val root = level != TerminalLevel.SHELL
    val jobs = rememberCoroutineScope()
    var probeText by remember(level) { mutableStateOf("") }
    var probing by remember(level) { mutableStateOf(false) }
    var confirmConnection by remember(level) { mutableStateOf(false) }
    if (confirmConnection)
        WhaleSheet(
            if (root) "授权 ROOT 连接？" else "授权 Shizuku 连接？",
            "允许 DSHA 向系统提供程序请求并验证此身份。会话工具的执行范围仍由执行策略控制。",
            { confirmConnection = false },
        ) {
            DshaActionRow {
                DshaTonalButton(onClick = { confirmConnection = false }) { DshaButtonLabel("取消") }
                DshaButton(
                    onClick = {
                        confirmConnection = false
                        if (root) connections.connectRoot() else connections.connectShell()
                    },
                ) {
                    DshaButtonLabel("继续授权")
                }
            }
        }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).testTag("terminal-connection")) {
        SettingsStatusCard(
            terminalIcon(level.key),
            when {
                state.ready -> "身份已验证 · UID ${state.uid}"
                state.pending -> "正在连接…"
                else -> "等待连接"
            },
            state.detail,
            tint = if (state.ready) WhaleBlue else WhaleMuted,
            announce = true,
        )
        if (level == TerminalLevel.ROOT_GUARDED)
            Text(
                "此会话保留历史 ROOT 隔离策略：独立命名空间、工作区外只读。切到 APP 或 Shell 后再选 ROOT 仍保留；授权成功不代表隔离可用。",
                Modifier.padding(top = 8.dp),
                fontSize = 12.sp,
                color = WhaleMuted,
            )
        if (state.ready && level == TerminalLevel.ROOT_GUARDED && !state.guardAvailable)
            Text(
                "本内核缺少历史 ROOT 配置要求的隔离条件，命令不会执行。",
                Modifier.padding(top = 8.dp),
                fontSize = 12.sp,
                color = WhaleMuted,
            )
        if (!state.ready)
            DshaButton(
                onClick = { confirmConnection = true },
                enabled = !state.pending,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                DshaButtonLabel(if (root) "连接并验证 ROOT" else "连接并验证 Shizuku")
            }
        DshaActionRow(Modifier.padding(top = 8.dp)) {
            DshaTonalButton(onClick = { connections.refresh() }) { DshaButtonLabel("检查连接") }
            if (!root)
                DshaTonalButton(
                    onClick = {
                        runCatching {
                            val intent =
                                context.packageManager.getLaunchIntentForPackage(
                                    "moe.shizuku.privileged.api",
                                ) ?: error("请先安装 Shizuku")
                            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                            .onFailure { AgentService.current?.toast(it.message.orEmpty()) }
                    },
                ) {
                    DshaButtonLabel("打开 Shizuku")
                }
            if (state.ready || state.pending)
                DshaTonalButton(onClick = { connections.disconnect(root) }) {
                    DshaButtonLabel("断开")
                }
        }
        if (state.ready) {
            DshaTonalButton(
                onClick = {
                    probing = true
                    jobs.launch {
                        runCatching {
                            AgentService.current!!.terminal.connectionStatus(level, true)
                        }
                            .onSuccess { proof ->
                                val programs =
                                    proof
                                        .optJSONObject("identity")
                                        ?.optJSONArray("programs")
                                        ?.let { array ->
                                            (0 until array.length()).joinToString("、") {
                                                array.getString(it)
                                            }
                                        }
                                        .orEmpty()
                                probeText =
                                    "检测到程序：${programs.ifEmpty { "无" }}" +
                                        (proof.optJSONObject("probe")?.let {
                                            "\nexit ${it.optInt("exitCode")}\n${it.optString("output")}"
                                        } ?: "\n未运行命令；ROOT 诊断需要先满足隔离条件。")
                            }
                            .onFailure { probeText = it.message.orEmpty() }
                        probing = false
                    }
                },
                enabled = !probing,
            ) {
                DshaButtonLabel(if (probing) "诊断中…" else "只读身份诊断")
            }
        }
        if (probeText.isNotBlank())
            Text(probeText, fontSize = 11.sp, lineHeight = 17.sp, color = WhaleMuted)
        Text(
            "${state.phase}${if (state.errorCode.isNotBlank() && !state.ready) " · ${state.errorCode}" else ""}",
            fontSize = 10.sp,
            color = WhaleMuted,
        )
    }
}
