package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Selected uploads belong inside the composer above its text editor. */
@Composable
internal fun ComposerAttachmentStrip(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 7.dp)
            .testTag("composer-attachments"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
internal fun ComposerAttachmentTile(name: String, image: File?, remove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(width = 86.dp, height = 88.dp)
            .clip(ContinuousShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .testTag("draft-attachment"),
    ) {
        if (image != null)
            AsyncImage(image, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else
            Column(
                Modifier.fillMaxSize().padding(9.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(
                    AppIcons.Description,
                    null,
                    Modifier.padding(top = 7.dp).size(25.dp),
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    name,
                    style = PrismTypography.caption,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        DshaIconButton(
            "移除附件：$name",
            remove,
            Modifier.align(Alignment.TopEnd),
            size = 30.dp,
            glass = true,
        ) {
            Icon(AppIcons.Close, null, Modifier.size(13.dp))
        }
    }
}

@Composable
internal fun WorkComposerAttachments(c: Conversation) {
    val context = LocalContext.current
    val store = remember(context) { AttachmentStore(context) }
    if (c.images.isEmpty() && c.files.isEmpty()) return
    ComposerAttachmentStrip {
        c.images.toList().forEach { id ->
            key(id) {
                ComposerAttachmentTile("图片", File(context.filesDir, "screens/$id.jpg")) {
                    c.images.remove(id)
                    AssistantState.persist()
                }
            }
        }
        c.files.toList().forEach { id ->
            key(id) {
                val info by
                    produceState<Pair<LocalAttachment, File>?>(null, id) {
                        value =
                            withContext(Dispatchers.IO) {
                                runCatching { store.get(id) to store.file(id) }.getOrNull()
                            }
                    }
                ComposerAttachmentTile(
                    info?.first?.name ?: "附件",
                    info?.takeIf { it.first.mime.startsWith("image/") }?.second,
                ) {
                    c.files.remove(id)
                    AssistantState.persist()
                }
            }
        }
    }
}

/** Mentions and reply references remain short context chips, not file tiles. */
@Composable
internal fun ComposerContextChip(label: String, remove: () -> Unit) {
    Box(Modifier.widthIn(max = 250.dp)) {
        LiquidGlass(Modifier.matchParentSize(), corner = 22f)
        Row(
            Modifier.heightIn(min = 44.dp).padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.weight(1f, fill = false),
                style = PrismTypography.footnote,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            DshaIconButton("移除：$label", remove, size = 40.dp, glass = false) {
                Icon(AppIcons.Close, null, Modifier.size(16.dp))
            }
        }
    }
}
