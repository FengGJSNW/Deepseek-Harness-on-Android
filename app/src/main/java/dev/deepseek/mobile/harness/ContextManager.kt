package dev.deepseek.mobile.harness

import android.content.Context
import android.util.AtomicFile
import dev.deepseek.mobile.*
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Instructions are user-owned; memories are facts; session summaries are retrievable episodes. */
internal class ContextManager(
    private val context: Context,
    private val memories: MemoryStore,
    private val permissions: PermissionManager,
) {
    private val root = File(context.filesDir, "harness/context").apply { mkdirs() }
    private val lock = Any()

    private fun instructionFile(scope: String, project: String): File {
        require(scope in setOf("global", "project", "personality", "session"))
        if (scope == "session") {
            require(project.isNotBlank())
            return File(root, "instructions/session-" + MemoryStore.hash(project) + ".md")
        }
        if (scope == "project") UUID.fromString(project)
        return File(
            root,
            if (scope == "project") "instructions/project-$project.md"
            else "instructions/$scope.md",
        )
    }

    fun instruction(scope: String, project: String = ""): JSONObject =
        synchronized(lock) {
            val file = instructionFile(scope, project)
            val text =
                if (file.exists()) String(AtomicFile(file).readFully(), Charsets.UTF_8) else ""
            require(text.toByteArray().size <= 32768)
            JSONObject()
                .put("scope", scope)
                .put("text", text)
                .put("sha256", MemoryStore.hash(text))
                .put("agentWritable", false)
        }

    /** Called only by the user editor. No Agent/MCP/Hook API writes these files. */
    fun saveUserInstruction(scope: String, project: String, text: String, expectedHash: String) =
        synchronized(lock) {
            require(text.toByteArray().size <= 32768 && !text.contains('\u0000'))
            check(instruction(scope, project).getString("sha256") == expectedHash) {
                "指令已更新，请重新读取后合并"
            }
            write(instructionFile(scope, project), text.toByteArray())
            instruction(scope, project)
        }

    private fun scopes(task: PhoneTask) =
        listOf("global" to "", "persona" to "") +
            if (task.projectId.isNotBlank()) listOf("project" to task.projectId) else emptyList()

    fun startup(
        task: PhoneTask,
        includeMemory: Boolean = true,
        @Suppress("UNUSED_PARAMETER") checkpoint: String = "",
    ): JSONObject =
        synchronized(lock) {
            val result = JSONObject()
            // Read current local snapshots each request; never pin a stale session copy after
            // writes.
            // Only summaries and bounded query matches cross the bridge into the model prompt.
            val current = if (includeMemory) readableMemories(task) else emptyList()
            var remaining = 4000
            current.forEach { memory ->
                val summary =
                    memoryTextPrefix(
                        memory.text
                            .lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotBlank() && !it.startsWith("```") }
                            .take(8)
                            .joinToString("\n"),
                        minOf(480, remaining),
                    )
                remaining -= summary.length
                result.put(
                    memory.scope,
                    JSONObject()
                        .put("scope", memory.scope)
                        .put("name", memory.filename)
                        .put("path", memory.logicalPath)
                        .put("summary", summary)
                        .put("totalBytes", memory.text.toByteArray(Charsets.UTF_8).size)
                        .put("totalLines", memoryLineStarts(memory.text).size)
                        .put("sha256", memory.sha256)
                        .put("detailAvailable", memory.text.trim() != summary),
                )
            }
            if (includeMemory)
                result.put(
                    "memoryMatches",
                    memoryMatches(current, task.text.take(256), 4, 900, remaining),
                )
            val instructions = JSONArray()
            for (name in
                listOf("personality", "global") +
                    (if (task.projectId.isNotBlank()) listOf("project") else emptyList()) +
                    (if (
                        task.sessionId.isNotBlank() &&
                            instructionFile("session", task.sessionId).isFile
                    )
                        listOf("session")
                    else emptyList())) {
                if (
                    permissions
                        .evaluate(
                            PermissionContext(
                                sessionId = task.sessionId,
                                projectId = task.projectId,
                            ),
                            Capability.INSTRUCTIONS_READ,
                            name,
                        )
                        .effect == PermissionEffect.ALLOW
                )
                    instructions.put(
                        instruction(
                            name,
                            if (name == "session") task.sessionId else task.projectId,
                        ),
                    )
            }
            result.put("instructions", instructions)
            if (!includeMemory) return@synchronized result
            result
                .put(
                    "sessionSummary",
                    if (
                        permissions
                            .evaluate(
                                PermissionContext(
                                    sessionId = task.sessionId,
                                    projectId = task.projectId,
                                ),
                                Capability.MEMORY_READ,
                                "session:${task.sessionId}",
                            )
                            .effect == PermissionEffect.ALLOW
                    )
                        sessionSummary(task.sessionId)
                    else JSONObject(),
                )
                .put(
                    "relatedSessions",
                    if (task.text.isBlank()) JSONArray()
                    else searchSessions(task, task.text.take(256), false, 4),
                )
        }

    private fun readableMemories(task: PhoneTask): List<MemorySnapshot> =
        scopes(task).mapNotNull { (scope, id) ->
            if (
                permissions
                    .evaluate(
                        PermissionContext(sessionId = task.sessionId, projectId = task.projectId),
                        Capability.MEMORY_READ,
                        memoryResource(scope, task.sessionId, id),
                    )
                    .effect == PermissionEffect.ALLOW
            )
                memories.read(scope, id)
            else null
        }

    fun searchMemory(task: PhoneTask, query: String, limit: Int = 8): JSONArray {
        require(query.length in 1..256)
        return memoryMatches(readableMemories(task), query, limit.coerceIn(1, 20), 1600, 8000)
    }

    private fun memoryMatches(
        current: List<MemorySnapshot>,
        query: String,
        limit: Int,
        snippetLimit: Int,
        budget: Int,
    ): JSONArray {
        if (query.isBlank() || budget <= 0) return JSONArray()
        data class Hit(val rank: Int, val memory: MemorySnapshot, val line: Int, val offset: Int)
        val matches = mutableListOf<Hit>()
        val terms = queryTerms(query)
        current.forEach { memory ->
            val starts = memoryLineStarts(memory.text)
            starts.forEachIndexed { index, start ->
                val line =
                    memory.text
                        .substring(start, starts.getOrNull(index + 1) ?: memory.text.length)
                        .trimEnd('\r', '\n')
                val rank = score(terms, line)
                if (rank > 0) {
                    // Center a long line around the match rather than returning its unrelated
                    // prefix.
                    val value = line.lowercase()
                    val position =
                        (terms.words + terms.pairs)
                            .map { value.indexOf(it) }
                            .filter { it >= 0 }
                            .minOrNull() ?: 0
                    matches +=
                        Hit(rank, memory, index + 1, start + (position - 80).coerceAtLeast(0))
                }
            }
        }
        var remaining = budget
        val selected = JSONArray()
        val covered = mutableMapOf<String, MutableList<IntRange>>()
        for (hit in matches.sortedByDescending { it.rank }) {
            if (selected.length() >= limit || remaining <= 0) break
            val scope = hit.memory.scope
            val line = hit.line
            if (covered[scope].orEmpty().any { line in it }) continue
            val match =
                hit.memory.readRange(
                    startLine = line,
                    endLine = line + 2,
                    offset = hit.offset,
                    maxChars = snippetLimit,
                )
            val text = memoryTextPrefix(match.getString("text"), remaining)
            if (text.isEmpty()) continue
            remaining -= text.length
            val endLine = line + Regex("\\r\\n|\\n|\\r").findAll(text.trimEnd('\r', '\n')).count()
            selected.put(
                JSONObject()
                    .put("scope", scope)
                    .put("line", line)
                    .put("endLine", endLine)
                    .put("offset", match.getInt("offset"))
                    .put("text", text)
                    .put("sha256", match.getString("sha256")),
            )
            covered.getOrPut(scope) { mutableListOf() }.add(line..endLine)
        }
        return selected
    }

    private fun summaryFile(id: String): File {
        UUID.fromString(id)
        return File(root, "summaries/$id.json")
    }

    fun sessionSummary(id: String): JSONObject =
        synchronized(lock) {
            val file = summaryFile(id)
            if (file.isFile) JSONObject(String(AtomicFile(file).readFully()))
            else {
                val conversation = AssistantState.sessions.firstOrNull { it.id == id }
                JSONObject()
                    .put("sessionId", id)
                    .put("projectId", conversation?.projectId.orEmpty())
                    .put("title", conversation?.title.orEmpty())
                    .put("summary", "")
            }
        }

    fun complete(task: PhoneTask, status: String) =
        synchronized(lock) {
            val conversation =
                AssistantState.sessions.firstOrNull { it.id == task.sessionId }
                    ?: return@synchronized
            val answer =
                conversation.messages
                    .lastOrNull {
                        it.taskId == task.id && it.type in setOf("assistant", "stream_assistant")
                    }
                    ?.text
                    .orEmpty()
            // Episode summary only. Raw tool logs and transient output never enter long-term
            // memory.
            val summary =
                JSONObject()
                    .put("sessionId", task.sessionId)
                    .put("projectId", task.projectId)
                    .put("title", conversation.title)
                    .put("goal", task.text.take(240))
                    .put("summary", answer.take(900))
                    .put("status", status)
                    .put("updatedAt", System.currentTimeMillis())
            write(summaryFile(task.sessionId), summary.toString().toByteArray())
        }

    fun sameProject(task: PhoneTask, other: Conversation) =
        other.id == task.sessionId ||
            (task.projectId.isNotBlank() && other.projectId == task.projectId)

    fun searchSessions(
        task: PhoneTask,
        query: String,
        includeOther: Boolean,
        limit: Int = 8,
    ): JSONArray {
        require(query.length <= 256)
        val candidates =
            AssistantState.sessions.filter {
                it.id != task.sessionId &&
                    (includeOther || sameProject(task, it)) &&
                    permissions
                        .evaluate(
                            PermissionContext(
                                sessionId = task.sessionId,
                                projectId = task.projectId,
                            ),
                            Capability.MEMORY_READ,
                            "session:${it.id}",
                        )
                        .effect == PermissionEffect.ALLOW
            }
        val results =
            candidates
                .map { conversation ->
                    val summary = sessionSummary(conversation.id)
                    val text =
                        summary.optString("title") +
                            " " +
                            summary.optString("goal") +
                            " " +
                            summary.optString("summary")
                    score(query, text) to summary
                }
                .filter { it.first > 0 || query.isBlank() }
                .sortedByDescending { it.first }
                .take(limit.coerceIn(1, 20))
        return JSONArray(results.map { it.second })
    }

    fun readSession(id: String, offset: Int, limit: Int): JSONObject {
        val conversation = AssistantState.sessions.firstOrNull { it.id == id } ?: error("会话不存在")
        val entries =
            conversation.messages.filter { it.type in setOf("user", "assistant", "system") }
        val text = entries.joinToString("\n\n") { "${it.type}: ${it.text}" }
        val start = offset.coerceIn(0, text.length)
        return sessionSummary(id)
            .put("text", text.drop(start).take(limit.coerceIn(100, 12000)))
            .put("offset", start)
            .put("totalChars", text.length)
    }

    companion object {
        fun memoryResource(scope: String, sessionId: String, projectId: String): String =
            when (scope) {
                "session" -> "session:$sessionId"
                "project" -> "project:$projectId"
                else -> scope
            }

        private fun write(file: File, bytes: ByteArray) {
            file.parentFile!!.mkdirs()
            val atomic = AtomicFile(file)
            val out = atomic.startWrite()
            try {
                out.write(bytes)
                atomic.finishWrite(out)
            } catch (error: Throwable) {
                atomic.failWrite(out)
                throw error
            }
        }

        private data class SearchTerms(val words: List<String>, val pairs: List<String>)

        private fun queryTerms(query: String) =
            SearchTerms(
                query
                    .lowercase()
                    .split(Regex("[^\\p{L}\\p{N}_-]+"))
                    .filter { it.length >= 2 }
                    .take(20),
                if (query.length <= 96)
                    query.windowed(2).filter { it.all { c -> c.code > 127 } }.distinct()
                else emptyList(),
            )

        private fun score(query: String, text: String): Int = score(queryTerms(query), text)

        private fun score(terms: SearchTerms, text: String): Int {
            val value = text.lowercase()
            return terms.words.count { value.contains(it) } * 8 +
                terms.pairs.count { value.contains(it) }
        }
    }
}
