package dev.deepseek.mobile

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class StickerCandidate(
    val name: String,
    val bytes: ByteArray,
    val mime: String,
    val hash: String,
)

internal fun stickerImages(
    ctx: Context,
    uris: List<Uri>,
    checkActive: () -> Unit = {},
): List<StickerCandidate> {
    var budget = 32 * 1024 * 1024
    var entries = 0
    val items = mutableListOf<StickerCandidate>()
    fun read(name: String, stream: InputStream) {
        checkActive()
        require(++entries <= 200) { "单次最多检查 200 个文件" }
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            checkActive()
            val n = stream.read(buffer)
            checkActive()
            if (n < 0) break
            budget -= n
            require(budget >= 0 && out.size() + n <= 12 * 1024 * 1024) { "导入图片过大" }
            out.write(buffer, 0, n)
        }
        val bytes = out.toByteArray()
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        if (
            info.outWidth !in 1..8192 ||
                info.outHeight !in 1..8192 ||
                info.outMimeType !in chatStickerMimeTypes
        )
            return
        items.add(
            StickerCandidate(
                name.substringAfterLast('/').substringAfterLast('\\').take(180),
                bytes,
                info.outMimeType,
                digest(bytes),
            ),
        )
    }
    for (uri in uris) {
        checkActive()
        val name =
            ctx.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "图片"
        requireNotNull(ctx.contentResolver.openInputStream(uri)).buffered().use { input ->
            input.mark(4)
            val zip = input.read() == 80 && input.read() == 75
            input.reset()
            if (zip)
                ZipInputStream(input).use { archive ->
                    while (true) {
                        checkActive()
                        val entry = archive.nextEntry ?: break
                        if (!entry.isDirectory) read(entry.name, archive)
                        else require(++entries <= 200)
                    }
                }
            else read(name, input)
        }
    }
    require(items.isNotEmpty()) { "没有可导入的 PNG、JPEG、WebP 或 GIF" }
    return items
}

