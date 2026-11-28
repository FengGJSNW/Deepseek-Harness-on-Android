package dev.deepseek.mobile

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ConversationFilesSignal(
    val sessions: List<ConversationFileSessionChange>,
    val chatState: org.json.JSONObject,
    val historyRevision: Int,
)

private data class ConversationFilesChatKey(
    val rooms: List<ConversationFilesRoom>,
    val localRevision: Long,
    val historyRevision: Int,
)

private data class ConversationFilesSnapshot(
    val sessions: List<ConversationFilesCandidates>,
    val chat: ConversationFilesChatKey,
)

private data class ConversationFilesResult(
    val items: List<ConversationFileItem> = emptyList(),
    val loading: Boolean = true,
    val failed: Boolean = false,
)

@Composable
internal fun ConversationFilesPage(topInset: Dp) {
    val client = LocalRoleChat.current
    val restoreRevision = conversationFileRestoreRevision()
    // A new partition owns its result, preview and jobs. produceState keys alone do not reset
    // value.
    key(client, client.service, restoreRevision) {
        val thumbnails = remember { LibraryThumbnailCache() }
        CompositionLocalProvider(LocalLibraryThumbnails provides thumbnails) {
            ConversationFilesContent(topInset, client, client.service, restoreRevision)
        }
    }
}

