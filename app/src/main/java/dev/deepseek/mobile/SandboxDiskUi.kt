package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.SandboxDisk
import dev.deepseek.mobile.runtime.SandboxDisks
import dev.deepseek.mobile.runtime.SandboxManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SandboxDiskManager(
    state: SandboxDiskUiState,
    modifier: Modifier,
    scroll: LazyListState,
    padding: PaddingValues,
    header: LazyListScope.() -> Unit,
) {
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val runtime = remember(context) { HarnessCoordinator.get(context).runtimes }
    val disks by state.store.records.collectAsState()
    val sandboxes by manager.records.collectAsState()
    val runtimes by runtime.states.collectAsState()
    val lifecycle = statusRevision()
    val revision =
        runtimes.values.map { Triple(it.savedAt, it.generation, it.phase) } to state.revision
    var expanded by rememberSaveable { mutableStateOf("") }
    LazyColumn(
        modifier,
        state = scroll,
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        header()
        item("disk-heading") { SandboxSectionHeading("我的磁盘", "${disks.size} 块") }
        item("create-disk") {
            SandboxCreateCard("创建磁盘", "64 MB–32 GB · 按实际数据占用空间", "sandbox-create-disk-entry") {
                if (!state.busy) {
                    state.clearError()
                    state.creating = true
                }
            }
        }
        items(disks, key = { "disk-${it.id}" }) { disk ->
            val usage by
                produceState<Pair<Boolean, Long?>>(true to null, disk.id, revision, lifecycle) {
                    value = true to value.second
                    value =
                        try {
                            false to
                                sandboxDiskSavedBytes(
                                    File(context.filesDir, "sandbox-disks"),
                                    disk.id,
                                )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false to null
                        }
                }
            val count = sandboxes.count { !it.deleting && disk.allows(it.id) }
            SandboxDiskCard(
                disk,
                usage.second,
                usage.first,
                if (disk.allSandboxes) "所有 Sandbox 可用 · 单独关闭优先"
                else if (count == 0) "未设置挂载权限" else "可用于 $count 个 Sandbox",
                expanded == disk.id,
                state.busy,
                toggle = { expanded = if (expanded == disk.id) "" else disk.id },
                permissions = {
                    state.clearError()
                    state.permissions = disk.id
                },
                delete = {
                    state.clearError()
                    state.deleting = disk
                },
            )
        }
        if (disks.isEmpty())
            item("disk-empty") {
                Text("还没有数据磁盘，创建后可独立保存工作文件。", color = WhaleMuted, style = PrismTypography.footnote)
            }
        if (state.busy) item("disk-progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (state.error.isNotBlank())
            item("disk-error") {
                Text(
                    state.error,
                    color = MaterialTheme.colorScheme.error,
                    style = PrismTypography.footnote,
                )
            }
    }
    if (state.creating) {
        var name by rememberSaveable { mutableStateOf("") }
        var capacity by rememberSaveable { mutableIntStateOf(256) }
        var allowAll by rememberSaveable { mutableStateOf(false) }
        WhaleSheet("创建磁盘", close = { if (!state.busy) state.creating = false }) {
            DshaInputField(
                "磁盘名称",
                name,
                { name = it.take(60) },
                Modifier.fillMaxWidth(),
                placeholder = "例如：项目资料",
            )
            DiskCapacityPicker(capacity) { if (!state.busy) capacity = it }
            SettingsChoice(AppIcons.TerminalBox, "挂载权限", if (allowAll) "所有 Sandbox" else "创建后设置") {
                dismiss ->
                GlassMenuRow(AppIcons.TerminalBox, "创建后设置", "默认不授予访问权限", !allowAll) {
                    if (!state.busy) allowAll = false
                    dismiss()
                }
                GlassMenuRow(AppIcons.TerminalBox, "所有 Sandbox", "包含以后新建的实例", allowAll) {
                    if (!state.busy) allowAll = true
                    dismiss()
                }
            }
            Text(
                "容量是使用上限，创建时不会预占。单文件最多 64 MB、最多 20,000 个条目。",
                color = WhaleMuted,
                style = PrismTypography.caption,
            )
            if (state.error.isNotBlank())
                Text(
                    state.error,
                    color = MaterialTheme.colorScheme.error,
                    style = PrismTypography.footnote,
                )
            DshaButton(
                { state.create(name, capacity, allowAll) },
                Modifier.fillMaxWidth().testTag("sandbox-create-disk"),
                enabled = name.isNotBlank() && !state.busy,
            ) {
                DshaButtonLabel(if (state.busy) "创建中…" else "创建磁盘")
            }
        }
    }
    state.deleting?.let { disk ->
        WhaleSheet(
            "删除 ${disk.name}？",
            "将永久删除磁盘内全部数据，其他 Sandbox 也无法再挂载它。",
            { if (!state.busy) state.deleting = null },
        ) {
            if (state.error.isNotBlank())
                Text(
                    state.error,
                    color = MaterialTheme.colorScheme.error,
                    style = PrismTypography.footnote,
                )
            DshaButton(
                { state.delete() },
                Modifier.fillMaxWidth(),
                enabled = !state.busy,
                style = DshaButtonStyle.Danger,
            ) {
                DshaButtonLabel(if (state.busy) "保存并删除中…" else "确认删除磁盘")
            }
        }
    }
    if (state.permissions.isNotBlank()) SandboxDiskPermissions(state)
}

@Composable
internal fun SandboxDiskAccessPane(sandboxId: String) {
    val context = LocalContext.current
    val store = remember { SandboxDisks.get(context) }
    val manager = remember { SandboxManager.get(context) }
    val disks by store.records.collectAsState()
    val sandboxes by manager.records.collectAsState()
    val scope = rememberCoroutineScope()
    var selected by remember(sandboxId) { mutableStateOf(sandboxId) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val target = sandboxes.firstOrNull { it.id == selected && !it.deleting }
    fun change(disk: SandboxDisk, checked: Boolean) {
        if (busy) return
        if (selected.isNotBlank() && target == null) {
            error = "此 Sandbox 已删除，请重新选择挂载范围"
            return
        }
        busy = true
        error = ""
        scope.launch {
            try {
                store.change(disk.id) { old ->
                    if (target == null) old.copy(allSandboxes = checked)
                    else
                        old.copy(
                            allowed =
                                if (checked) old.allowed + target.id else old.allowed - target.id,
                            denied =
                                if (checked) old.denied - target.id else old.denied + target.id,
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().background(settingsPageColor),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = LocalWorkspaceTopInset.current + 16.dp,
                bottom = 24.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SandboxSearchField(query, { query = it }, "搜索磁盘") }
        item {
            SettingsGroup {
                SettingsChoice(
                    AppIcons.TerminalBox,
                    "挂载范围",
                    target?.name ?: if (selected.isBlank()) "所有 Sandbox" else "Sandbox 已删除",
                ) { dismiss ->
                    GlassMenuRow(
                        AppIcons.TerminalBox,
                        "所有 Sandbox",
                        "新建实例也适用；单独关闭优先",
                        target == null,
                    ) {
                        selected = ""
                        dismiss()
                    }
                    for (record in sandboxes.filterNot { it.deleting }) GlassMenuRow(
                        AppIcons.TerminalBox,
                        record.name,
                        "",
                        target?.id == record.id,
                    ) {
                        selected = record.id
                        dismiss()
                    }
                }
            }
        }
        item {
            Text(
                "挂载权限按电脑设置；会话还必须获得该 Sandbox 的访问权限。更改挂载前会保存当前环境。",
                color = WhaleMuted,
                fontSize = 12.sp,
            )
        }
        items(
            disks.filter {
                matchesTags(
                    query,
                    listOf(
                        it.name,
                        it.id,
                        "磁盘",
                        if (it.allSandboxes) "所有 Sandbox" else "指定 Sandbox",
                    ),
                )
            },
            key = { it.id },
        ) { disk ->
            DshaCard(padding = PaddingValues(0.dp)) {
                ToggleSetting(
                    disk.name,
                    if (busy) "正在保存挂载…"
                    else if (target == null) "所有 Sandbox 可挂载 · 单独关闭优先" else "/disks/${disk.id}",
                    target?.let { disk.allows(it.id) } ?: disk.allSandboxes,
                    enabled = !busy && (selected.isBlank() || target != null),
                ) {
                    change(disk, it)
                }
            }
        }
        if (disks.isEmpty()) item { Text("还没有数据磁盘，请在侧边栏 Sandbox 中创建。", color = WhaleMuted) }
        if (error.isNotBlank()) item { Text(error, color = MaterialTheme.colorScheme.error) }
    }
}
