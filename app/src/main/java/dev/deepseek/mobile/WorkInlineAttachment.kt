package dev.deepseek.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A bounded local thumbnail; remote images and arbitrary workspace paths are never fetched. */
@Composable
internal fun WorkInlineAttachment(id: String) {
    val context = LocalContext.current
    val session = AssistantState.selectedId
    val attachment by
        produceState<Result<Pair<LocalAttachment, File>>?>(null, id, session) {
            value = null
            value =
                withContext(Dispatchers.IO) {
                    try {
                        val store = AttachmentStore(context)
                        val info = store.get(id)
                        check(info.sessionId == session) { "附件不属于当前会话" }
                        val file = store.file(id)
                        currentCoroutineContext().ensureActive()
                        Result.success(info to file)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                }
        }
    var failed by remember(id, session) { mutableStateOf(false) }
    if (attachment == null) {
        Spacer(Modifier.height(72.dp))
        return
    }
    val item = attachment?.getOrNull()
    if (item == null || item.first.id != id || item.first.sessionId != session) {
        Text("图片或附件暂不可用", color = WhaleMuted)
        return
    }
    val info = item.first
    val raster =
        info.mime in setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/bmp")
    if (raster && !failed) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(item.second).size(600, 600).build(),
            contentDescription = info.name,
            contentScale = ContentScale.Fit,
            onError = { failed = true },
            modifier =
                Modifier.widthIn(max = 240.dp)
                    .heightIn(min = 72.dp, max = 220.dp)
                    .clip(ContinuousShape(12.dp))
                    .clickable { FilePreviewState.open(id) }
                    .testTag("work-intermediate-image-$id"),
        )
    } else {
        DshaInteractiveRow(
            if (raster) AppIcons.Image else AppIcons.Description,
            info.name,
            "${info.name.substringAfterLast('.', "文件").uppercase()} · ${formatFileSize(info.size)}",
            compact = true,
            singleLineTitle = true,
            modifier = Modifier.testTag("work-intermediate-file-$id"),
            onClick = { FilePreviewState.open(id) },
        )
    }
}
