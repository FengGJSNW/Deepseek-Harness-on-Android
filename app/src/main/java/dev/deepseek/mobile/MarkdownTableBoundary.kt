package dev.deepseek.mobile

/**
 * GFM tables cannot interrupt prose: isolate a complete header/separator pair, not arbitrary pipes.
 */
private val tableFence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
private val tableSeparator = Regex(":?-{3,}:?")

internal fun markdownTableBoundaries(raw: String): String {
    val lines = raw.lines()
    val output = mutableListOf<String>()
    var fence = ""
    lines.forEachIndexed { index, line ->
        val delimiter = tableFence.matchEntire(line)
        val marker = delimiter?.groupValues?.get(1)
        if (marker != null) {
            val suffix = delimiter.groupValues[2]
            if (fence.isEmpty()) {
                if (marker.first() != '`' || '`' !in suffix) fence = marker
            } else if (
                marker.first() == fence.first() && marker.length >= fence.length && suffix.isBlank()
            ) {
                fence = ""
            }
        } else if (
            fence.isEmpty() && !line.startsWith("    ") && !line.startsWith("\t") && '|' in line
        ) {
            val next = lines.getOrNull(index + 1)?.trim().orEmpty()
            val cells = next.removePrefix("|").removeSuffix("|").split('|').map { it.trim() }
            val header = line.trim().removePrefix("|").removeSuffix("|").split('|')
            if (
                '|' in next &&
                    cells.size == header.size &&
                    cells.all { tableSeparator.matches(it) } &&
                    output.lastOrNull()?.isNotBlank() == true
            )
                output.add("")
        }
        output.add(line)
    }
    return output.joinToString("\n")
}
