package dev.deepseek.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

private fun renderSegment(c: RoleChatClient, p: JSONObject): String =
    when (p.optString("type")) {
        "text" -> p.optString("text")
        "at" ->
            "@" +
                if (p.optString("id") == "user") SettingsPreferences.name.ifBlank { "user" }
                else c.identity(p.getString("id"))
        "reply" -> {
            val id = p.getString("id")
            val quoted = c.messages.firstOrNull { it.optString("id") == id }
            "↪ " +
                if (quoted == null) "#" + id.take(8)
                else
                    c.identity(quoted.getString("author")) +
                        "：" +
                        quoted
                            .items("parts")
                            .firstOrNull()
                            ?.let { it.optString("text").ifBlank { it.optString("name", "消息") } }
                            .orEmpty()
                            .take(65)
        }
        else ->
            p.optString("name").ifBlank {
                when (p.optString("type")) {
                    "image" -> "图片"
                    "audio" -> "语音"
                    else -> "附件"
                }
            }
    }

/** Adjacent text/mentions share one fold; media and quotes keep their existing actions. */
@Composable
internal fun ChatBodyParts(
    mine: Boolean,
    parts: List<JSONObject>,
    message: String,
    onUserTextExpand: () -> Unit = {},
) {
    val c = LocalRoleChat.current
    var index = 0
    while (index < parts.size) {
        val start = index
        if (mine && parts[index].optString("type") in setOf("text", "at")) {
            while (index < parts.size && parts[index].optString("type") in setOf("text", "at")) {
                index++
            }
            val text = parts.subList(start, index).joinToString("\n") { renderSegment(c, it) }
            key(message, start) {
                UserMessageText(
                    text,
                    color = Color.White,
                    actionColor = Color.White,
                    onExpand = onUserTextExpand,
                )
            }
        } else {
            val part = parts[index]
            key(message, start) { ChatPart(mine, part, message) }
            index++
        }
    }
}

