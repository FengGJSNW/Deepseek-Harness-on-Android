package dev.deepseek.mobile

/**
 * Consecutive activity only: an interim reply is a real boundary, never moved ahead of its work.
 */
internal data class WorkTimelineBlock(
    val start: Int,
    val activity: Boolean,
    val entries: List<ChatEntry>,
)

internal fun workTimelineBlocks(entries: List<ChatEntry>): List<WorkTimelineBlock> {
    val result = mutableListOf<WorkTimelineBlock>()
    var start = 0
    while (start < entries.size) {
        val activity = entries[start].type in workActivityTypes
        var end = start + 1
        while (end < entries.size && (entries[end].type in workActivityTypes) == activity) end++
        result.add(WorkTimelineBlock(start, activity, entries.subList(start, end)))
        start = end
    }
    return result
}

private val workActivityTypes = setOf("reasoning", "stream_reasoning", "tool", "terminal")

internal data class WorkTimelinePresentation(
    val details: List<ChatEntry>,
    val report: List<ChatEntry>,
)

/** Older records have no final-response marker. Only the last contiguous reply is the report. */
internal fun completedWorkTimeline(entries: List<ChatEntry>): WorkTimelinePresentation {
    val replyTypes = setOf("assistant", "stream_assistant")
    val last = entries.indexOfLast { it.type in replyTypes && it.text.isNotBlank() }
    var first = last
    while (first > 0 && entries[first - 1].type in replyTypes) first--
    val details = mutableListOf<ChatEntry>()
    val report = mutableListOf<ChatEntry>()
    entries.forEachIndexed { index, entry ->
        if ((last >= 0 && index in first..last) || entry.type == "work_delivery") report.add(entry)
        else details.add(entry)
    }
    return WorkTimelinePresentation(details, report)
}

internal fun workDurationLabel(startedAt: Long, finishedAt: Long): String {
    if (startedAt <= 0 || finishedAt < startedAt) return "用时未记录"
    var seconds = (finishedAt - startedAt) / 1000
    if (seconds == 0L) return "用时不足1秒"
    val text = buildString {
        for ((unit, label) in listOf(86400L to "天", 3600L to "小时", 60L to "分钟", 1L to "秒")) {
            val count = seconds / unit
            if (count > 0) append("$count$label")
            seconds %= unit
        }
    }
    return "用时 $text"
}
