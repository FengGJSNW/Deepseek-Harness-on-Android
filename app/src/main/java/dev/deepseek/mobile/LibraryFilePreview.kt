package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Local thumbnails and short text excerpts; unsupported/remote formats keep a file-type tile. */
@Composable
internal fun LibraryFilePreview(file: ConversationFileItem, modifier: Modifier) {
    val context = LocalContext.current
    val kind = libraryKind(file.name, file.mime)
    val cache = LocalLibraryThumbnails.current
    val preview by
        produceState(LibraryThumbnail(), cache, file.key, file.updatedAt, file.size) {
            value = withContext(Dispatchers.IO) { cache.load(context, file) }
        }
    val local = preview.image
    var failed by remember(file.key, local) { mutableStateOf(false) }
    Box(modifier.background(settingsInsetColor), contentAlignment = Alignment.Center) {
        if (local != null && !failed)
            AsyncImage(
                ImageRequest.Builder(context).data(local).size(480, 480).build(),
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onError = { failed = true },
            )
        else if (preview.excerpt.isNotBlank()) {
            Box(
                Modifier.padding(horizontal = 18.dp, vertical = 15.dp)
                    .fillMaxSize()
                    .clip(ContinuousShape(5.dp))
                    .background(settingsCardColor)
                    .padding(9.dp),
            ) {
                Text(
                    preview.excerpt,
                    Modifier.clearAndSetSemantics {},
                    fontSize = 8.sp,
                    lineHeight = 12.sp,
                    maxLines = 16,
                    overflow = TextOverflow.Clip,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            // File-type artwork, deliberately without invented document contents.
            Box(
                Modifier.width(72.dp)
                    .height(88.dp)
                    .clip(ContinuousShape(10.dp))
                    .background(settingsCardColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(libraryIcon(kind), null, Modifier.size(34.dp), tint = WhaleMuted)
            }
        }
        Text(
            file.name.substringAfterLast('.', "FILE").take(10).uppercase(),
            Modifier.align(Alignment.TopStart)
                .padding(8.dp)
                .background(settingsCardColor.copy(alpha = .92f), ContinuousShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            color = WhaleMuted,
            style = PrismTypography.caption,
        )
    }
}