@Composable
internal fun ChatPart(mine: Boolean, p: JSONObject, message: String) {
    val c = LocalRoleChat.current
    val kind = p.getString("type")
    val ink = if (mine) Color.White else MaterialTheme.colorScheme.onSurface
    if (kind == "forward") {
        ForwardCard(p)
        return
    }
    if (kind == "photo_choices") {
        var show by remember { mutableStateOf(false) }
        ChatAction("选择已有照片") { show = true }
        if (show)
            WhaleSheet("可发送的照片", close = { show = false }) {
                p.items("choices").forEach { option ->
                    val image = option.getString("id")
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            c.act(
                                "photo",
                                chatJson("room" to c.room, "message" to message, "image" to image),
                            ) {
                                show = false
                            }
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RoleAvatar(image, "图", image, true)
                        Text(
                            option.optString("scene").ifBlank { "照片 " + image.take(6) },
                            Modifier.padding(start = 10.dp),
                        )
                    }
                }
            }
        return
    }
    if (kind !in setOf("audio", "image", "file", "sticker")) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(renderSegment(c, p), color = ink)
        }
        return
    }
    val id = p.getString("id")
    val scope = rememberCoroutineScope { kotlinx.coroutines.Dispatchers.Main.immediate }
    val ctx = LocalContext.current
    var file by remember(id) { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(id) { onDispose { player?.release() } }
    if (kind == "image" || kind == "sticker") {
        LaunchedEffect(id, c.online) {
            if ((mine || kind == "sticker") && file == null)
                runCatching { c.file(id) }
                    .onSuccess { file = it }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
        if (!mine && kind == "image")
            DshaInteractiveRow(
                AppIcons.Image,
                p.optString("name").ifBlank { "图片附件" },
                "点击预览",
                compact = true,
            ) {
                scope.launch {
                    runCatching { c.file(id) }
                        .onSuccess {
                            file = it
                            preview = true
                        }
                        .onFailure {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            c.status = it.message.orEmpty()
                        }
                }
            }
        else if (kind == "sticker" && file != null) ChatSticker(file!!)
        else if (file != null)
            AsyncImage(
                file,
                "图片预览",
                Modifier.sizeIn(maxWidth = 225.dp)
                    .height(142.dp)
                    .clip(ContinuousShape(10.dp))
                    .clickable { preview = true },
                contentScale = ContentScale.Fit,
            )
        else
            Box(Modifier.size(142.dp), contentAlignment = Alignment.Center) {
                Text("图片 · 待加载", color = ink)
            }
        if (preview)
            Dialog({ preview = false }) {
                var scale by remember { mutableFloatStateOf(1f) }
                Column(
                    Modifier.fillMaxWidth()
                        .clip(ContinuousShape(18.dp))
                        .background(MaterialTheme.colorScheme.surface),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AsyncImage(
                        file,
                        "大图",
                        Modifier.fillMaxWidth()
                            .heightIn(min = 260.dp, max = 600.dp)
                            .pointerInput(Unit) {
                                detectTransformGestures { _, _, zoom, _ ->
                                    scale = (scale * zoom).coerceIn(1f, 4f)
                                }
                            }
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            },
                        contentScale = ContentScale.Fit,
                    )
                    ChatAction("关闭大图") { preview = false }
                }
            }
    } else {
        val name = p.optString("name", "附件")
        Text(
            if (kind == "audio") (if (player == null) "▶ 播放语音" else "■ 停止播放")
            else
                name +
                    " · " +
                    android.text.format.Formatter.formatShortFileSize(ctx, p.optLong("size")),
            Modifier.clickable {
                    scope.launch {
                        runCatching {
                            if (kind == "audio" && player != null) {
                                player?.release()
                                player = null
                            } else {
                                val f = c.file(id, name)
                                if (kind == "audio") {
                                    val mp = MediaPlayer()
                                    player = mp
                                    mp.setOnPreparedListener { it.start() }
                                    mp.setOnCompletionListener {
                                        it.release()
                                        if (player === it) player = null
                                    }
                                    mp.setOnErrorListener { broken, _, _ ->
                                        broken.release()
                                        player = null
                                        c.status = "音频无法播放"
                                        true
                                    }
                                    mp.setDataSource(f.path)
                                    mp.prepareAsync()
                                } else {
                                    val uri =
                                        FileProvider.getUriForFile(
                                            ctx,
                                            ctx.packageName + ".chat.media",
                                            f,
                                        )
                                    ctx.startActivity(
                                        Intent.createChooser(
                                            Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(uri, p.getString("mime"))
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            },
                                            "打开文件",
                                        ),
                                    )
                                }
                            }
                        }
                            .onFailure {
                                if (it is kotlinx.coroutines.CancellationException) throw it
                                player?.release()
                                player = null
                                c.status = it.message.orEmpty()
                            }
                    }
                }
                .padding(vertical = 4.dp),
            color = ink,
        )
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun RoleComposer(
    active: Boolean = true,
    inputBoundary: ChatInputBoundary? = null,
    onVoiceOverlay: (VoiceOverlayState?) -> Unit = {},
) {
    val c = LocalRoleChat.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope { kotlinx.coroutines.Dispatchers.Main.immediate }
    val service = c.service
    val room = c.room
    val currentActive by rememberUpdatedState(active)
    var stickerRevision by remember(service) { mutableIntStateOf(0) }
    val stickerLibrary = rememberChatStickerLibrary(stickerRevision)
    val recentStore = remember(service) { RecentChatStickers(ctx, service) }
    var recent by remember(service) { mutableStateOf(recentStore.read()) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    var keyboardRequest by remember(room, service) { mutableIntStateOf(0) }
    var panel by remember(room, service) { mutableStateOf(ChatInputPanel.None) }
    val stickerTrayVisible = active && panel == ChatInputPanel.Stickers && c.panel.isBlank()
    LaunchedEffect(service, stickerTrayVisible) {
        // Role sheets retain this composer. Refresh when their edits become visible, or when
        // the tray opens, without tying a full library read to every received chat message.
        if (service == "local" && stickerTrayVisible) stickerRevision++
    }
    var mentions by remember(room, service) { mutableStateOf(false) }
    var mentionSuppressed by remember(room, service) { mutableStateOf(false) }
    var composerBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    var voice by remember(room, service) { mutableStateOf(false) }
    var releaseTarget by remember(room, service) { mutableStateOf(VoiceRelease.Send) }
    var uploads by remember(room, service) { mutableIntStateOf(0) }
    var pickerRoom by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var pickerService by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var camera by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var micRoom by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var micService by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var voiceLevel by remember(room, service) { mutableIntStateOf(0) }
    var recording by remember(room, service) { mutableStateOf<VoiceRecording?>(null) }
    val dir = remember { File(ctx.cacheDir, "chat-capture").apply { mkdirs() } }
    var editing by
        remember(room, service) {
            mutableStateOf(TextFieldValue(c.draft, TextRange(c.draft.length)))
        }
    val editor =
        if (editing.text == c.draft) editing else TextFieldValue(c.draft, TextRange(c.draft.length))
    fun updateEditor(next: TextFieldValue) {
        editing = next
        mentionSuppressed = false
        if (next.text != c.draft) c.compose(next.text)
    }
    fun showKeyboard() {
        panel = ChatInputPanel.None
        voice = false
        keyboardRequest++
    }
    fun openPanel(next: ChatInputPanel) {
        if (panel == next) {
            showKeyboard()
            return
        }
        focus.clearFocus()
        keyboard?.hide()
        voice = false
        panel = next
    }
    fun preparePicker() {
        if (panel == ChatInputPanel.Attachments) panel = ChatInputPanel.None
        pickerRoom = c.room
        pickerService = c.service
    }
    fun pickerCurrent() = c.room == pickerRoom && c.service == pickerService
    fun voiceNotice(problem: VoiceProblem) {
        c.status = problem.notice
        android.widget.Toast.makeText(ctx, problem.notice, android.widget.Toast.LENGTH_LONG).show()
    }
    val mic =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (c.room != micRoom || c.service != micService || !active)
                return@rememberLauncherForActivityResult
            val problem = if (granted) microphoneProblem(ctx) else VoiceProblem.Permission
            voice = problem == null
            if (problem != null) voiceNotice(problem)
            // Permission may arrive after the finger was lifted; never start automatically.
        }
    fun requestMicrophone() {
        micRoom = c.room
        micService = c.service
        mic.launch(Manifest.permission.RECORD_AUDIO)
    }
    LaunchedEffect(keyboardRequest) {
        if (keyboardRequest > 0) {
            requester.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(active) {
        if (!active) {
            panel = ChatInputPanel.None
            mentions = false
            voice = false
        }
    }
    LaunchedEffect(inputBoundary?.dismissal) {
        if ((inputBoundary?.dismissal ?: 0) > 0 && panel == ChatInputPanel.Stickers) {
            panel = ChatInputPanel.None
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    DisposableEffect(inputBoundary) {
        onDispose { inputBoundary?.open = false }
    }
    BackHandler(active && panel != ChatInputPanel.None && !mentions) { panel = ChatInputPanel.None }
    DisposableEffect(room, service, voice, active) {
        onDispose {
            recording?.cancel()
            recording = null
            releaseTarget = VoiceRelease.Send
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, room, service) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (
                    event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                        service == "local" &&
                        currentActive &&
                        panel == ChatInputPanel.Stickers &&
                        c.panel.isBlank()
                )
                    stickerRevision++
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                    recording?.cancel()
                    recording = null
                    onVoiceOverlay(null)
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val stickerQueue = remember(room, service) { kotlinx.coroutines.sync.Mutex() }

    fun sendSticker(load: suspend () -> JSONObject) {
        uploads++
        scope.launch {
            try {
                stickerQueue.withLock {
                    if (c.room != room || c.service != service) return@withLock
                    val part = load()
                    if (c.room == room && c.service == service && c.send(listOf(part))) {
                        recentStore.record(listOf(part))
                        recent = recentStore.read()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (c.room == room && c.service == service)
                    c.status = e.localizedMessage ?: "表情发送失败"
            } finally {
                uploads--
            }
        }
    }

    fun sendStickerFile(uri: Uri, name: String? = null) = sendSticker {
        val file =
            c.upload(
                uri,
                if (uri.scheme == "android.resource") "image/png" else null,
                displayName = name,
            )
        require(file.getString("mime") in chatStickerMimeTypes) { "可发送 PNG、JPEG、WebP 或 GIF 表情包" }
        chatJson(
            "type" to "sticker",
            "id" to file.getString("id"),
            "name" to (name ?: file.getString("name")),
        )
    }

    fun attachFiles(
        uris: List<Uri>,
        forceType: String = "",
        send: Boolean = false,
        captured: File? = null,
    ) {
        if (uris.isEmpty()) return
        val uploadRoom = c.room
        val uploadService = c.service
        uploads++
        scope.launch {
            try {
                for (uri in uris) {
                    if (uploadRoom != c.room || uploadService != c.service) return@launch
                    val mimeOverride = if (send && forceType == "audio") "audio/mp4" else null
                    val f = c.upload(uri, mimeOverride)
                    if (uploadRoom != c.room || uploadService != c.service) return@launch
                    val mime = f.getString("mime")
                    val kind = forceType.ifBlank {
                        if (mime.startsWith("image/")) "image"
                        else if (mime.startsWith("audio/")) "audio" else "file"
                    }
                    val segment =
                        chatJson(
                            "type" to kind,
                            "id" to f.getString("id"),
                            "name" to f.getString("name"),
                        )
                    if (send) c.send(listOf(segment)) else c.compose(c.draft, c.segments + segment)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (uploadRoom == c.room && uploadService == c.service)
                    c.status = e.localizedMessage ?: "附件导入失败"
            } finally {
                captured?.delete()
                uploads--
            }
        }
    }
    fun beginRecording(): Boolean {
        if (recording != null || uploads > 0 || !active) return false
        return try {
            recording =
                VoiceRecording.start(dir, { microphoneProblem(ctx) }, { AndroidVoiceRecorder(ctx) })
            releaseTarget = VoiceRelease.Send
            voiceLevel = 0
            true
        } catch (e: Exception) {
            val problem = (e as? VoiceRecordingException)?.problem ?: VoiceProblem.Start
            voiceNotice(problem)
            if (problem == VoiceProblem.Permission) requestMicrophone()
            false
        }
    }
    fun transcribe(clip: File) {
        uploads++
        scope.launch {
            var uploaded: JSONObject? = null
            try {
                val file = c.upload(Uri.fromFile(clip), "audio/mp4")
                uploaded = file
                if (c.room != room || c.service != service) return@launch
                val text = c.transcribe(file.getString("id"))
                if (c.room == room && c.service == service) {
                    c.compose(c.draft + text)
                    showKeyboard()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (c.room == room && c.service == service) {
                    uploaded?.let {
                        c.compose(
                            c.draft,
                            c.segments +
                                chatJson(
                                    "type" to "audio",
                                    "id" to it.getString("id"),
                                    "name" to "语音.m4a",
                                ),
                        )
                    }
                    c.status = "转文字失败，录音已保留：" + (e.message ?: "请检查语音转文字模型")
                }
            } finally {
                clip.delete()
                uploads--
            }
        }
    }
    fun endRecording(action: VoiceRelease) {
        val clip = recording ?: return
        recording = null
        voiceLevel = 0
        releaseTarget = VoiceRelease.Send
        if (action == VoiceRelease.Cancel) {
            clip.cancel()
            return
        }
        uploads++
        scope.launch {
            try {
                val file =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        clip.finish()
                    }
                if (c.room != room || c.service != service || !currentActive) {
                    clip.cancel()
                    return@launch
                }
                when (action) {
                    VoiceRelease.Send -> {
                        val uri =
                            FileProvider.getUriForFile(ctx, ctx.packageName + ".chat.media", file)
                        attachFiles(listOf(uri), "audio", send = true, captured = file)
                    }
                    VoiceRelease.Transcribe -> transcribe(file)
                    VoiceRelease.Cancel -> clip.cancel()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                clip.cancel()
                throw e
            } catch (e: Exception) {
                clip.cancel()
                if (c.room == room && c.service == service)
                    voiceNotice(
                        (e as? VoiceRecordingException)?.problem ?: VoiceProblem.Interrupted,
                    )
            } finally {
                uploads--
            }
        }
    }
    val currentVoiceLevel by rememberUpdatedState(voiceLevel)
    LaunchedEffect(recording, releaseTarget) {
        onVoiceOverlay(
            recording?.let {
                VoiceOverlayState(releaseTarget, { currentVoiceLevel }, ::endRecording)
            },
        )
    }
    LaunchedEffect(recording) {
        val clip = recording ?: return@LaunchedEffect
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000L
        try {
            while (recording === clip && android.os.SystemClock.elapsedRealtime() < deadline) {
                // Sample independently of the visual overlay; it must not consume the meter
                // or turn a permission/read failure into a plausible silent recording.
                voiceLevel = clip.amplitude()
                kotlinx.coroutines.delay(70)
            }
            if (recording === clip) endRecording(VoiceRelease.Send)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (recording === clip) {
                endRecording(VoiceRelease.Cancel)
                voiceNotice((e as? VoiceRecordingException)?.problem ?: VoiceProblem.Interrupted)
            }
        }
    }
    DisposableEffect(Unit) { onDispose { onVoiceOverlay(null) } }
    fun sendDraft() {
        if (uploads > 0) return
        val parts = c.segments
        if (c.send()) {
            recentStore.record(parts)
            recent = recentStore.read()
            editing = TextFieldValue()
        }
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
            if (pickerCurrent()) attachFiles(list)
        }
    val stickerPicker =
        rememberLauncherForActivityResult(StickerPhotoPicker) { uris ->
            if (uris.isNotEmpty() && pickerCurrent() && service == "local") {
                uploads++
                scope.launch {
                    try {
                        val added =
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val job =
                                    kotlinx.coroutines
                                        .currentCoroutineContext()[kotlinx.coroutines.Job]
                                fun checkImport() {
                                    if (job?.isActive == false)
                                        throw kotlinx.coroutines.CancellationException("表情导入已取消")
                                }
                                checkImport()
                                val images = stickerImages(ctx, uris).distinctBy { it.hash }
                                require(images.isNotEmpty()) { "没有可添加的图片，请选择 PNG、JPEG、WebP 或 GIF" }
                                checkImport()
                                val db = NativeChatService.get(ctx).store
                                db.tx {
                                    var count = 0
                                    images.forEach { image ->
                                        checkImport()
                                        if (
                                            db.rows(
                                                    "SELECT file FROM stickers WHERE hash=?",
                                                    image.hash,
                                                )
                                                .isEmpty()
                                        ) {
                                            val file =
                                                db.upload(image.bytes, image.name, image.mime)
                                            db.exec(
                                                "INSERT INTO stickers VALUES(?,?,?,?,?,?)",
                                                file.getString("id"),
                                                image.hash,
                                                image.name,
                                                "",
                                                "",
                                                "",
                                            )
                                            count++
                                        }
                                    }
                                    checkImport()
                                    count
                                }
                            }
                        if (!pickerCurrent()) return@launch
                        stickerRevision++
                        c.status = if (added > 0) "已添加 $added 个表情" else "这些表情已经添加过了"
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (pickerCurrent()) c.status = e.localizedMessage ?: "表情添加失败"
                    } finally {
                        uploads--
                    }
                }
            }
        }
    val album =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { list
            ->
            if (pickerCurrent()) attachFiles(list, "image")
        }
    val cameraPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            if (ok && pickerCurrent() && camera.isNotBlank())
                attachFiles(listOf(Uri.parse(camera)), "image")
        }
    fun launchCamera() {
        val f = File.createTempFile("camera-", ".jpg", dir)
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".chat.media", f)
        camera = uri.toString()
        runCatching { cameraPicker.launch(uri) }
            .onFailure {
                f.delete()
                c.status = "无法打开系统相机"
            }
    }
    val cameraAccess =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!pickerCurrent()) return@rememberLauncherForActivityResult
            if (granted) launchCamera() else c.status = "拍照需要相机权限，仍可从相册选图"
        }
    val colors = MaterialTheme.colorScheme
    val panelOpen = panel == ChatInputPanel.Stickers
    SideEffect { inputBoundary?.open = active && panelOpen }
    val dock = rememberChatInputDock(panelOpen, keyboardRequest)
    Column(Modifier.fillMaxWidth().chatKeyboardGap(dock)) {
        Box(Modifier.weight(1f, fill = false)) {
            ComposerFrame(
                islandModifier =
                    Modifier.onGloballyPositioned {
                        composerBounds = it.boundsInWindow()
                        inputBoundary?.composer = composerBounds
                    },
                expandedTray = panelOpen,
                bottomNavigation = dock.navigation,
            ) {
                if (uploads > 0)
                    LinearProgressIndicator(
                        Modifier.fillMaxWidth().semantics { contentDescription = "正在处理附件" },
                    )

                if (!voice)
                    DraftPrediction(
                        c.draft,
                        {
                            c.messages
                                .asReversed()
                                .asSequence()
                                .filter { it.optString("author") == "user" }
                                .map {
                                    it.items("parts")
                                        .filter { part -> part.optString("type") == "text" }
                                        .joinToString("") { part -> part.optString("text") }
                                }
                        },
                    ) {
                        c.compose(it)
                    }
                val references =
                    c.segments
                        .filter { it.optString("type") == "at" }
                        .distinctBy { it.optString("id") }
                val attachments =
                    c.segments.withIndex().filter {
                        it.value.optString("type") !in setOf("at", "reply")
                    }
                if (references.isNotEmpty())
                    Row(
                        Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        references.forEach { p ->
                            key(p.optString("id")) {
                                ComposerContextChip(renderSegment(c, p)) {
                                    c.removeMention(p.optString("id"))
                                }
                            }
                        }
                    }
                if (attachments.isNotEmpty())
                    ComposerAttachmentStrip {
                        attachments.forEach { (i, p) ->
                            key(i, p.toString()) {
                                val label = renderSegment(c, p)
                                val id = p.optString("id")
                                val kind = p.optString("type")
                                var image by remember(id) { mutableStateOf<File?>(null) }
                                LaunchedEffect(id, kind) {
                                    if (kind in setOf("image", "sticker") && id.isNotBlank())
                                        image =
                                            try {
                                                c.file(id, p.optString("name", "图片"))
                                            } catch (
                                                cancel: kotlinx.coroutines.CancellationException,) {
                                                throw cancel
                                            } catch (_: Exception) {
                                                null
                                            }
                                }
                                ComposerAttachmentTile(label, image) {
                                    c.compose(c.draft, c.segments.filterIndexed { n, _ -> n != i })
                                }
                            }
                        }
                    }

                if (!voice)
                    ComposerDraft(
                        value = editor,
                        onValueChange = ::updateEditor,
                        placeholder = "发送消息",
                        inputTag = "im-input",
                        modifier = Modifier.weight(1f, fill = false),
                        fieldModifier =
                            Modifier.focusRequester(requester).onFocusChanged {
                                if (it.isFocused && panel == ChatInputPanel.Stickers) showKeyboard()
                            },
                        onImeSend = ::sendDraft,
                    )
                c.segments
                    .firstOrNull { it.optString("type") == "reply" }
                    ?.let { quote ->
                        ChatQuote(
                            quote.getString("id"),
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            c.compose(
                                c.draft,
                                c.segments.filter { it.optString("type") != "reply" },
                            )
                        }
                    }
                val attachmentButton: @Composable () -> Unit = {
                    ToolbarMenuAnchor(
                        panel == ChatInputPanel.Attachments,
                        { panel = ChatInputPanel.None },
                        270.dp,
                        openOnPress = { panel = ChatInputPanel.Attachments },
                        anchor = {
                            ToolbarButton(
                                if (voice) AppIcons.Add else AppIcons.Paperclip,
                                "附件和互动",
                                "toolbar-Paperclip",
                            ) {
                                panel =
                                    if (panel == ChatInputPanel.Attachments) ChatInputPanel.None
                                    else ChatInputPanel.Attachments
                            }
                        },
                    ) {
                        val afterReturn = LocalAfterMenuReturn.current
                        ToolbarOptionRow(AppIcons.Image, "相册", "", false) {
                            afterReturn {
                                preparePicker()
                                album.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly,
                                    ),
                                )
                            }
                        }
                        ToolbarOptionRow(AppIcons.Image, "相机", "", false) {
                            afterReturn {
                                preparePicker()
                                if (
                                    ctx.checkSelfPermission(Manifest.permission.CAMERA) ==
                                        PackageManager.PERMISSION_GRANTED
                                )
                                    launchCamera()
                                else cameraAccess.launch(Manifest.permission.CAMERA)
                            }
                        }
                        ToolbarOptionRow(AppIcons.FolderOpen, "文件", "", false) {
                            afterReturn {
                                preparePicker()
                                picker.launch(arrayOf("*/*"))
                            }
                        }
                        ToolbarOptionRow(AppIcons.Agents, "@ 成员", "", false) {
                            afterReturn { mentions = true }
                        }
                    }
                }
                val voiceButton: @Composable () -> Unit = {
                    ToolbarButton(
                        if (voice) AppIcons.Edit else AppIcons.MicNone,
                        if (voice) "切换键盘" else "切换语音",
                        "toolbar-Voice",
                    ) {
                        if (voice) showKeyboard()
                        else {
                            panel = ChatInputPanel.None
                            focus.clearFocus()
                            keyboard?.hide()
                            when (val problem = microphoneProblem(ctx)) {
                                null -> voice = true
                                VoiceProblem.Permission -> requestMicrophone()
                                else -> voiceNotice(problem)
                            }
                        }
                    }
                }
                val stickerButton: @Composable () -> Unit = {
                    ToolbarButton(
                        if (panel == ChatInputPanel.Stickers) AppIcons.Edit
                        else
                            androidx.compose.ui.graphics.vector.ImageVector.vectorResource(
                                R.drawable.ic_chat_sticker,
                            ),
                        if (panel == ChatInputPanel.Stickers) "切换到文字输入" else "表情包",
                        "toolbar-Sticker",
                        tint =
                            if (panel == ChatInputPanel.Stickers) colors.primary
                            else colors.onSurface,
                    ) {
                        openPanel(ChatInputPanel.Stickers)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (voice) {
                        voiceButton()
                        VoiceHoldButton(
                            Modifier.weight(1f),
                            recording != null,
                            ::beginRecording,
                            { releaseTarget = it },
                            ::endRecording,
                        )
                        stickerButton()
                        attachmentButton()
                    } else {
                        attachmentButton()
                        voiceButton()
                        stickerButton()
                        Spacer(Modifier.weight(1f))
                        ComposerSendButton(
                            uploads == 0 && (c.draft.isNotBlank() || c.segments.isNotEmpty()),
                            tag = "im-send",
                            onClick = ::sendDraft,
                        )
                    }
                }
                ChatTrayReveal(dock) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
                        ChatStickerTray(
                            recent = recent,
                            library = stickerLibrary,
                            trayHeight = dock.trayHeight - 52.dp,
                            choose = { sticker -> sendSticker { sticker.part() } },
                            chooseWhale = { sticker ->
                                val uri =
                                    Uri.parse(
                                        "android.resource://" + ctx.packageName + "/" + sticker.art,
                                    )
                                sendStickerFile(uri, sticker.title)
                            },
                            emoji = { updateEditor(insertChatEmoji(editor, it)) },
                            delete = { updateEditor(deleteChatGrapheme(editor)) },
                            photo = {
                                preparePicker()
                                stickerPicker.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly,
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
    val mention = mentionQuery(editor)
    if (active && !voice && (mentions || mention != null && !mentionSuppressed)) {
        val ids =
            (c.roomInfo?.ids("members").orEmpty() +
                    listOfNotNull(c.roomInfo?.optString("peer")?.takeIf { it.isNotBlank() }) +
                    "user")
                .distinct()
        val query = if (mentions) "" else mention?.query.orEmpty()
        val members =
            ids.map { id ->
                    id to
                        if (id == "user") SettingsPreferences.name.ifBlank { "user" }
                        else c.identity(id)
                }
                .filter { (_, name) -> name.contains(query, ignoreCase = true) }
        ChatMentionMenu(
            composerBounds,
            members,
            {
                mentions = false
                mentionSuppressed = true
            },
        ) { id ->
            val text =
                if (mention != null) editor.text.removeRange(mention.start, mention.end)
                else editor.text
            val cursor = mention?.start ?: editor.selection.end.coerceIn(0, text.length)
            editing = TextFieldValue(text, TextRange(cursor))
            c.mention(id, text)
            mentions = false
            mentionSuppressed = true
        }
    }
}

private enum class ChatInputPanel {
    None,
    Stickers,
    Attachments,
}
