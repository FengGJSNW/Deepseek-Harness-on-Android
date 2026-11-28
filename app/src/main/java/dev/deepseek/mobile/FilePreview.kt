package dev.deepseek.mobile

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.DocumentsContract
import android.widget.ImageView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object FilePreviewState {
    var requested by mutableStateOf("")
        private set

    fun open(id: String) {
        if (AttachmentStore.valid(id)) requested = id
    }

    fun clear() {
        requested = ""
    }
}

@Composable
internal fun AttachmentCard(
    id: String,
    upload: Boolean = false,
    removable: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val store = remember(context) { AttachmentStore(context) }
    val info by
        produceState<LocalAttachment?>(null, id) {
            value = withContext(Dispatchers.IO) { runCatching { store.get(id) }.getOrNull() }
        }
    val file = info ?: return
    val isUpload = upload || removable != null
    Surface(
        onClick = { FilePreviewState.open(id) },
        color = if (isUpload) Color.White else Color(0xFFFAF9F6),
        shape = ContinuousShape(DshaSurface.corner),
        border = BorderStroke(.8.dp, if (isUpload) ReadingStyle.workLine else ReadingStyle.line),
        modifier = Modifier.widthIn(max = 330.dp).fillMaxWidth().testTag("file-card-$id"),
    ) {
        Column {
            Row(
                Modifier.padding(
                    start = 13.dp,
                    end = if (removable == null) 11.dp else 3.dp,
                    top = 13.dp,
                    bottom = 13.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(34.dp)
                        .background(
                            if (isUpload) Color(0xFFF2F2F2) else Color(0xFFEDEBE5),
                            ContinuousShape(8.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (file.mime.startsWith("image/")) AppIcons.Image
                        else AppIcons.Description,
                        null,
                        Modifier.size(20.dp),
                        tint = if (isUpload) WhaleMuted else Color(0xFF82786A),
                    )
                }
                Column(Modifier.weight(1f, false).padding(start = 11.dp)) {
                    Text(
                        file.name,
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${file.name.substringAfterLast('.',"文件").uppercase()} · ${formatFileSize(file.size)}",
                        fontSize = 10.sp,
                        color = WhaleMuted,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                if (removable != null)
                    DshaIconButton(label = "移除文件附件", onClick = removable, size = 44.dp) {
                        Icon(AppIcons.Close, null, Modifier.size(15.dp), tint = WhaleMuted)
                    }
            }
        }
    }
}

internal fun formatFileSize(size: Long) =
    when {
        size >= 1048576 -> "%.1f MB".format(size / 1048576f)
        size >= 1024 -> "%.1f KB".format(size / 1024f)
        else -> "$size B"
    }

private val LocalAttachment.isPreviewImage: Boolean
    get() = mime.startsWith("image/") && mime != "image/svg+xml"

@Composable
internal fun FilePreview() {
    val request = FilePreviewState.requested
    val sessionId = AssistantState.selectedId
    val context = LocalContext.current
    var image by remember(sessionId) { mutableStateOf<LocalAttachment?>(null) }
    LaunchedEffect(request, sessionId) {
        if (request.isBlank()) return@LaunchedEffect
        val file =
            try {
                withContext(Dispatchers.IO) { AttachmentStore(context).get(request) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                null
            }
        currentCoroutineContext().ensureActive()
        if (FilePreviewState.requested != request || AssistantState.selectedId != sessionId)
            return@LaunchedEffect
        FilePreviewState.clear()
        when {
            file == null -> AssistantState.error = "文件已不可用"
            file.isPreviewImage -> image = file
            else -> {
                image = null
                WorkspaceState.open(
                    if (file.isHtml) WorkspaceTab.Html(file) else WorkspaceTab.Document(file),
                )
            }
        }
    }
    image?.let { file ->
        CenterIsland({ image = null }) {
            AttachmentPreview(
                file,
                Modifier.fillMaxWidth()
                    .height(
                        appWindowSize().height * .72f,
                    )
                    .testTag("file-preview"),
                closeImage = { image = null },
            )
        }
    }
}

@Composable
internal fun DocumentWorkspace(file: LocalAttachment) {
    AttachmentPreview(file, Modifier.fillMaxSize().testTag("workspace-document"))
}

@Composable
internal fun WorkspaceFiles(sessionId: String) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val restoreRevision = conversationFileRestoreRevision()
    var retry by remember(sessionId) { mutableIntStateOf(0) }
    val active =
        WorkspaceState.visible &&
            WorkspaceState.sessionId == sessionId &&
            WorkspaceState.selected == WorkspaceTab.Files
    val result by
        key(sessionId, restoreRevision, retry) {
            produceState<Result<List<LocalAttachment>>?>(null, context, lifecycle, active) {
                // Keep the last frame while the workspace closes; stop its work immediately.
                if (!active) return@produceState
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    val cache = ConversationFileCache()
                    value = null
                    try {
                        conversationFileWorkspaceChanges(context, sessionId)
                            .coalesceConversationFileChanges()
                            .map {
                                val changes =
                                    captureConversationFileSessions(
                                        AssistantState.sessions.filter { it.id == sessionId },
                                    )
                                withContext(Dispatchers.Default) {
                                    cache.prepareWork(
                                        changes.map {
                                            // This page keeps the whole current conversation.
                                            ConversationFilesSession(
                                                it.id,
                                                it.title,
                                                it.messages.entries,
                                            )
                                        },
                                    )
                                }
                            }
                            .collectLatest { candidates ->
                                if (BackupRestoreEvents.revision.value != restoreRevision)
                                    return@collectLatest
                                try {
                                    val loaded =
                                        withContext(Dispatchers.IO) {
                                            cache
                                                .loadWork(context, candidates)
                                                // FilePreviewState opens metadata-backed files
                                                // only.
                                                .filterNot { it.legacyImage }
                                                .sortedByDescending { it.updatedAt }
                                                .map {
                                                    LocalAttachment(
                                                        it.id,
                                                        it.workSession,
                                                        it.name,
                                                        it.mime,
                                                        it.size,
                                                    )
                                                }
                                        }
                                    if (BackupRestoreEvents.revision.value == restoreRevision)
                                        value = Result.success(loaded)
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (error: Exception) {
                                    if (BackupRestoreEvents.revision.value == restoreRevision)
                                        value = Result.failure(error)
                                }
                            }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        if (BackupRestoreEvents.revision.value == restoreRevision)
                            value = Result.failure(error)
                    }
                }
            }
        }
    val files = result?.getOrNull().orEmpty()
    // Capture load state for the lazy item: loading and failure both have an empty file list.
    val loading = result == null
    val failed = result?.isFailure == true
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = LocalWorkspaceTopInset.current,
                bottom = 16.dp,
            ),
    ) {
        item {
            Text("会话文件", Modifier.padding(vertical = 14.dp), fontSize = 17.sp)
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed -> {
                    Text("暂时无法更新会话文件", color = WhaleMuted, fontSize = 13.sp)
                }
                files.isEmpty() ->
                    Text("本会话已发送的附件和 Agent 明确交付的文件会显示在这里。", color = WhaleMuted, fontSize = 13.sp)
            }
            DshaTonalButton({ retry++ }, Modifier.padding(vertical = 8.dp)) {
                DshaButtonLabel(if (failed) "重试" else "刷新")
            }
        }
        items(files, key = { it.id }) { file ->
            SettingsLink(
                when {
                    file.isPreviewImage -> AppIcons.Image
                    file.isHtml -> AppIcons.Globe
                    else -> AppIcons.Description
                },
                file.name,
                formatFileSize(file.size),
            ) {
                FilePreviewState.open(file.id)
            }
        }
    }
}

