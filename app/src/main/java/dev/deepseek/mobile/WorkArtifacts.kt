package dev.deepseek.mobile

/**
 * A UI projection, never persisted. Legacy publishers do not record final/intermediate intent. A
 * file cited in the final prose, or published after the last operation, is a delivery. Earlier
 * uncited files remain inline as working material. Never move across a turn boundary.
 */
internal fun workArtifactEntries(entries: List<ChatEntry>): List<ChatEntry> {
    val result = mutableListOf<ChatEntry>()
    val turn = mutableListOf<ChatEntry>()
    fun flush() {
        if (turn.isEmpty()) return
        val lastOperation = turn.indexOfLast { it.type in setOf("tool", "terminal") }
        val lastReply = turn.indexOfLast {
            it.type in setOf("assistant", "stream_assistant") && it.text.isNotBlank()
        }
        val beforeReply =
            turn.take((lastReply + 1).coerceAtLeast(0)).indexOfLast {
                it.type in setOf("tool", "terminal")
            }
        val finalReferences =
            turn
                .take((lastReply + 1).coerceAtLeast(0))
                .drop(beforeReply + 1)
                .filter { it.type in setOf("assistant", "stream_assistant") }
                .flatMap { deliveredAttachmentIds(it.text) }
                .toSet()
        val deliveries = linkedSetOf<String>()
        turn.forEachIndexed { index, entry ->
            if (entry.type != "file" || entry.files.isEmpty()) {
                result.add(entry)
            } else {
                val (finalFiles, intermediate) =
                    entry.files.distinct().partition {
                        it in finalReferences || index > lastOperation
                    }
                deliveries.addAll(finalFiles)
                if (
                    intermediate.isNotEmpty() ||
                        entry.text.isNotEmpty() ||
                        entry.images.isNotEmpty()
                )
                    result.add(entry.copy(files = intermediate))
            }
        }
        if (deliveries.isNotEmpty())
            result.add(
                ChatEntry(
                    "work_delivery",
                    "",
                    files = deliveries.toList(),
                    taskId = turn.first().taskId,
                ),
            )
        turn.clear()
    }
    entries.forEach { entry ->
        if (entry.type == "user" || (turn.isNotEmpty() && entry.taskId != turn.last().taskId))
            flush()
        if (entry.type == "user") result.add(entry) else turn.add(entry)
    }
    flush()
    return result
}
