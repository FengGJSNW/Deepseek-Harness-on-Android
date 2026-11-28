package dev.deepseek.mobile

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal fun quoteSummary(message: JSONObject): String {
    if (message.optString("status") == "withdrawn") return "原消息已撤回"
    val parts = message.items("parts")
    return parts
        .filter { it.optString("type") != "reply" }
        .joinToString(" ") { part ->
            when (part.optString("type")) {
                "text" -> part.optString("text")
                "image" -> "[图片]"
                "sticker" -> "[表情包]"
                "audio" -> "[语音]"
                "file" -> "[文件] " + part.optString("name")
                "forward" -> "[聊天记录]"
                "poke" -> "[戳一戳]"
                else -> ""
            }
        }
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(180)
        .ifBlank { "消息" }
}

@Composable
internal fun ChatQuote(id: String, modifier: Modifier = Modifier, remove: (() -> Unit)? = null) {
    val c = LocalRoleChat.current
    val key = c.service to c.room
    val local = c.messages.firstOrNull { it.optString("id") == id }
    var loaded by remember(key, id) { mutableStateOf<JSONObject?>(null) }
    var failed by remember(key, id) { mutableStateOf(false) }
    LaunchedEffect(key, id, c.online, local == null) {
        if (local == null && c.online) {
            try {
                loaded = c.get("message?room=" + Uri.encode(c.room) + "&id=" + Uri.encode(id))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    val message = local ?: loaded
    val author = message?.optString("author")
    val name =
        if (author == "user") SettingsPreferences.name.ifBlank { "user" }
        else author?.let(c::identity).orEmpty()
    val picture =
        message
            ?.takeIf { it.optString("status") != "withdrawn" }
            ?.items("parts")
            ?.firstOrNull {
                it.optString("type") == "sticker" ||
                    author == "user" && it.optString("type") == "image"
            }
    var image by remember(key, picture?.optString("id")) { mutableStateOf<File?>(null) }
    LaunchedEffect(key, picture?.optString("id")) {
        if (picture != null) {
            try {
                image = c.file(picture.getString("id"))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .widthIn(max = 300.dp)
            .clip(ContinuousShape(9.dp))
            .background(
                colors.onSurface.copy(
                    alpha = if (colors.background.luminance() < .5f) .11f else .065f,
                ),
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag(if (remove == null) "sent-quote" else "draft-quote"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            if (message == null) (if (failed) "原消息暂不可用" else "正在读取引用…")
            else name + "：" + if (image == null) quoteSummary(message) else "",
            Modifier.weight(1f, fill = false),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = PrismTypography.footnote,
            color = colors.onSurfaceVariant,
        )
        if (image != null)
            AsyncImage(
                image,
                "引用的图片",
                Modifier.size(32.dp).clip(ContinuousShape(4.dp)),
                contentScale = ContentScale.Crop,
            )
        if (remove != null)
            DshaIconButton("取消引用", remove, size = 28.dp) {
                Icon(AppIcons.Close, null, Modifier.size(14.dp))
            }
    }
}
