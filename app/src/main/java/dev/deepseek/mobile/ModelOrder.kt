package dev.deepseek.mobile

/** Display presets used only to seed the main Agent picker. */
internal fun defaultChatOrder(rows: Collection<ConnectedModel>): List<ConnectedModel> =
    rows.groupBy { it.connection.id }.values.flatMap { group ->
        group.map(::ModelSortKey).sortedWith(displayOrder).map { it.row }
    }

private class ModelSortKey(val row: ConnectedModel) {
    val id = row.model.id.substringAfterLast('/').lowercase()
    val version = modelVersion(id)
    val family = familyRank(id)
    val released = row.published.takeIf { it > 0 } ?: snapshotDate(id)
}

private val displayOrder = compareByDescending<ModelSortKey> { it.version.first }
    .thenByDescending { it.version.second }
    .thenByDescending { if (it.version.first == 0) it.released else 0L }
    .thenBy { it.family }
    .thenByDescending { it.released }
    .thenBy { it.id }

private val generation = Regex(
    """(?:gpt-|claude-(?:[a-z]+-)?|gemini-|grok-|kimi-k|glm-|qwen-?|deepseek-v|minimax-m|doubao-(?:seed-)?|mistral-(?:large-|medium-|small-)?)(\d{1,2})(?!\d)(?:[.-](\d{1,2})(?!\d))?""",
)
private val mistralRelease = Regex("""^mistral-(?:large|medium|small)-(\d{2})(\d{2})$""")
private val dateSuffix = Regex("""(?:^|-)(20\d\d)-?(\d\d)-?(\d\d)(?:$|-)""")
private val flashAliases = setOf(ApiModels.FLASH, "deepseek-v4-flash", "deepseek-v4-flash-vision-exp")

private fun snapshotDate(id: String): Long {
    val date = dateSuffix.find(id)?.groupValues ?: return 0L
    return runCatching {
        java.time.LocalDate.of(date[1].toInt(), date[2].toInt(), date[3].toInt()).toEpochDay() * 86400L
    }.getOrDefault(0L)
}

private fun modelVersion(id: String): Pair<Int, Int> {
    if (id in flashAliases) return 4 to 1
    val match = mistralRelease.matchEntire(id) ?: generation.find(id) ?: return 0 to 0
    return match.groupValues[1].toInt() to (match.groupValues[2].toIntOrNull() ?: 0)
}

private val familyPriority = listOf(
    listOf("astra", "sol", "terra", "luna"),
    listOf("mythos", "fable", "opus", "sonnet", "haiku"),
    listOf("carbon", "neon", "hydrogen", "argon"),
    listOf("max", "plus", "turbo"),
    listOf("large", "medium", "small"),
)

private fun familyRank(id: String): Int {
    val words = id.split('-', '.')
    for (family in familyPriority) {
        val index = family.indexOfFirst { it in words }
        if (index >= 0) return index
    }
    return when {
        "pro" in words -> 0
        "nano" in words || "lite" in words || "flashx" in words -> 4
        "mini" in words || "flash" in words || "fast" in words -> 3
        else -> 1
    }
}
