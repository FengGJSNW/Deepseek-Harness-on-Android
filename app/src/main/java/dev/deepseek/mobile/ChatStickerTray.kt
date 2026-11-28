package dev.deepseek.mobile

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val emojiTab = "emoji"
private const val recentTab = "recent"
private const val whaleTab = "whale"
private const val libraryTab = "library"

internal data class TraySticker(
    val id: String,
    val name: String,
    val collection: String = "",
    val thumbnail: File? = null,
) {
    fun part() = chatJson("type" to "sticker", "id" to id, "name" to name)
}

/** Only accepted sends enter recent stickers. Attachment IDs belong to one Chat service. */
internal class RecentChatStickers(context: Context, private val service: String) {
    private val prefs = context.getSharedPreferences("chat-sticker-tray", Context.MODE_PRIVATE)

    fun read(): List<TraySticker> =
        JSONArray(prefs.getString(service, "[]")).completionObjects().map {
            TraySticker(it.getString("id"), it.getString("name"))
        }

    fun record(parts: List<JSONObject>) {
        val sent =
            parts
                .asReversed()
                .filter { it.optString("type") == "sticker" }
                .map {
                    TraySticker(it.getString("id"), it.optString("name").ifBlank { "表情包" })
                }
        if (sent.isEmpty()) return
        val updated = (sent + read()).distinctBy { it.id }.take(32)
        prefs
            .edit()
            .putString(
                service,
                JSONArray(updated.map { chatJson("id" to it.id, "name" to it.name) }).toString(),
            )
            .apply()
    }
}

@Composable
internal fun rememberChatStickerLibrary(revision: Int = 0): List<TraySticker> {
    val c = LocalRoleChat.current
    val ctx = LocalContext.current
    val local = c.service == "local"
    val library by
        produceState(emptyList<TraySticker>(), c.service, revision) {
            value = emptyList()
            if (local)
                value =
                    withContext(Dispatchers.IO) {
                        val db = NativeChatService.get(ctx).store
                        db.rows(
                                "SELECT file,hash,name,collection FROM stickers ORDER BY rowid DESC",
                            )
                            .map {
                                TraySticker(
                                    it.getString("file"),
                                    it.getString("name"),
                                    it.getString("collection"),
                                    File(db.blobs, it.getString("hash")),
                                )
                            }
                    }
        }
    return library
}

@Composable
internal fun ChatStickerTray(
    recent: List<TraySticker>,
    library: List<TraySticker>,
    trayHeight: androidx.compose.ui.unit.Dp,
    choose: (TraySticker) -> Unit,
    chooseWhale: (JingSticker) -> Unit,
    photo: () -> Unit,
    emoji: (String) -> Unit,
    delete: () -> Unit,
) {
    val c = LocalRoleChat.current
    val ctx = LocalContext.current
    val local = c.service == "local"
    var tab by rememberSaveable(c.service) { mutableStateOf(whaleTab) }
    val tabs =
        remember(local, library) {
            buildList {
                add(emojiTab to "emoji")
                if (local) add(libraryTab to "自定义表情包")
                add(whaleTab to "鲸鲸")
                add(recentTab to "最近")
                if (local) {
                    library
                        .map { it.collection }
                        .filter(String::isNotBlank)
                        .distinct()
                        .forEach { add("pack/$it" to it) }
                }
            }
        }
    Column(Modifier.fillMaxWidth().testTag("im-sticker-tray")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f).selectableGroup()) {
                items(tabs, key = { it.first }) { (id, label) ->
                    val selected = id == tab
                    Box(
                        Modifier.heightIn(min = 44.dp)
                            .clip(ContinuousShape(14.dp))
                            .selectable(selected, role = Role.Tab, onClick = { tab = id })
                            .padding(horizontal = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val ink =
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        Box(
                            Modifier.height(40.dp)
                                .widthIn(min = 44.dp)
                                .clip(ContinuousShape(13.dp))
                                .background(
                                    if (selected)
                                        MaterialTheme.colorScheme.primary.copy(alpha = .12f)
                                    else androidx.compose.ui.graphics.Color.Transparent,
                                )
                                .padding(horizontal = 10.dp)
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) {
                            when (id) {
                                emojiTab ->
                                    Icon(AppIcons.Emoji, null, Modifier.size(25.dp), tint = ink)
                                libraryTab ->
                                    Icon(AppIcons.Heart, null, Modifier.size(25.dp), tint = ink)
                                whaleTab ->
                                    AsyncImage(jingStickers.first().art, null, Modifier.size(30.dp))
                                else ->
                                    Text(
                                        label,
                                        color = ink,
                                        style = PrismTypography.callout,
                                        maxLines = 1,
                                    )
                            }
                        }
                    }
                }
            }
        }
        val shown =
            when (tab) {
                recentTab -> recent
                libraryTab -> library
                else -> library.filter { tab == "pack/" + it.collection }
            }
        Box(Modifier.fillMaxWidth().height(trayHeight), contentAlignment = Alignment.Center) {
            if (tab == emojiTab) ChatEmojiGrid(emoji, delete)
            else if (tab != whaleTab && tab != libraryTab && shown.isEmpty()) {
                Text(
                    if (tab == recentTab) "发送过的表情包会显示在这里" else "可以在聊天配置中导入表情包",
                    style = PrismTypography.callout,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else
                key(tab) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(68.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (tab == libraryTab)
                            item(key = "add-custom-sticker") { AddCustomSticker(photo) }
                        if (tab == whaleTab)
                            items(jingStickers, key = { it.art }) { sticker ->
                                TrayStickerTile(sticker.title, sticker.art) { chooseWhale(sticker) }
                            }
                        else
                            items(shown, key = { it.id }) { sticker ->
                                val thumbnail by
                                    produceState(sticker.thumbnail, c.service, sticker.id) {
                                        if (value == null)
                                            value =
                                                try {
                                                    c.file(sticker.id, sticker.name)
                                                } catch (
                                                    e: kotlinx.coroutines.CancellationException,) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    null
                                                }
                                    }
                                TrayStickerTile(sticker.name, thumbnail) { choose(sticker) }
                            }
                    }
                }
        }
    }
}

@Composable
private fun TrayStickerTile(name: String, image: Any?, choose: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(ContinuousShape(12.dp))
            .clickable(role = Role.Button, onClick = choose)
            .padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (image != null) AsyncImage(image, null, Modifier.size(50.dp))
        else Icon(AppIcons.Image, null, Modifier.size(50.dp))
        Text(
            name,
            style = PrismTypography.footnote,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AddCustomSticker(add: () -> Unit) {
    val edge = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f)
    Box(
        Modifier.fillMaxWidth()
            .height(74.dp)
            .padding(6.dp)
            .drawWithCache {
                val stroke =
                    androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 1.dp.toPx(),
                        pathEffect =
                            androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                                floatArrayOf(5.dp.toPx(), 4.dp.toPx()),
                            ),
                    )
                onDrawBehind {
                    drawRoundRect(
                        edge,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
                        style = stroke,
                    )
                }
            }
            .clip(ContinuousShape(12.dp))
            .clickable(role = Role.Button, onClick = add)
            .testTag("add-custom-sticker")
            .semantics { contentDescription = "添加自定义表情" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(AppIcons.Add, null, Modifier.size(28.dp))
    }
}
