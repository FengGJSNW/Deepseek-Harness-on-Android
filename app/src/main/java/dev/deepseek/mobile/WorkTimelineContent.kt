package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** The same chronological body serves live work and the completed task's detail disclosure. */
@Composable
internal fun WorkTimelineContent(
    entries: List<ChatEntry>,
    owner: String,
    status: String,
    path: String,
) {
    val blocks = remember(entries) { workTimelineBlocks(entries) }
    MarkdownSelectionContainer(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                key(block.start, block.activity) {
                    if (block.activity) {
                        val current by rememberUpdatedState(block.entries)
                        val reasoning = mergedTimelineReasoning(block.entries)
                        val executions =
                            block.entries.filter { it.type in setOf("tool", "terminal") }
                        DisableSelection {
                            Column(Modifier.fillMaxWidth().testTag("agent-activity-summary")) {
                                if (reasoning != null)
                                    ThinkingDisclosure(
                                        reasoning,
                                        owner,
                                        framed = false,
                                        liveText = {
                                            mergedTimelineReasoning(current)?.text.orEmpty()
                                        },
                                        taskStatus = status,
                                    )
                                if (executions.isNotEmpty())
                                    ToolGroup(executions, framed = false, taskStatus = status)
                            }
                        }
                    } else {
                        workReplyGroups(block.entries).forEachIndexed { index, parts ->
                            val entry = parts.first()
                            when (entry.type) {
                                "changes" -> ChangesCard(entry.text)
                                "work_delivery" ->
                                    DisableSelection {
                                        Column(
                                            Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            entry.files.forEach { AttachmentCard(it) }
                                        }
                                    }
                                "file" -> {
                                    DisableSelection {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            entry.files.forEach { WorkInlineAttachment(it) }
                                        }
                                    }
                                    if (entry.text.isNotBlank() || entry.images.isNotEmpty())
                                        ChatMessage(
                                            entry.copy(files = emptyList()),
                                            showHeader = false,
                                        )
                                }
                                else ->
                                    ChatMessage(
                                        if (entry.type in setOf("assistant", "stream_assistant"))
                                            entry.copy(
                                                type = "assistant",
                                                text = parts.joinToString("\n\n") { it.text },
                                            )
                                        else entry,
                                        showHeader = false,
                                        replyParts = parts.map { it.text },
                                        selectionPath = "$path-${block.start}-$index",
                                    )
                            }
                        }
                    }
                }
            }
        }
    }
}