@Composable
internal fun AttachmentPreview(
    file: LocalAttachment,
    modifier: Modifier,
    closeImage: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val id = file.id
    val store = remember(context) { AttachmentStore(context) }
    var settings by remember(id) { mutableStateOf(false) }
    val content by
        key(store, id) {
            produceState<Result<File>?>(null) {
                try {
                    val loaded = withContext(Dispatchers.IO) { store.file(id) }
                    currentCoroutineContext().ensureActive()
                    value = Result.success(loaded)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    value = Result.failure(error)
                }
            }
        }
    val pageColor = MaterialTheme.colorScheme.surfaceContainerLow
    Surface(modifier, color = pageColor) {
        FadingHeaderLayout(
            height = LocalWorkspaceTopInset.current + 54.dp,
            sharedTop = LocalWorkspaceTopInset.current,
            color = pageColor,
            header = {
                Column {
                    Spacer(Modifier.height(LocalWorkspaceTopInset.current))
                    Row(
                        Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (closeImage != null)
                            SmallIcon(AppIcons.ArrowBack, "关闭预览", action = closeImage)
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(
                                file.name,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(formatFileSize(file.size), fontSize = 10.sp, color = WhaleMuted)
                        }
                        val change =
                            ChangeState.changes.lastOrNull {
                                it.taskId == file.sourceTask && it.path == file.sourcePath
                            }
                        if (change != null)
                            SmallIcon(AppIcons.Diff, "查看文件改动") { ChangeState.selected = change }
                        LiquidMenuAnchor(
                            settings,
                            { settings = false },
                            toggleAnchor = true,
                            placement = MenuPlacement.Below,
                            anchor = {
                                SmallIcon(AppIcons.Settings, "预览设置") { settings = !settings }
                            },
                        ) {
                            fun launch(intent: Intent) {
                                runCatching { context.startActivity(intent) }
                                    .onFailure { AgentService.current?.toast("没有可处理此文件的应用，请先导出副本") }
                                settings = false
                            }
                            val uri = AttachmentDocuments.uri(context, id)
                            GlassMenuRow(AppIcons.FolderOpen, "在文件管理器中查看", "只读会话文件目录", false) {
                                val folder = AttachmentDocuments.sessionUri(context, file.sessionId)
                                val browse =
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(
                                            folder,
                                            DocumentsContract.Document.MIME_TYPE_DIR,
                                        )
                                        .addFlags(
                                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                                        )
                                if (browse.resolveActivity(context.packageManager) != null)
                                    launch(browse)
                                else {
                                    MainActivity.current?.browseAttachmentFolder(folder)
                                    settings = false
                                }
                            }
                            GlassMenuRow(AppIcons.ArrowOut, "在其他应用中打开", "原始文件 · 只读", false) {
                                val intent =
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(uri, file.mime)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                intent.clipData = ClipData.newRawUri(file.name, uri)
                                launch(Intent.createChooser(intent, "打开 ${file.name}"))
                            }
                            GlassMenuRow(AppIcons.Description, "导出副本", "保存到你选择的位置，便于编辑", false) {
                                MainActivity.current?.exportAttachment(id)
                                settings = false
                            }
                            GlassMenuRow(AppIcons.Paperclip, "分享文件", "", false) {
                                val intent =
                                    Intent(Intent.ACTION_SEND)
                                        .setType(file.mime)
                                        .putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                intent.clipData = ClipData.newRawUri(file.name, uri)
                                launch(Intent.createChooser(intent, "分享文件"))
                            }
                        }
                    }
                }
            },
        ) { topInset ->
            Box(Modifier.fillMaxSize()) {
                val result = content
                val data = result?.getOrNull()
                when {
                    result == null ->
                        CircularProgressIndicator(
                            Modifier.align(Alignment.Center).size(26.dp),
                            strokeWidth = 2.dp,
                        )
                    data == null ->
                        Text("文件已不可用", Modifier.align(Alignment.Center), color = WhaleMuted)
                    file.isPreviewImage ->
                        Box(Modifier.padding(top = topInset)) { ImagePreview(data) }
                    file.mime.startsWith("audio/") ->
                        AudioPreview(data, Modifier.align(Alignment.Center))
                    file.mime == "application/pdf" -> PdfPreview(data, topInset)
                    else -> TextDocumentPreview(store, file, topInset)
                }
            }
        }
    }
}