@Composable
private fun ConversationFilesContent(
    topInset: Dp,
    client: RoleChatClient,
    service: String,
    restoreRevision: Long,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val navigate = LocalSettingsNavigation.current
    val jobs = rememberCoroutineScope()
    var retry by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(LibraryKind.ALL) }
    var creating by remember { mutableStateOf(false) }
    var listView by remember { mutableStateOf(false) }
    var newestFirst by remember { mutableStateOf(true) }
    var detailKey by remember { mutableStateOf("") }
    var uploading by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<LocalAttachment?>(null) }
    var opening by remember { mutableStateOf("") }
    var openError by remember { mutableStateOf("") }
    var sourceOpening by remember { mutableStateOf("") }
    val uploadPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty() && !uploading)
                jobs.launch {
                    uploading = true
                    openError = ""
                    try {
                        val uploaded =
                            importLibraryFiles(context, uris) {
                                client.service == service &&
                                    BackupRestoreEvents.revision.value == restoreRevision
                            }
                        if (uploaded.isNotEmpty()) openError = uploaded
                        kind = LibraryKind.ALL
                        query = ""
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        openError = "上传失败，请重新选择文件"
                    } finally {
                        uploading = false
                    }
                }
        }
    val result by
        key(retry, lifecycle) {
            produceState(ConversationFilesResult(), client, lifecycle) {
                try {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        value = ConversationFilesResult()
                        val cache = ConversationFileCache()
                        var historyRevision by mutableIntStateOf(0)
                        if (service != "local")
                            launch {
                                conversationFileHistoryChanges(context, service).collect {
                                    historyRevision++
                                }
                            }
                        var workKey: List<ConversationFilesCandidates>? = null
                        var workItems = emptyList<ConversationFileItem>()
                        var chatKey: ConversationFilesChatKey? = null
                        var chatItems = emptyList<ConversationFileItem>()
                        snapshotFlow {
                                ConversationFilesSignal(
                                    captureConversationFileSessions(
                                        AssistantState.sessions.toList(),
                                    ),
                                    client.state,
                                    historyRevision,
                                )
                            }
                            .flowOn(Dispatchers.Main.immediate)
                            .coalesceConversationFileChanges()
                            .map { signal ->
                                ConversationFilesSnapshot(
                                    cache.prepareWork(
                                        recentConversationFileSessions(signal.sessions),
                                    ),
                                    ConversationFilesChatKey(
                                        conversationFilesRooms(signal.chatState),
                                        if (service == "local") signal.chatState.optLong("revision")
                                        else 0L,
                                        signal.historyRevision,
                                    ),
                                )
                            }
                            .distinctUntilChanged()
                            .conflate()
                            .flowOn(Dispatchers.Default)
                            .collectLatest { snapshot ->
                                value = value.copy(loading = true, failed = false)
                                try {
                                    val items =
                                        withContext(Dispatchers.IO) {
                                            if (workKey != snapshot.sessions) {
                                                workItems =
                                                    cache.loadWork(context, snapshot.sessions)
                                                workKey = snapshot.sessions
                                            }
                                            if (chatKey != snapshot.chat) {
                                                chatItems =
                                                    loadChatConversationFiles(
                                                        context,
                                                        client,
                                                        service,
                                                        snapshot.chat.rooms,
                                                    )
                                                chatKey = snapshot.chat
                                            }
                                            (workItems + chatItems)
                                                .sortedByDescending { it.updatedAt }
                                                .distinctBy { it.key }
                                        }
                                    if (
                                        client.service == service &&
                                            BackupRestoreEvents.revision.value == restoreRevision
                                    ) {
                                        value = ConversationFilesResult(items, loading = false)
                                    }
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    value = value.copy(loading = false, failed = true)
                                }
                            }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Includes failures when subscribing to downloaded-history changes.
                    value = value.copy(loading = false, failed = true)
                }
            }
        }
    val activeService = client.service
    val visible =
        remember(result.items, query, activeService, kind, newestFirst) {
            val term = query.trim()
            result.items
                .filter {
                    // Hide previous-service rows, including while refresh is pending or failed.
                    (it.workSession.isNotEmpty() || it.chatService == activeService) &&
                        (kind == LibraryKind.ALL || libraryKind(it.name, it.mime) == kind) &&
                        (term.isEmpty() ||
                            it.name.contains(term, true) ||
                            it.conversation.contains(term, true))
                }
                .let {
                    if (newestFirst) it.sortedByDescending { file -> file.updatedAt }
                    else it.sortedBy { file -> file.updatedAt }
                }
        }
    fun open(item: ConversationFileItem) {
        if (opening.isNotEmpty()) return
        opening = item.key
        openError = ""
        jobs.launch {
            try {
                if (item.workSession.isNotEmpty()) {
                    opened =
                        withContext(Dispatchers.IO) {
                                val store = AttachmentStore(context)
                                val file =
                                    if (item.legacyImage)
                                        store.legacyImage(item.id, item.workSession)
                                    else store.get(item.id)
                                check(file.sessionId == item.workSession)
                                store.file(item.id)
                                file
                            }
                            .takeIf {
                                client.service == service &&
                                    BackupRestoreEvents.revision.value == restoreRevision
                            }
                } else {
                    check(client.service == item.chatService) { "服务已切换，请刷新文件列表" }
                    val file = client.file(item.id, item.name)
                    check(
                        client.service == item.chatService &&
                            BackupRestoreEvents.revision.value == restoreRevision,
                    ) {
                        "文件来源已变化，请刷新文件列表"
                    }
                    val uri =
                        FileProvider.getUriForFile(
                            context,
                            context.packageName + ".chat.media",
                            file,
                        )
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, item.mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            },
                            settingText("打开文件", "Open file"),
                        ),
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                openError =
                    settingText(
                        "文件暂时无法打开，可能已移除或服务离线。",
                        "The file may have been removed or its service is offline.",
                    )
            } finally {
                opening = ""
            }
        }
    }
    fun viewSource(item: ConversationFileItem) {
        if (sourceOpening.isNotEmpty()) return
        openError = ""
        if (BackupRestoreEvents.revision.value != restoreRevision || client.service != service)
            return
        if (item.workSession.isEmpty()) {
            try {
                if (
                    item.chatService == service &&
                        client.openMessage(item.chatService, item.chatRoom, item.chatMessageId)
                ) {
                    AssistantState.switchMode("chat")
                    navigate("conversation")
                } else
                    openError =
                        client.status.ifBlank {
                            settingText(
                                "来源消息不可用，仍可打开文件。",
                                "Source unavailable; the file can still be opened.",
                            )
                        }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                openError =
                    settingText(
                        "来源消息暂时不可用，仍可打开文件。",
                        "Source unavailable; the file can still be opened.",
                    )
            }
            return
        }
        sourceOpening = item.key
        jobs.launch {
            try {
                val session = AssistantState.sessions.firstOrNull { it.id == item.workSession }
                val messages = session?.messages?.toList().orEmpty()
                val entry =
                    withContext(Dispatchers.Default) {
                        conversationWorkFileSource(item, session?.id.orEmpty(), messages)
                    }
                check(
                    entry != null &&
                        AssistantState.sessions.any { it === session } &&
                        session?.messages?.getOrNull(item.workMessageIndex) === entry,
                ) {
                    "来源消息已移除或变更"
                }
                if (
                    client.service == service &&
                        BackupRestoreEvents.revision.value == restoreRevision
                ) {
                    AssistantState.switchMode("work")
                    AssistantState.select(item.workSession)
                    navigate("conversation")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                openError =
                    settingText(
                        "来源消息已移除或变更，仍可打开文件。",
                        "The source changed or was removed; the file can still be opened.",
                    )
            } finally {
                sourceOpening = ""
            }
        }
    }
    LazyVerticalGrid(
        columns = if (listView) GridCells.Fixed(1) else GridCells.Adaptive(148.dp),
        Modifier.fillMaxSize().testTag("conversation-files"),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topInset + 12.dp,
                bottom = pageBottomInset + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        settingText("收集、预览与管理你的资料", "Collect, preview and manage your resources"),
                        Modifier.weight(1f),
                        color = WhaleMuted,
                        style = PrismTypography.footnote,
                    )
                    DshaIconButton(
                        label = "添加资料",
                        onClick = { creating = true },
                        enabled = !uploading,
                    ) {
                        Icon(AppIcons.Add, null, Modifier.size(21.dp))
                    }
                }
                LibraryTypeSelector(kind) { kind = it }
                val searchFocus = remember { FocusRequester() }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PrismSearchField(
                        query,
                        { query = it },
                        placeholder = settingText("搜索资料名称", "Search resources"),
                        actionLabel = settingText("搜索资料", "Search resources"),
                        action = { searchFocus.requestFocus() },
                        modifier =
                            Modifier.weight(1f)
                                .height(48.dp)
                                .background(settingsInsetColor, ContinuousShape(24.dp)),
                        fieldModifier =
                            Modifier.focusRequester(searchFocus)
                                .testTag("conversation-files-search"),
                    )
                    DshaTextButton({ newestFirst = !newestFirst }) {
                        DshaButtonLabel(if (newestFirst) "最近添加" else "最早添加")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (kind == LibraryKind.ALL) "全部资料" else kind.title,
                        style = PrismTypography.headline,
                    )
                    Text(
                        "${visible.size} 项",
                        Modifier.weight(1f).padding(start = 8.dp),
                        color = WhaleMuted,
                        style = PrismTypography.caption,
                    )
                    DshaTextButton({ listView = !listView }) {
                        DshaButtonLabel(if (listView) "网格视图" else "列表视图")
                    }
                }
                if (uploading) Text("正在导入资料…", color = WhaleMuted, style = PrismTypography.footnote)
                if (client.service != "local")
                    Text(
                        settingText(
                            "远程聊天仅显示本机已加载的消息附件。",
                            "Remote chat includes attachments from downloaded messages.",
                        ),
                        color = WhaleMuted,
                        style = PrismTypography.footnote,
                        modifier = Modifier.padding(10.dp),
                    )
                if (result.loading)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                if (result.failed) {
                    Text(settingText("暂时无法更新文件列表", "Unable to refresh files"), color = WhaleMuted)
                    DshaButton({ retry++ }) { DshaButtonLabel(settingText("重试", "Retry")) }
                }
                if (openError.isNotEmpty())
                    Text(openError, color = WhaleMuted, style = PrismTypography.footnote)
                if (!result.loading && !result.failed && visible.isEmpty())
                    Text(
                        if (query.isBlank())
                            settingText("还没有已发送或交付的文件", "No files have been sent or delivered yet")
                        else settingText("没有匹配的文件", "No matching files"),
                        color = WhaleMuted,
                        modifier = Modifier.padding(16.dp),
                    )
            }
        }
        items(visible, key = { it.key }) { file ->
            LibraryFileCard(file, listView, detail = { detailKey = file.key })
        }
    }
    result.items
        .firstOrNull { it.key == detailKey }
        ?.let { file ->
            LibraryFileDetail(
                file,
                opening == file.key,
                sourceOpening == file.key,
                close = { detailKey = "" },
                open = {
                    detailKey = ""
                    open(file)
                },
                source = {
                    detailKey = ""
                    viewSource(file)
                },
            )
        }
    if (creating)
        LibraryCreateSheet(
            { creating = false },
            upload = {
                creating = false
                runCatching { uploadPicker.launch(arrayOf("*/*")) }
                    .onFailure { openError = "无法打开文件选择器，请稍后重试" }
            },
        ) { selected ->
            creating = false
            val session = AssistantState.addSession()
            session.draft =
                when (selected) {
                    LibraryKind.DOCUMENT -> "帮我创建一份文档，内容是："
                    LibraryKind.SLIDES -> "帮我制作一份演示文稿，主题是："
                    LibraryKind.SHEETS -> "帮我创建一份电子表格，需求是："
                    LibraryKind.IMAGE -> "帮我生成一张图片，画面是："
                    LibraryKind.WEB -> "帮我制作一个网页，需求是："
                    else -> "帮我创建一份资料，需求是："
                }
            AssistantState.persist()
            AssistantState.switchMode("work")
            navigate("conversation")
        }
    opened?.let { file ->
        CenterIsland({ opened = null }) {
            var source by remember(file.id) { mutableStateOf(false) }
            Column(
                Modifier.fillMaxWidth().height(appWindowSize().height * .72f),
            ) {
                if (file.isHtml && !source) {
                    CompositionLocalProvider(LocalWorkspaceTopInset provides 0.dp) {
                        HtmlWorkspace(file, viewSource = { source = true })
                    }
                } else {
                    if (file.isHtml)
                        DshaTonalButton({ source = false }, Modifier.padding(12.dp)) {
                            DshaButtonLabel(settingText("返回网页预览", "Back to preview"))
                        }
                    AttachmentPreview(
                        file,
                        Modifier.fillMaxWidth().weight(1f),
                        closeImage = { opened = null },
                    )
                }
            }
        }
    }
}
