package dev.deepseek.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.*

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SandboxManagementPage(
    conversation: Conversation,
    openTerminal: (String) -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val runtime = remember(context) { HarnessCoordinator.get(context).runtimes }
    val imageImport = rememberSandboxImageImportState()
    val storageCache = remember(context) { SandboxStorageCache(context.applicationContext) }
    val diskUi = rememberSandboxDiskUiState()
    val tabStates = rememberSaveableStateHolder()
    val records by manager.records.collectAsState()
    val states by runtime.states.collectAsState()
    val operations by manager.operations.collectAsState()
    val errors by manager.errors.collectAsState()
    var tab by rememberSaveable { mutableStateOf(SandboxPageTab.Sandboxes) }
    var selected by rememberSaveable { mutableStateOf("") }
    var creating by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable(selected) { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SandboxRecord?>(null) }
    val record = records.firstOrNull { it.id == selected }
    val configScroll = rememberLazyListState()
    val sandboxScroll = rememberLazyListState()
    val diskScroll = rememberLazyListState()
    val detailScroll = rememberLazyListState()
    fun up() {
        if (selected.isNotBlank()) selected = "" else back()
    }
    BackHandler(selected.isNotBlank()) { up() }
    LaunchedEffect(records, selected) { if (selected.isNotBlank() && record == null) selected = "" }
    LaunchedEffect(storageCache, records, operations, imageImport.revision) {
        storageCache.updateInstances(records, operations.keys, imageImport.revision)
    }
    SettingsPageLayout("沙箱", ::up) { top ->
        if (record == null) {
            val scroll =
                when (tab) {
                    SandboxPageTab.Images -> configScroll
                    SandboxPageTab.Sandboxes -> sandboxScroll
                    SandboxPageTab.Disks -> diskScroll
                }
            val modifier = Modifier.fillMaxSize().padding(top = top).testTag("sandbox-management")
            val padding =
                PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 8.dp,
                    bottom = pageBottomInset + 28.dp,
                )
            val header: LazyListScope.() -> Unit = { sandboxManagementHeader(tab) { tab = it } }
            tabStates.SaveableStateProvider(tab.name) {
                if (tab == SandboxPageTab.Disks)
                    SandboxDiskManager(diskUi, modifier, scroll, padding, header)
                else
                    LazyColumn(
                        modifier,
                        state = scroll,
                        contentPadding = padding,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        header()
                        when (tab) {
                            SandboxPageTab.Images ->
                                item("images") {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SandboxImageImport(imageImport, storageCache)
                                    }
                                }
                            SandboxPageTab.Disks -> Unit
                            SandboxPageTab.Sandboxes -> {
                                item("heading") {
                                    SandboxSectionHeading("已安装的沙箱", "${records.size} 个")
                                }
                                item("create") {
                                    SandboxCreateCard(
                                        "创建 Sandbox",
                                        "选择基础镜像并初始化运行环境",
                                        "sandbox-create-entry",
                                    ) {
                                        creating = true
                                    }
                                }
                                items(records, key = { it.id }) { item ->
                                    val info = states[item.scope.key]
                                    SandboxInstanceCard(
                                        item.name,
                                        item.preset.profile.title,
                                        operations[item.id] ?: sandboxPhase(info?.phase),
                                        info?.phase,
                                        Modifier.testTag("sandbox-instance-${item.id}"),
                                    ) {
                                        selected = item.id
                                    }
                                }
                                if (records.isEmpty())
                                    item("empty") {
                                        Text(
                                            "还没有 Sandbox，创建后会显示在这里。",
                                            color = WhaleMuted,
                                            style = PrismTypography.footnote,
                                        )
                                    }
                                item("note") {
                                    Text(
                                        "点击 Sandbox 查看状态、管理生命周期、进入终端或调整高级属性。",
                                        color = WhaleMuted,
                                        style = PrismTypography.caption,
                                    )
                                }
                            }
                        }
                    }
            }
        } else {
            val info = states[record.scope.key]
            val operation = operations[record.id]
            val actions = sandboxLifecycleActions(info?.phase, operation, record.deleting)
            LazyColumn(
                Modifier.fillMaxSize().padding(top = top).testTag("sandbox-detail"),
                state = detailScroll,
                contentPadding =
                    PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 8.dp,
                        bottom = pageBottomInset + 28.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item("all") { SettingsLink(AppIcons.ArrowBack, "全部 Sandbox") { selected = "" } }
                item("state") {
                    SandboxInstanceCard(
                        record.name,
                        record.preset.profile.title,
                        operation ?: sandboxPhase(info?.phase),
                        info?.phase,
                    )
                }
                if (operation != null)
                    item("progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                val detail =
                    listOfNotNull(
                            info?.detail?.takeIf { it.isNotBlank() },
                            errors[record.id]?.takeIf { it.isNotBlank() },
                        )
                        .distinct()
                        .joinToString("\n")
                if (detail.isNotBlank())
                    item("detail") {
                        Text(
                            detail,
                            color =
                                if (errors[record.id] != null) MaterialTheme.colorScheme.error
                                else WhaleMuted,
                            style = PrismTypography.footnote,
                        )
                    }
                item("actions") {
                    DshaActionRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        if (operation in setOf("启动中", "取消中")) {
                            DshaTonalButton(
                                { manager.cancelPreparation(record.id) },
                                Modifier.testTag("sandbox-cancel-preparation"),
                                enabled = actions.cancel,
                            ) {
                                DshaButtonLabel(if (operation == "取消中") "正在取消" else "取消准备")
                            }
                        }
                        if (!record.deleting) {
                            DshaTonalButton(
                                { manager.start(record.id) },
                                Modifier.testTag("sandbox-start"),
                                enabled = actions.start,
                            ) {
                                DshaButtonLabel(if (actions.retry) "重试" else "启动")
                            }
                            DshaTonalButton(
                                { manager.stop(record.id) },
                                Modifier.testTag("sandbox-stop"),
                                enabled = actions.stop,
                            ) {
                                DshaButtonLabel("停止")
                            }
                            DshaTonalButton(
                                { manager.restart(record.id) },
                                Modifier.testTag("sandbox-restart"),
                                enabled = actions.restart,
                            ) {
                                DshaButtonLabel("重启")
                            }
                        }
                        DshaButton(
                            { deleting = record },
                            Modifier.testTag("sandbox-delete"),
                            enabled = actions.delete,
                            style = DshaButtonStyle.Danger,
                        ) {
                            DshaButtonLabel(if (record.deleting) "继续删除" else "删除")
                        }
                    }
                }
                item("storage") {
                    SandboxInstanceStorage(storageCache, record, info, operation != null)
                }
                item("preparation-note") {
                    Text(
                        "首次启动会校验镜像、解压并准备所选工具，可能需要较久。可取消当前准备，清理完成后再重试；不会删除已有实例、用户文件或独立磁盘。",
                        color = WhaleMuted,
                        style = PrismTypography.footnote,
                    )
                }
                item("entries") {
                    SettingsGroup {
                        if (!record.deleting)
                            SettingsLink(AppIcons.Terminal, "进入终端", "此 Sandbox 内的 root Shell") {
                                openTerminal(record.id)
                            }
                        SettingsLink(AppIcons.Checklist, "高级属性", "归属、网络与环境信息") { advanced = true }
                    }
                }
            }
            if (advanced)
                SandboxAdvancedPage(record, info, storageCache, manager, operation != null) {
                    advanced = false
                }
        }
    }
    if (creating)
        SandboxCreateSheet(conversation, { creating = false }) {
            creating = false
            tab = SandboxPageTab.Sandboxes
            selected = it.id
        }
    deleting?.let { target ->
        WhaleSheet(
            "删除 Sandbox？",
            "将清除 ${target.name} 的系统文件、软件和配置。独立数据磁盘会保留。",
            { deleting = null },
        ) {
            DshaButton(
                onClick = {
                    manager.delete(target.id)
                    deleting = null
                },
                enabled = operations[target.id] == null,
                style = DshaButtonStyle.Danger,
            ) {
                DshaButtonLabel("确认删除")
            }
        }
    }
}
