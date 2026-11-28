package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class SelectionMessage(val id: String, val role: String)

internal val LocalSelectionMessage = compositionLocalOf<SelectionMessage?> { null }
internal val LocalContinuousSelection = compositionLocalOf<(() -> Unit)?> { null }

internal enum class SelectionCopyFormat {
    TEXT,
    MARKDOWN,
    JSON,
}

internal object ConversationSelection {
    private const val tag = "dsha.selection.message"

    fun annotate(text: AnnotatedString, message: SelectionMessage): AnnotatedString =
        AnnotatedString.Builder(text)
            .apply {
                addStringAnnotation(tag, "${message.role}:${message.id}", 0, text.length)
            }
            .toAnnotatedString()

    fun copy(text: AnnotatedString, format: SelectionCopyFormat): String {
        val ranges =
            text
                .getStringAnnotations(tag, 0, text.length)
                .filter { it.start < it.end }
                .sortedBy { it.start }
        val parts = mutableListOf<Pair<String, AnnotatedString>>()
        for (range in ranges) {
            val body = text.subSequence(range.start, range.end)
            val previous = parts.lastOrNull()
            if (previous?.first == range.item) {
                parts[parts.lastIndex] =
                    range.item to
                        AnnotatedString.Builder(previous.second)
                            .apply {
                                append("\n\n")
                                append(body)
                            }
                            .toAnnotatedString()
            } else parts.add(range.item to body)
        }
        if (parts.isEmpty()) parts.add("assistant:selection" to text)
        if (format == SelectionCopyFormat.JSON) {
            return JSONArray()
                .apply {
                    parts.forEach { (identity, body) ->
                        put(
                            JSONObject()
                                .put("role", identity.substringBefore(':'))
                                .put("content", MarkdownSelection.copy(body, false)),
                        )
                    }
                }
                .toString(2)
        }
        return parts.joinToString("\n\n") {
            MarkdownSelection.copy(it.second, format == SelectionCopyFormat.MARKDOWN)
        }
    }
}

@Composable
internal fun selectionAnnotatedText(
    text: AnnotatedString,
    defaultRole: String = "assistant",
): AnnotatedString {
    val message =
        LocalSelectionMessage.current
            ?: remember(defaultRole) { SelectionMessage(UUID.randomUUID().toString(), defaultRole) }
    return remember(text, message) { ConversationSelection.annotate(text, message) }
}

internal data class CopyCursor(val message: Int = 0, val offset: Int = 0)

internal data class ConversationCopyPage(val text: AnnotatedString, val next: CopyCursor?)

/** On-demand, bounded source view. A page is continuous text, not virtualized text nodes. */
internal fun conversationCopyPage(
    entries: List<ChatEntry>,
    start: CopyCursor,
    budget: Int = 96_000,
): ConversationCopyPage {
    require(budget >= 2)
    val result = AnnotatedString.Builder()
    var index = start.message
    var offset = start.offset
    var remaining = budget
    var count = 0
    while (index < entries.size && remaining > 0 && count < 40) {
        val entry = entries[index]
        val role = if (entry.type == "user") "user" else "assistant"
        if (result.length > 0) result.append("\n\n")
        val labelStart = result.length
        result.append(if (role == "user") "用户\n" else "Agent\n")
        result.addStyle(
            SpanStyle(fontWeight = FontWeight.SemiBold, color = WhaleMuted),
            labelStart,
            result.length,
        )
        var end = minOf(entry.text.length, offset + remaining)
        // Never split a UTF-16 surrogate pair across pages.
        if (end < entry.text.length && end > offset && entry.text[end - 1].isHighSurrogate()) end--
        if (end == offset && offset < entry.text.length) break
        val body =
            MarkdownSelection.block(AnnotatedString(entry.text.substring(offset, end)), "raw")
        result.append(
            ConversationSelection.annotate(body, SelectionMessage(index.toString(), role)),
        )
        remaining -= end - offset
        count++
        if (end < entry.text.length)
            return ConversationCopyPage(result.toAnnotatedString(), CopyCursor(index, end))
        index++
        offset = 0
    }
    return ConversationCopyPage(
        result.toAnnotatedString(),
        if (index < entries.size) CopyCursor(index, offset) else null,
    )
}

@Composable
internal fun ConversationSelectionHost(messages: List<ChatEntry>, content: @Composable () -> Unit) {
    var source by remember { mutableStateOf<List<ChatEntry>?>(null) }
    val latest by rememberUpdatedState(messages)
    val open = remember {
        {
            source = latest.filter {
                it.type in setOf("user", "assistant", "stream_assistant") && it.text.isNotBlank()
            }
        }
    }
    CompositionLocalProvider(LocalContinuousSelection provides open) {
        MarkdownSelectionContainer(Modifier.fillMaxSize(), content)
    }
    source?.let { entries ->
        // Freeze only the displayed text snapshot; streaming continues in the conversation.
        var history by remember(entries) { mutableStateOf(listOf(CopyCursor())) }
        val page = remember(entries, history) { conversationCopyPage(entries, history.last()) }
        WhaleSheet("连续原文选择", "可跨用户与 Agent 消息框选；公式保留原文。较长会话按段查看。", { source = null }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshaTextButton(
                    onClick = { history = history.dropLast(1) },
                    enabled = history.size > 1,
                ) {
                    DshaButtonLabel("上一段")
                }
                DshaTextButton(
                    onClick = { page.next?.let { history = history + it } },
                    enabled = page.next != null,
                ) {
                    DshaButtonLabel("下一段")
                }
                Text(
                    "第 ${history.size} 段",
                    style = PrismTypography.caption,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            key(history.last()) {
                MarkdownSelectionContainer(Modifier.fillMaxWidth()) {
                    Text(
                        page.text,
                        style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}
