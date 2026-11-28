package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.harness.InstalledPlugin
import dev.deepseek.mobile.harness.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginSettings(conversation: Conversation, onCreate: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { HarnessCoordinator.get(context).plugins }
    val revision by manager.store.revision.collectAsState()
    val inventory by
        produceState<Result<List<InstalledPlugin>>?>(null, manager, revision) {
            value = withContext(Dispatchers.IO) { runCatching { manager.store.list() } }
        }
    val jobs = rememberCoroutineScope()
    var opened by remember { mutableStateOf("") }
    var removal by remember { mutableStateOf<InstalledPlugin?>(null) }
    var error by remember { mutableStateOf("") }
    fun change(operation: () -> Unit) {
        jobs.launch {
            error = ""
            try {
                withContext(Dispatchers.IO) { operation() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message.orEmpty()
            }
        }
    }
    SettingsLink(AppIcons.Spark, "让 Agent 创建插件", "开启 Creator 会话，描述所需工具") { onCreate() }
    Text(
        "插件安装后可在所有工作会话使用。工具在离线沙箱中运行，只接收本次调用的参数。",
        fontSize = 12.sp,
        lineHeight = 19.sp,
        color = WhaleMuted,
    )
    val plugins = inventory?.getOrNull().orEmpty()
    if (inventory?.isSuccess == true && plugins.isEmpty())
        Text(
            "还没有已安装的插件",
            color = WhaleMuted,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 14.dp),
        )
    plugins
        .sortedBy { it.bundle.name }
        .forEach { plugin ->
            key(plugin.bundle.id) {
                DshaCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
                    Text(plugin.bundle.name, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "${plugin.bundle.version} · ${plugin.bundle.tools.size} 个工具 · " +
                            if (plugin.enabled) "已启用" else "已停用",
                        fontSize = 12.sp,
                        color = WhaleMuted,
                    )
                    Text(plugin.bundle.description, fontSize = 13.sp, maxLines = 3)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DshaButton({ opened = plugin.bundle.id }, style = DshaButtonStyle.Tonal) {
                            DshaButtonLabel("详情")
                        }
                        DshaTonalButton(
                            {
                                change { manager.store.setEnabled(plugin, !plugin.enabled) }
                            },
                        ) {
                            DshaButtonLabel(if (plugin.enabled) "停用" else "启用")
                        }
                        DshaButton({ removal = plugin }, style = DshaButtonStyle.Tonal) {
                            DshaButtonLabel("卸载", color = WhaleMuted)
                        }
                    }
                }
            }
        }
    val message = error.ifBlank { inventory?.exceptionOrNull()?.message.orEmpty() }
    if (message.isNotBlank())
        Text(message, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
    plugins
        .firstOrNull { it.bundle.id == opened }
        ?.let { plugin ->
            key(plugin.revision) { PluginDetail(plugin, conversation, manager) { opened = "" } }
        }
    removal?.let { plugin ->
        WhaleSheet("卸载 ${plugin.bundle.name}？", "插件将从所有工作会话移除。", { removal = null }) {
            DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshaTonalButton({ removal = null }) { DshaButtonLabel("取消") }
                DshaTonalButton(
                    {
                        removal = null
                        change { manager.store.remove(plugin) }
                    },
                ) {
                    DshaButtonLabel("卸载")
                }
            }
        }
    }
}

@Composable
private fun PluginDetail(
    plugin: InstalledPlugin,
    conversation: Conversation,
    manager: PluginManager,
    close: () -> Unit,
) {
    val jobs = rememberCoroutineScope()
    var selected by remember { mutableStateOf(plugin.bundle.tools.first()) }
    var input by remember(selected) { mutableStateOf("{}") }
    var output by remember(selected) { mutableStateOf("") }
    var showCode by remember(selected) { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    WhaleSheet(plugin.bundle.name, plugin.bundle.description, close) {
        DshaSegments(
            plugin.bundle.tools.map { it to it.name },
            selected,
            { selected = it },
            enabled = !running,
        )
        Text(selected.description, fontSize = 13.sp, color = WhaleMuted)
        DshaTonalButton({ showCode = !showCode }) {
            DshaButtonLabel(if (showCode) "收起源码" else "查看源码")
        }
        if (showCode)
            SelectionContainer {
                Text(selected.code, fontFamily = DshaFonts.mono, fontSize = 12.sp)
            }
        DshaInputField(
            "JSON 参数",
            input,
            { input = it },
            lines = 3,
            code = true,
            enabled = plugin.enabled && !running,
        )
        DshaTonalButton(
            onClick = {
                val tool = selected
                val raw = input
                running = true
                jobs.launch {
                    output = ""
                    try {
                        val args =
                            JSONObject()
                                .put("plugin_id", plugin.bundle.id)
                                .put("tool", tool.name)
                                .put("arguments", JSONObject(raw))
                        val result =
                            manager.call(
                                args,
                                conversation.id,
                                conversation.projectId,
                                ask = { _, reason -> error(reason) },
                                expectedRevision = plugin.revision,
                            )
                        output = result.toString(2)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        output = failure.message.orEmpty().take(1000)
                    } finally {
                        running = false
                    }
                }
            },
            enabled = plugin.enabled && !running,
        ) {
            DshaButtonLabel(if (running) "运行中…" else "运行工具")
        }
        if (output.isNotEmpty())
            SelectionContainer { Text(output, fontFamily = DshaFonts.mono, fontSize = 12.sp) }
    }
}
