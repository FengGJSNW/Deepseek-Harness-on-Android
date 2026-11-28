package dev.deepseek.mobile

import android.content.Context
import android.icu.text.BreakIterator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

internal val chatEmoji =
    ("😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😋 😛 😜 🤪 😎 🤩 🥳 " +
            "😏 😒 😞 😔 😟 😕 🙁 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤯 😳 😱 😨 😰 😥 😓 🤗 🤔 🤭 🤫 🤥 " +
            "😶 😐 😑 🙄 😬 😮 😲 😴 🤤 😪 😵 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤑 🤠 😈 👻 💀 👽 🤖 💩 " +
            "👍 👎 👏 🙌 👐 🤲 🙏 🤝 ✌️ 🤞 🤟 🤘 👌 👈 👉 👆 👇 💪 👀 🧠 ❤️ 💔 💕 💖 💙 💚 💛 💜 " +
            "🐱 🐶 🐳 🐟 🌊 🌸 🌹 🌻 ☀️ 🌙 ⭐ ✨ 🔥 🎉 🎂 🍉 🍓 ☕ 🍚 🎁 ✅ ❌ ❓ 💯")
        .split(' ')

internal fun insertChatEmoji(value: TextFieldValue, emoji: String): TextFieldValue {
    val start = value.selection.min.coerceIn(0, value.text.length)
    val end = value.selection.max.coerceIn(start, value.text.length)
    return TextFieldValue(
        value.text.replaceRange(start, end, emoji),
        TextRange(start + emoji.length),
    )
}

/** Delete a grapheme, preserving emoji skin tones, flags and joined sequences. */
internal fun deleteChatGrapheme(value: TextFieldValue): TextFieldValue {
    val end = value.selection.max.coerceIn(0, value.text.length)
    var start = value.selection.min.coerceIn(0, end)
    if (start == end && end > 0) {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(value.text)
        start = iterator.preceding(end).coerceAtLeast(0)
    }
    return TextFieldValue(value.text.removeRange(start, end), TextRange(start))
}

@Composable
internal fun ChatEmojiGrid(choose: (String) -> Unit, delete: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("chat-emoji", Context.MODE_PRIVATE) }
    var recent by remember {
        mutableStateOf(
            prefs.getString("recent", "").orEmpty().split(' ').filter { it in chatEmoji },
        )
    }
    fun select(emoji: String) {
        recent = (listOf(emoji) + recent).distinct().take(16)
        prefs.edit().putString("recent", recent.joinToString(" ")).apply()
        choose(emoji)
    }
    Box(Modifier.fillMaxSize().testTag("emoji-grid")) {
        LazyVerticalGrid(
            GridCells.Adaptive(40.dp),
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 48.dp),
        ) {
            fun heading(text: String) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text,
                        Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = PrismTypography.footnote,
                    )
                }
            }
            if (recent.isNotEmpty()) {
                heading("最近使用")
                items(recent, key = { "recent/$it" }) { emoji ->
                    EmojiTile(emoji) { select(emoji) }
                }
            }
            heading("全部表情")
            items(chatEmoji, key = { it }) { emoji -> EmojiTile(emoji) { select(emoji) } }
        }
        DshaIconButton(
            "删除前一个字符",
            delete,
            Modifier.align(Alignment.BottomEnd),
            size = 44.dp,
            glass = true,
        ) {
            Icon(AppIcons.Backspace, null, Modifier.size(22.dp))
        }
    }
}

@Composable
private fun EmojiTile(emoji: String, choose: () -> Unit) {
    Box(
        Modifier.height(44.dp)
            .clip(ContinuousShape(10.dp))
            .clickable(role = Role.Button, onClick = choose),
        contentAlignment = Alignment.Center,
    ) {
        Text(emoji, fontSize = 27.sp)
    }
}
