package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Only consecutive text fragments share a document; attachments retain their original position. */
internal fun workReplyGroups(entries: List<ChatEntry>): List<List<ChatEntry>> {
    val groups = mutableListOf<MutableList<ChatEntry>>()
    var textSize = 0
    fun plain(entry: ChatEntry) =
        entry.type in setOf("assistant", "stream_assistant") &&
            entry.images.isEmpty() &&
            entry.files.isEmpty()
    entries.forEach { entry ->
        val previous = groups.lastOrNull()?.lastOrNull()
        if (
            previous != null &&
                plain(previous) &&
                plain(entry) &&
                previous.taskId == entry.taskId &&
                textSize.toLong() + entry.text.length <= 65_536
        ) {
            groups.last().add(entry)
            textSize += entry.text.length
        } else {
            groups.add(mutableListOf(entry))
            textSize = entry.text.length
        }
    }
    return groups
}

internal fun workReplyUsesMath(documents: List<String>): Boolean =
    documents.sumOf { it.length.toLong() } <= 65_536 &&
        documents.none { it.contains("<details", ignoreCase = true) } &&
        documents.any { MathDocument.containsMath(it) }

internal fun workReplyMathHtml(documents: List<String>): String {
    require(documents.sumOf { it.length.toLong() } <= 65_536)
    if (documents.size == 1) return MathDocument.html(documents.single())
    // Parse independently: an unfinished fence/list in one streamed fragment must not absorb
    // the next reply. All resulting paragraphs still belong to one selectable DOM document.
    return documents.joinToString("\n") { "<section>${MathDocument.html(it)}</section>" }
}

@Composable
internal fun WorkReplyText(
    documents: List<String>,
    modifier: Modifier = Modifier,
    selectionPath: String = "",
) {
    if (workReplyUsesMath(documents)) {
        MathMessage(documents.joinToString("\n\n"), modifier, documents)
    } else {
        MarkdownSelectionContainer(modifier) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                documents.forEachIndexed { index, document ->
                    MarkdownText(
                        document,
                        previewImages = false,
                        selectionPath = "$selectionPath/document-$index",
                    )
                }
            }
        }
    }
}
