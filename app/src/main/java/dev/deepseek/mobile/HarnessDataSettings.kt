package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal suspend fun <T> loadSettingsData(read: () -> T): Result<T> =
    withContext(Dispatchers.IO) {
        try {
            Result.success(read())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

/** A new owner or revision starts empty immediately, before the loading coroutine runs. */
@Composable
internal fun <T> rememberSettingsData(
    vararg inputs: Any?,
    read: () -> T,
): State<Result<T>?> =
    key(inputs.toList()) {
        produceState<Result<T>?>(null) { value = loadSettingsData(read) }
    }

@Composable
internal fun ToolchainRequests(close: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { HarnessCoordinator.get(context).packages }
    val jobs = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val requestResult by rememberSettingsData(manager, revision) { manager.requests() }
    val requests = requestResult?.getOrNull().orEmpty()
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    WhaleSheet("共享工具链安装申请", "此处安装影响未来新建或重置的 Light 环境；当前项目内的 pip、npm、apk 仍在各自 Runtime 中。", close) {
        LazyColumn(Modifier.heightIn(max = 340.dp)) {
            when {
                requestResult == null -> item { Text("正在读取安装申请…", color = WhaleMuted) }
                requestResult?.isFailure == true ->
                    item {
                        SettingsLink(
                            AppIcons.Reset,
                            "重新读取安装申请",
                            requestResult?.exceptionOrNull()?.message.orEmpty(),
                        ) {
                            revision++
                        }
                    }
                requests.isEmpty() -> item { SettingsStatusCard(AppIcons.Terminal, "暂无安装申请") }
            }
            items(requests, key = { it.getString("id") }) { item ->
                SettingsLink(
                    AppIcons.TerminalBox,
                    item.getJSONArray("packages").let { a ->
                        (0 until a.length()).joinToString("、") { a.getString(it) }
                    },
                    item.optString("status"),
                ) {
                    if (!busy) selected = item
                }
            }
        }
        if (status.isNotBlank())
            Text(status, fontSize = 12.sp, lineHeight = 19.sp, color = WhaleMuted)
        selected?.let { item ->
            Text(
                item.getJSONArray("packages").toString(),
                fontFamily = DshaFonts.mono,
                fontSize = 12.sp,
            )
            if (item.optString("status") in setOf("pending", "interrupted", "failed"))
                DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DshaTonalButton(
                        onClick = {
                            if (!busy) {
                                busy = true
                                jobs.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            manager.deny(item.getString("id"))
                                        }
                                        revision++
                                        selected = null
                                        status = "已拒绝"
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        status = error.message.orEmpty()
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        },
                        enabled = !busy,
                    ) {
                        DshaButtonLabel("拒绝")
                    }
                    DshaTonalButton(
                        onClick = {
                            if (!busy) {
                                busy = true
                                status = "下载、验证并发布工具链…"
                                jobs.launch {
                                    try {
                                        manager.installAfterUserApproval(item.getString("id"))
                                        status = "已安装；新建或重置 Light 环境后使用"
                                        selected = null
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        status = error.message.orEmpty()
                                    } finally {
                                        busy = false
                                        revision++
                                    }
                                }
                            }
                        },
                        enabled = !busy,
                    ) {
                        DshaButtonLabel("允许安装")
                    }
                }
            else Text(item.optString("error"), fontSize = 12.sp, color = WhaleMuted)
        }
    }
}

@Composable
internal fun ApprovalHistory(close: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { HarnessCoordinator.get(context).approvals }
    val sessionId = AssistantState.selectedId
    var revision by remember { mutableIntStateOf(0) }
    val historyResult by
        rememberSettingsData(manager, sessionId, revision) {
            manager.list().filter { it.optString("sessionId") == sessionId }
        }
    val history = historyResult?.getOrNull().orEmpty()
    var selected by remember(sessionId) { mutableStateOf<JSONObject?>(null) }
    WhaleSheet("本会话的授权记录", "已中断的请求不会恢复执行。这里只查看记录，重新操作必须重新批准。", close) {
        LazyColumn(Modifier.heightIn(max = 300.dp)) {
            when {
                historyResult == null ->
                    item { Text("正在读取授权记录…", color = WhaleMuted, fontSize = 13.sp) }
                historyResult?.isFailure == true ->
                    item {
                        SettingsLink(
                            AppIcons.Reset,
                            "重新读取授权记录",
                            historyResult?.exceptionOrNull()?.message.orEmpty(),
                        ) {
                            revision++
                        }
                    }
                history.isEmpty() -> item { Text("暂无记录", color = WhaleMuted, fontSize = 13.sp) }
            }
            items(history, key = { it.getString("id") }) { item ->
                SettingsLink(AppIcons.Shield, item.optString("reason"), item.optString("status")) {
                    selected = item
                }
            }
        }
        selected?.let {
            Text(
                it.optString("detail"),
                fontSize = 12.sp,
                lineHeight = 20.sp,
                modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
            )
        }
    }
}