@Composable
private fun AudioPreview(file: File, modifier: Modifier) {
    var player by remember(file) { mutableStateOf<android.media.MediaPlayer?>(null) }
    var playing by remember(file) { mutableStateOf(false) }
    var failed by remember(file) { mutableStateOf(false) }
    var duration by remember(file) { mutableIntStateOf(0) }
    var position by remember(file) { mutableIntStateOf(0) }
    var scrub by remember(file) { mutableStateOf<Float?>(null) }
    DisposableEffect(file) {
        val media = android.media.MediaPlayer()
        media.setOnPreparedListener {
            duration = it.duration.coerceAtLeast(0)
            player = it
        }
        media.setOnCompletionListener {
            playing = false
            position = 0
            it.seekTo(0)
        }
        media.setOnErrorListener { _, _, _ ->
            failed = true
            playing = false
            player = null
            true
        }
        runCatching {
            file.inputStream().use { media.setDataSource(it.fd) }
            media.prepareAsync()
        }
            .onFailure { failed = true }
        onDispose {
            media.setOnCompletionListener(null)
            media.setOnPreparedListener(null)
            media.setOnErrorListener(null)
            media.release()
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && playing) {
                    player?.pause()
                    playing = false
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing, player) {
        while (playing) {
            position = player?.currentPosition?.coerceIn(0, duration) ?: 0
            kotlinx.coroutines.delay(120)
        }
    }
    Column(modifier.widthIn(max = 330.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DshaIconButton(
                label = if (playing) "停止播放" else "播放语音",
                onClick = {
                    player?.let {
                        if (playing) {
                            it.pause()
                            it.seekTo(0)
                            position = 0
                        } else it.start()
                        playing = !playing
                    }
                },
                enabled = player != null,
            ) {
                Icon(if (playing) AppIcons.Stop else AppIcons.Play, null)
            }
            Text(
                if (failed) "音频无法播放"
                else audioTime((scrub?.toInt() ?: position)) + " / " + audioTime(duration),
                style = PrismTypography.footnote,
                color = WhaleMuted,
            )
        }
        CleanSlider(
            value = scrub ?: position.toFloat(),
            onValueChange = { scrub = it },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = player != null && duration > 0,
            modifier = Modifier.fillMaxWidth().testTag("audio-seek"),
            showStepButtons = false,
            label = "音频播放进度",
            valueDescription = audioTime(scrub?.toInt() ?: position) + " / " + audioTime(duration),
            onValueChangeCancelled = { scrub = null },
            onValueChangeFinished = {
                scrub?.toInt()?.let {
                    player?.seekTo(it)
                    position = it
                }
                scrub = null
            },
        )
    }
}

private fun audioTime(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
private fun ImagePreview(file: File) {
    var zoom by remember(file) { mutableFloatStateOf(1f) }
    var pan by remember(file) { mutableStateOf(Offset.Zero) }
    var failed by remember(file) { mutableStateOf(false) }
    val drawable by
        produceState<android.graphics.drawable.Drawable?>(null, file) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) {
                            decoder,
                            info,
                            _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val scale = 2048f / maxOf(info.size.width, info.size.height, 2048)
                            decoder.setTargetSize(
                                (info.size.width * scale).toInt().coerceAtLeast(1),
                                (info.size.height * scale).toInt().coerceAtLeast(1),
                            )
                        }
                    }
                        .getOrNull()
                }
            failed = value == null
        }
    val image = drawable
    if (image == null)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                if (failed) "图片无法解码，可通过右上角打开原文件。" else "正在读取图片…",
                color = WhaleMuted,
                modifier = Modifier.padding(24.dp),
            )
        }
    else
        Box(
            Modifier.fillMaxSize()
                .clip(ContinuousShape(0.dp))
                .testTag("image-preview-canvas")
                .semantics { stateDescription = "缩放 ${(zoom * 100).toInt()}%" }
                .pointerInput(file) {
                    detectTransformGestures { _, offset, scale, _ ->
                        zoom = (zoom * scale).coerceIn(1f, 5f)
                        pan =
                            if (zoom <= 1f) Offset.Zero
                            else
                                (pan + offset).let {
                                    Offset(
                                        it.x.coerceIn(
                                            -size.width * zoom / 2,
                                            size.width * zoom / 2,
                                        ),
                                        it.y.coerceIn(
                                            -size.height * zoom / 2,
                                            size.height * zoom / 2,
                                        ),
                                    )
                                }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
                update = {
                    it.setImageDrawable(image)
                    (image as? android.graphics.drawable.Animatable)?.start()
                },
                modifier =
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = pan.x
                        translationY = pan.y
                    },
                onRelease = { (image as? android.graphics.drawable.Animatable)?.stop() },
            )
        }
}