@Composable
internal fun StickerLibrary(role: String = "", pick: ((JSONObject) -> Unit)? = null) {
    val ctx = LocalContext.current
    val chat = LocalRoleChat.current
    if (chat.service != "local") {
        Info("表情包", "本机表情库仅用于本机聊天。")
        return
    }
    val db = remember(ctx) { NativeChatService.get(ctx).store }
    val scope = rememberCoroutineScope()
    var rev by remember { mutableIntStateOf(0) }
    var snapshot by remember(db, role) { mutableStateOf<StickerLibrarySnapshot?>(null) }
    var loading by remember(db, role) { mutableStateOf(true) }
    var search by remember { mutableStateOf("") }
    var collection by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("") }
    var grid by remember { mutableStateOf(true) }
    var mode by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>() }
    var candidates by remember { mutableStateOf(emptyList<StickerCandidate>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf<LibrarySticker?>(null) }
    LaunchedEffect(db, role, rev, chat.state.optLong("revision", -1)) {
        loading = true
        try {
            val loaded =
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    loadStickerLibrary(db) { job.ensureActive() }
                }
            snapshot = loaded
            selected.retainAll(loaded.byId.keys)
            error = ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Retain the last usable snapshot when a refresh fails.
            error = failure.message.orEmpty().ifBlank { "读取表情库失败" }
        } finally {
            loading = false
        }
    }
    val visible by
        produceState(emptyList<LibrarySticker>(), snapshot, search, collection, tag) {
            val current = snapshot
            value =
                if (current == null) emptyList()
                else
                    withContext(Dispatchers.Default) {
                        val job = currentCoroutineContext()
                        current.filter(search, collection, tag) { job.ensureActive() }
                    }
        }
    fun update(
        done: () -> Unit = {},
        cleanup: () -> Unit = {},
        write: (checkActive: () -> Unit) -> Unit,
    ) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    try {
                        db.tx {
                            job.ensureActive()
                            write { job.ensureActive() }
                            job.ensureActive()
                        }
                    } finally {
                        runCatching(cleanup).onFailure {
                            android.util.Log.w("RoleChat", "表情导入临时文件清理未完成")
                        }
                    }
                }
                rev++
                done()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message.orEmpty().ifBlank { "更新表情库失败" }
            } finally {
                busy = false
            }
        }
    }
    fun importUris(uris: List<Uri>) {
        if (uris.isNotEmpty() && !busy)
            scope.launch {
                busy = true
                try {
                    candidates =
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            stickerImages(ctx, uris) { job.ensureActive() }
                        }
                    mode = "import"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message.orEmpty().ifBlank { "导入失败，请检查图片格式与文件大小" }
                } finally {
                    busy = false
                }
            }
    }
    val photoLauncher = rememberLauncherForActivityResult(StickerPhotoPicker, ::importUris)
    val archiveLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
            ::importUris,
        )
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (grid) 3 else 1),
        modifier = Modifier.fillMaxSize().testTag("sticker-library-grid"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
            ModelSearch(search, "搜索图片名称、描述或标签") { search = it }
        }
        item(key = "settings", span = { GridItemSpan(maxLineSpan) }) {
            SettingsGroup {
                listOf("集合" to snapshot?.collections.orEmpty(), "标签" to snapshot?.tags.orEmpty())
                    .forEach { (label, options) ->
                        val current = if (label == "集合") collection else tag
                        SettingsChoice(AppIcons.Description, label, current.ifBlank { "全部" }) {
                            dismiss ->
                            (listOf("") + options).distinct().forEach { opt ->
                                GlassMenuRow(
                                    AppIcons.Check,
                                    opt.ifBlank { "全部" },
                                    "",
                                    opt == current,
                                ) {
                                    if (label == "集合") collection = opt else tag = opt
                                    dismiss()
                                }
                            }
                        }
                    }
                SettingsLink(AppIcons.Image, "展示方式", if (grid) "网格视图" else "详情视图") { grid = !grid }
                if (role.isEmpty() && pick == null) {
                    SettingsLink(AppIcons.Image, "从相册导入", if (busy) "正在读取" else "图片与动图") {
                        if (!busy)
                            photoLauncher.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly,
                                ),
                            )
                    }
                    SettingsLink(AppIcons.Add, "导入表情包 ZIP", "") {
                        if (!busy)
                            archiveLauncher.launch(
                                arrayOf("application/zip", "application/x-zip-compressed"),
                            )
                    }
                    SettingsLink(AppIcons.Edit, "批量管理", if (mode == "bulk") "退出" else "") {
                        if (!busy) {
                            mode = if (mode == "bulk") "" else "bulk"
                            selected.clear()
                        }
                    }
                }
            }
        }
        if (error.isNotBlank())
            item(key = "error", span = { GridItemSpan(maxLineSpan) }) { Text(error) }
        if (mode == "bulk")
            item(key = "bulk", span = { GridItemSpan(maxLineSpan) }) {
                Row {
                    ChatAction("全选") {
                        selected.clear()
                        selected.addAll(visible.map { it.id })
                    }
                    if (selected.isNotEmpty()) {
                        ChatAction("添加标签") { mode = "tag" }
                        ChatAction("删除") { mode = "delete" }
                    }
                }
            }
        if (snapshot == null && loading)
            item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                Info("表情包", "正在读取…")
            }
        else if (visible.isEmpty() && snapshot != null)
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                Info("暂无表情", if (snapshot?.entries.isNullOrEmpty()) "从图片或 ZIP 导入" else "没有匹配的表情")
            }
        items(visible, key = { it.id }, contentType = { "sticker" }) { sticker ->
            val id = sticker.id
            val referenced = role in snapshot?.references?.get(id).orEmpty()
            Column(
                Modifier.fillMaxWidth()
                    .clickable(enabled = !busy) {
                        when {
                            role.isNotEmpty() ->
                                update { active ->
                                    active()
                                    if (
                                        db.rows(
                                                "SELECT 1 FROM role_stickers WHERE role=? AND file=?",
                                                role,
                                                id,
                                            )
                                            .isNotEmpty()
                                    )
                                        db.exec(
                                            "DELETE FROM role_stickers WHERE role=? AND file=?",
                                            role,
                                            id,
                                        )
                                    else
                                        db.exec(
                                            "INSERT OR IGNORE INTO role_stickers VALUES(?,?)",
                                            role,
                                            id,
                                        )
                                }
                            pick != null -> pick(sticker.metadata())
                            mode == "bulk" -> if (!selected.remove(id)) selected.add(id)
                            else -> detail = sticker
                        }
                    }
                    .padding(4.dp),
            ) {
                AsyncImage(
                    sticker.thumbnail,
                    sticker.name,
                    Modifier.fillMaxWidth().height(if (grid) 70.dp else 96.dp),
                )
                Text((if (id in selected || referenced) "✓ " else "") + sticker.name, maxLines = 2)
                if (!grid)
                    Text(sticker.description + " " + sticker.tags, style = PrismTypography.footnote)
            }
        }
    }
    if (mode == "import") {
        val fresh =
            remember(candidates, snapshot) {
                candidates
                    .distinctBy { it.hash }
                    .filterNot { it.hash in snapshot?.hashes.orEmpty() }
            }
        var album by remember { mutableStateOf("") }
        var tags by remember { mutableStateOf("") }
        WhaleSheet(
            "确认导入",
            "新增 ${fresh.size} 张 · 重复 ${candidates.size - fresh.size} 张",
            {
                if (!busy) {
                    mode = ""
                    candidates = emptyList()
                }
            },
            scrollable = false,
        ) {
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(fresh, key = { it.hash }) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        AsyncImage(it.bytes, it.name, Modifier.size(64.dp))
                        Text(it.name)
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChatField("所属集合", album, { album = it.take(80) })
                        ChatField("附加标签", tags, { tags = it.take(500) })
                        DshaButton(
                            {
                                val selectedAlbum = album
                                val selectedTags = tags
                                val files = StickerImportFiles(db)
                                update(
                                    done = {
                                        mode = ""
                                        candidates = emptyList()
                                    },
                                    cleanup = files::finish,
                                ) { active ->
                                    fresh.forEach { item ->
                                        active()
                                        val file = files.upload(item)
                                        db.exec(
                                            "INSERT OR IGNORE INTO stickers VALUES(?,?,?,?,?,?)",
                                            file.getString("id"),
                                            item.hash,
                                            item.name,
                                            "",
                                            selectedAlbum,
                                            stickerTags(selectedTags).joinToString(","),
                                        )
                                    }
                                }
                            },
                            enabled = !busy && fresh.isNotEmpty() && snapshot != null,
                        ) {
                            DshaButtonLabel("确认导入")
                        }
                    }
                }
            }
        }
    }
    detail?.let { sticker ->
        val id = sticker.id
        var name by remember(id) { mutableStateOf(sticker.name) }
        var desc by remember(id) { mutableStateOf(sticker.description) }
        var album by remember(id) { mutableStateOf(sticker.collection) }
        var tags by remember(id) { mutableStateOf(sticker.tags) }
        WhaleSheet("表情详情", close = { if (!busy) detail = null }) {
            ChatSticker(sticker.thumbnail)
            ChatField("名称", name, { name = it.take(180) })
            ChatField("描述", desc, { desc = it.take(1000) })
            ChatField("所属集合", album, { album = it.take(80) })
            ChatField("标签", tags, { tags = it.take(500) })
            Text(
                "角色引用 · " +
                    snapshot
                        ?.references
                        ?.get(id)
                        .orEmpty()
                        .joinToString { chat.identity(it) }
                        .ifBlank { "暂无" },
            )
            DshaButton(
                {
                    val values = arrayOf(name, desc, album, stickerTags(tags).joinToString(","), id)
                    update(done = { detail = null }) { active ->
                        active()
                        db.exec(
                            "UPDATE stickers SET name=?,description=?,collection=?,tags=? WHERE file=?",
                            *values,
                        )
                    }
                },
                enabled = !busy && name.isNotBlank(),
            ) {
                DshaButtonLabel("保存")
            }
            ChatAction("删除表情") {
                if (!busy) {
                    selected.clear()
                    selected.add(id)
                    detail = null
                    mode = "delete"
                }
            }
        }
    }
    if (mode == "delete" || mode == "tag") {
        var tags by remember { mutableStateOf("") }
        WhaleSheet(
            if (mode == "delete") "删除选中的表情？" else "批量添加标签",
            close = { if (!busy) mode = "bulk" },
        ) {
            if (mode == "tag") ChatField("标签", tags, { tags = it.take(500) })
            ChatAction("确认") {
                val ids = selected.toSet()
                val deleting = mode == "delete"
                val extraTags = tags
                update(
                    done = {
                        selected.clear()
                        mode = ""
                    },
                ) { active ->
                    if (deleting)
                        ids.forEach { id ->
                            active()
                            db.exec("DELETE FROM stickers WHERE file=?", id)
                        }
                    else
                        db.rows("SELECT file,tags FROM stickers").forEach { row ->
                            active()
                            val id = row.getString("file")
                            if (id in ids)
                                db.exec(
                                    "UPDATE stickers SET tags=? WHERE file=?",
                                    stickerTags(row.getString("tags") + "," + extraTags)
                                        .joinToString(","),
                                    id,
                                )
                        }
                }
            }
        }
    }
}
