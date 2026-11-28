package dev.deepseek.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONArray

/** Count completed user/assistant exchanges, not tool events or streaming fragments. */
internal fun completedPredictionRounds(entries: List<ChatEntry>): Int {
    var waiting = false
    var rounds = 0
    entries.forEach {
        when (it.type) {
            "user" -> waiting = true
            "assistant" ->
                if (waiting && it.text.isNotBlank()) {
                    rounds++
                    waiting = false
                }
        }
    }
    return rounds
}

internal fun cleanWorkPrediction(value: String): String =
    value
        .trim()
        .removeSurrounding("\"")
        .removeSurrounding("“", "”")
        .takeIf { it.isNotBlank() && it.length <= 300 && !it.contains("```") }
        .orEmpty()

internal fun workPredictionContext(
    memory: String,
    history: List<ChatEntry>,
    related: List<List<ChatEntry>>,
): String {
    fun excerpt(entries: List<ChatEntry>, count: Int, budget: Int): JSONArray {
        var remaining = budget
        val records = mutableListOf<org.json.JSONObject>()
        for (entry in
            entries.filter { it.type in setOf("user", "assistant") }.takeLast(count).asReversed()) {
            if (remaining < 80) break
            var text = entry.text.takeLast(minOf(1600, remaining - 64))
            var record = chatJson("speaker" to entry.type, "message" to text)
            while (record.toString().length + 1 > remaining && text.isNotEmpty()) {
                text = text.takeLast(text.length / 2)
                record = chatJson("speaker" to entry.type, "message" to text)
            }
            records.add(record)
            remaining -= record.toString().length + 1
        }
        return JSONArray(records.asReversed())
    }
    // Truncate individual values, never the serialized envelope or a speaker label.
    return chatJson(
            "target_speaker" to "user",
            "project_memory" to memory.take(3000),
            "related_conversations" to JSONArray(related.take(3).map { excerpt(it, 6, 1000) }),
            "current_conversation" to excerpt(history, 16, 7000),
            "user_style_examples" to excerpt(history.filter { it.type == "user" }, 6, 1600),
            "request" to "预测用户接下来会发给 Agent 的一句话；不要继续 Agent 的回复。",
        )
        .toString()
}

private data class PredictionContext(
    val room: String,
    val project: String,
    val model: String,
    val history: List<ChatEntry>,
    val related: List<List<ChatEntry>>,
)

/** A cancellable, tool-free suggestion. It never writes the draft or sends a message itself. */
@Composable
internal fun rememberWorkPrediction(
    c: Conversation,
    busy: Boolean,
    active: Boolean = true,
): String {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val history = c.messages.filter { it.type in setOf("user", "assistant") }.toList()
    val related =
        if (c.projectId.isBlank()) emptyList()
        else
            AssistantState.sessions
                .filter { it.id != c.id && it.projectId == c.projectId }
                .sortedByDescending { it.updatedAt }
                .take(3)
                .map {
                    it.messages.filter { e -> e.type in setOf("user", "assistant") }.takeLast(12)
                }
    val model = AssistantState.policy.main(c.model, c.modelConnection)?.ref.orEmpty()
    val key = PredictionContext(c.id, c.projectId, model, history, related)
    val enough =
        completedPredictionRounds(history) + related.sumOf(::completedPredictionRounds) >= 3
    val allowed =
        active &&
            SettingsPreferences.predictions &&
            enough &&
            !busy &&
            c.draft.isBlank() &&
            c.images.isEmpty() &&
            c.files.isEmpty() &&
            model.isNotBlank()
    var suggestion by remember(key) { mutableStateOf("") }
    var attempted by remember(key, SettingsPreferences.predictions) { mutableStateOf(false) }
    DisposableEffect(key, allowed) {
        val request = ChatTurnRequest()
        val job =
            if (allowed && !attempted)
                scope.launch {
                    // Let streaming completion, navigation and quick typing settle before opening a
                    // request.
                    delay(650)
                    val timeout = launch {
                        delay(30_000)
                        request.cancel()
                    }
                    try {
                        val value =
                            withContext(Dispatchers.IO) {
                                val memory =
                                    if (key.project.isBlank()) ""
                                    else
                                        runCatching {
                                                MemoryStore(context)
                                                    .read("project", key.project)
                                                    .text
                                                    .take(4000)
                                            }
                                            .getOrDefault("")
                                val historyText =
                                    workPredictionContext(memory, key.history, key.related)
                                val messages = workPredictionMessages(historyText)
                                ChatModelBridge(context)
                                    .complete(
                                        request,
                                        key.model,
                                        messages.toString(),
                                        streaming = false,
                                        maxOutputTokens = 256,
                                        update = {},
                                    )
                            }
                        ensureActive()
                        AssistantState.sessions
                            .firstOrNull { it.id == key.room }
                            ?.let { conversation ->
                                val usage = value.optJSONObject("usage")
                                val modelId = key.model.substringAfter("::", key.model)
                                conversation.usage =
                                    if (usage != null)
                                        conversation.usage.record(usage, modelId, "预测消息")
                                    else
                                        conversation.usage
                                            .activity(
                                                java.time.LocalDate.now().toString(),
                                                modelId,
                                                "预测消息",
                                                calls = 1,
                                            )
                                            .copy(requests = conversation.usage.requests + 1)
                                AssistantState.persist()
                            }
                        attempted = true
                        suggestion =
                            parseWorkPrediction(
                                value
                                    .getJSONArray("choices")
                                    .getJSONObject(0)
                                    .getJSONObject("message")
                                    .optString("content"),
                            )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A suggestion is optional. Preserve the normal composer if the provider
                        // fails.
                    } finally {
                        timeout.cancel()
                    }
                }
            else null
        onDispose {
            request.cancel()
            job?.cancel()
        }
    }
    return if (allowed) suggestion else ""
}