private sealed interface PdfDocumentLoad {
    data object Loading : PdfDocumentLoad

    data class Ready(val document: PdfPreviewDocument, val pageCount: Int) : PdfDocumentLoad

    data class Failed(val message: String) : PdfDocumentLoad
}

private sealed interface PdfPageLoad {
    data object Loading : PdfPageLoad

    data class Ready(val bitmap: Bitmap) : PdfPageLoad

    data class Failed(val message: String) : PdfPageLoad
}

@Composable
internal fun PdfPreview(
    file: File,
    topInset: androidx.compose.ui.unit.Dp,
    openDocument: (File) -> PdfPreviewDocument = { PdfPreviewDocument(it) },
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var retry by remember(file) { mutableIntStateOf(0) }
    // A produceState key restarts its producer but does not reset its retained value.
    // Recreate the entire state partition so old pages cannot appear in the next file.
    key(file, retry, lifecycle) {
        val loaded by
            produceState<PdfDocumentLoad>(PdfDocumentLoad.Loading) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    var document: PdfPreviewDocument? = null
                    value = PdfDocumentLoad.Loading
                    try {
                        val opened = openDocument(file)
                        document = opened
                        val count = withContext(Dispatchers.IO) { opened.pageCount() }
                        currentCoroutineContext().ensureActive()
                        value = PdfDocumentLoad.Ready(opened, count)
                        awaitCancellation()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: OutOfMemoryError) {
                        currentCoroutineContext().ensureActive()
                        value = PdfDocumentLoad.Failed("内存不足，暂时无法预览 PDF。可通过右上角打开原文件。")
                    } catch (error: Exception) {
                        currentCoroutineContext().ensureActive()
                        value = PdfDocumentLoad.Failed("PDF 无法预览，可能已加密或损坏。可通过右上角打开原文件。")
                    } finally {
                        document?.let { opened ->
                            opened.requestClose()
                            // Remove displayed references before waiting for in-flight native work.
                            if (value is PdfDocumentLoad.Ready) value = PdfDocumentLoad.Loading
                            withContext(NonCancellable + Dispatchers.IO) {
                                try {
                                    opened.close()
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (error: Exception) {
                                    android.util.Log.w(
                                        "PdfPreview",
                                        "Unable to close PDF renderer",
                                        error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        when (val result = loaded) {
            PdfDocumentLoad.Loading ->
                Text(
                    "正在读取 PDF…",
                    Modifier.padding(start = 24.dp, top = topInset + 24.dp, end = 24.dp),
                    color = WhaleMuted,
                )
            is PdfDocumentLoad.Failed ->
                DocumentPreviewFailure(
                    result.message,
                    { retry++ },
                    Modifier.padding(start = 24.dp, top = topInset + 24.dp, end = 24.dp),
                )
            is PdfDocumentLoad.Ready ->
                key(result.document) {
                    PdfDocumentPages(result.document, result.pageCount, topInset)
                }
        }
    }
}

@Composable
private fun PdfDocumentPages(
    document: PdfPreviewDocument,
    totalPages: Int,
    topInset: androidx.compose.ui.unit.Dp,
) {
    val count = totalPages.coerceAtMost(500)
    val scroll = rememberLazyListState()
    val visiblePages by
        remember(scroll) {
            derivedStateOf {
                scroll.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }.toSet()
            }
        }
    LazyColumn(
        Modifier.fillMaxSize().testTag("pdf-pages"),
        state = scroll,
        contentPadding =
            PaddingValues(start = 14.dp, end = 14.dp, top = topInset + 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (totalPages == 0) item { Text("PDF 没有可预览的页面。", color = WhaleMuted) }
        if (totalPages > count)
            item {
                Text("仅预览前 $count 页，完整内容请打开原文件。", color = WhaleMuted, fontSize = 12.sp)
            }
        items(count, key = { it }) { index ->
            PdfDocumentPage(document, index, count, index in visiblePages)
        }
    }
}

@Composable
private fun PdfDocumentPage(
    document: PdfPreviewDocument,
    index: Int,
    count: Int,
    visible: Boolean,
) {
    var retry by remember(document, index) { mutableIntStateOf(0) }
    // Keep only geometry in LazyColumn's saveable item state, never page pixels.
    var aspect by rememberSaveable(document, index) { mutableFloatStateOf(0f) }
    val loaded by
        key(document, index, visible, retry) {
            produceState<PdfPageLoad>(PdfPageLoad.Loading) {
                if (!visible) return@produceState
                // Assign inside IO: prompt cancellation during dispatcher return must not lose
                // the only reference to an allocated, not-yet-published bitmap.
                var unpublished: Bitmap? = null
                try {
                    withContext(Dispatchers.IO) { unpublished = document.render(index) }
                    currentCoroutineContext().ensureActive()
                    val bitmap = checkNotNull(unpublished)
                    aspect = bitmap.width.toFloat() / bitmap.height
                    value = PdfPageLoad.Ready(bitmap)
                    unpublished = null
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: OutOfMemoryError) {
                    currentCoroutineContext().ensureActive()
                    value = PdfPageLoad.Failed("第 ${index + 1} 页预览内存不足，请重试或打开原文件。")
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    value = PdfPageLoad.Failed("第 ${index + 1} 页无法载入，其他页面仍可查看。")
                } finally {
                    unpublished?.recycle()
                }
            }
        }
    val placeholder =
        if (aspect > 0f) Modifier.fillMaxWidth().heightIn(min = 240.dp).aspectRatio(aspect)
        else Modifier.fillMaxWidth().height(240.dp)
    Column {
        // No offscreen preloading. Each visible slot is at least 240dp tall; the number of
        // retained images depends on viewport height, never on the document's page count.
        when (val result = loaded) {
            is PdfPageLoad.Ready ->
                Image(
                    result.bitmap.asImageBitmap(),
                    "PDF 第 ${index + 1} 页",
                    Modifier.fillMaxWidth().heightIn(min = 240.dp).background(Color.White),
                )
            PdfPageLoad.Loading ->
                Box(
                    placeholder,
                    contentAlignment = Alignment.Center,
                ) {
                    Text("载入第 ${index + 1} 页…", color = WhaleMuted)
                }
            is PdfPageLoad.Failed ->
                DocumentPreviewFailure(
                    result.message,
                    { retry++ },
                    Modifier.fillMaxWidth().heightIn(min = 240.dp).padding(20.dp),
                    retryLabel = "重试此页",
                )
        }
        // Published images can still be held by hardware draw commands. Release references
        // on visibility/key changes and let Android collect them; never recycle drawn pixels.
        Text(
            "${index + 1} / $count",
            fontSize = 10.sp,
            color = WhaleMuted,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp),
        )
    }
}

@Composable
private fun DocumentPreviewFailure(
    message: String,
    retry: () -> Unit,
    modifier: Modifier = Modifier,
    retryLabel: String = "重试",
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(message, color = WhaleMuted)
        DshaActionRow {
            DshaTonalButton(retry) { DshaButtonLabel(retryLabel) }
        }
    }
}

@Composable
internal fun TextDocumentPreview(
    store: AttachmentStore,
    file: LocalAttachment,
    topInset: androidx.compose.ui.unit.Dp,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var retry by remember(store, file) { mutableIntStateOf(0) }
    key(store, file, retry, lifecycle) {
        val loaded by
            produceState<Result<String>?>(null) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    value = null
                    try {
                        val text =
                            withContext(Dispatchers.IO) {
                                currentCoroutineContext().ensureActive()
                                store.text(file.id, 200000).also {
                                    currentCoroutineContext().ensureActive()
                                }
                            }
                        currentCoroutineContext().ensureActive()
                        value = Result.success(text)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        currentCoroutineContext().ensureActive()
                        value = Result.failure(error)
                    }
                }
            }
        SelectionContainer(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 22.dp, end = 22.dp, top = topInset + 22.dp, bottom = 22.dp)
                    .background(MaterialTheme.colorScheme.surface, ContinuousShape(18.dp))
                    .padding(20.dp),
            ) {
                if (file.name.substringAfterLast('.').lowercase() in setOf("docx", "xlsx", "pptx"))
                    Text(
                        "文档内容预览 · 完整排版请打开原文件",
                        fontSize = 11.sp,
                        color = WhaleMuted,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                val result = loaded
                when {
                    result == null -> Text("正在读取文档…", color = WhaleMuted)
                    result.isFailure ->
                        DocumentPreviewFailure(
                            "文档无法预览\n${result.exceptionOrNull()?.message?.take(240) ?: "读取失败"}\n可通过右上角打开原文件。",
                            { retry++ },
                        )
                    else -> {
                        val text = result.getOrThrow()
                        if (text.endsWith("\n…（内容已截断）"))
                            Text(
                                "仅显示前 200,000 个字符，完整内容请打开原文件。",
                                color = WhaleMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                        Text(text.ifEmpty { "（空白文档）" }, fontSize = 14.sp, lineHeight = 23.sp)
                    }
                }
            }
        }
    }
}
