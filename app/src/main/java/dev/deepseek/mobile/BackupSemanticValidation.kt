package dev.deepseek.mobile

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Checks application records in private staging, never user project source files or live state. */
internal object BackupSemanticValidation {
    private const val MAX_JSON_BYTES = 32L * 1024 * 1024
    private val active = setOf("queued", "running", "waiting", "stopping", "reviewing", "streaming")
    private val idPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
    const val recoveryDescription = "运行中及待执行任务恢复为已中断；执行权限恢复为询问，关闭终端与沙箱自动访问，历史待发消息不自动重发"

    fun validateAndSanitize(root: File, includedRoots: Set<String>) {
        require(root.isDirectory && root.canonicalFile == root.absoluteFile) { "备份暂存目录无效" }
        fun included(path: String) = includedRoots.any { path == it || path.startsWith("$it/") }
        fun record(path: String, validate: (Any) -> Unit) {
            if (!included(path)) return
            val file = File(root, path)
            if (!file.exists()) return
            rewrite(file, validate)
        }
        record("conversations-v3.json") { conversations(it as? JSONObject ?: error("会话格式无效")) }
        record("agents-v1.json") { agents(it as? JSONArray ?: error("智能体格式无效")) }
        record("changes-v1.json") { changes(it as? JSONArray ?: error("改动记录格式无效")) }
        record("portable-settings.json") {
            val value = it as? JSONObject ?: error("便携设置格式无效")
            val safe = BackupPortableSettings.sanitizeForImport(value)
            require(
                !safe.getJSONObject("groups").has(BackupChatProfiles.group) ||
                    included("role-chat"),
            ) {
                "角色配置库必须与本机 Chat 数据一同恢复"
            }
            value.put("groups", safe.getJSONObject("groups"))
        }
        record("experience.json") {
            BackupPortableSettings.legacy(it as? JSONObject ?: error("旧体验设置格式无效"))
        }
        if (included("attachments")) {
            removeAtomicSidecars(File(root, "attachments")) { it == "metadata.json" }
            attachments(File(root, "attachments"))
        }
        for (path in listOf("events", "harness/context/summaries")) {
            if (included(path)) removeAtomicSidecars(File(root, path)) { it.endsWith(".json") }
        }
        if (included("workplace") || included("harness/workspaces")) {
            require(included("workplace") && included("harness/workspaces")) {
                "工作区文件与工作区元数据必须同时恢复"
            }
            workspaces(root)
        }
        if (included("events"))
            jsonFiles(File(root, "events")) {
                require(it is JSONArray) { "会话事件格式无效" }
                for (i in 0 until it.length()) require(it.get(i) is JSONObject) { "会话事件条目无效" }
            }
        if (included("harness/context/summaries")) {
            jsonFiles(File(root, "harness/context/summaries")) {
                val value = it as? JSONObject ?: error("会话摘要格式无效")
                value.string("sessionId")
                for (key in listOf("projectId", "title", "goal", "summary", "status")) value
                    .optionalString(key)
                if (value.optString("status") in active) value.put("status", "interrupted")
            }
        }
    }

    private fun conversations(value: JSONObject) {
        val sessions = value.objects("sessions", required = true)
        val sessionIds = HashSet<String>()
        for (session in sessions) {
            require(
                idPattern.matches(session.string("id")) && sessionIds.add(session.string("id")),
            ) {
                "会话 ID 无效或重复"
            }
            session.optionalString("title")
            session.optionalString("draft")
            session.strings("images")
            session.strings("attachments")
            messages(session.objects("messages"))
            workPlan(session)
            safePermissions(session)
        }
        val projectIds = HashSet<String>()
        for (project in value.objects("projects")) {
            require(
                idPattern.matches(project.string("id")) && projectIds.add(project.string("id")),
            ) {
                "项目 ID 无效或重复"
            }
            project.optionalString("title")
            project.put("defaultSandboxId", "")
        }
        val taskIds = HashSet<String>()
        for (task in value.objects("tasks")) {
            require(idPattern.matches(task.string("id")) && taskIds.add(task.string("id"))) {
                "任务 ID 无效或重复"
            }
            for (key in listOf("sessionId", "text", "model", "effort", "access")) task.string(key)
            for (key in listOf("images", "files", "steps", "sandboxIds")) task.strings(key)
            task.optionalString("status")
            if (task.optString("status") in active) {
                task.put("status", "interrupted")
                task.put("progress", "从备份恢复，任务未自动重试")
            }
            for (check in task.objects("verifications")) {
                check.optionalString("outcome")
                if (check.optString("outcome") in active) {
                    check.put("outcome", "interrupted")
                    check.put("detail", "从备份恢复，验证没有完成")
                    check.put("exit_code", JSONObject.NULL)
                }
            }
            workPlan(task)
            safePermissions(task)
        }
    }

    private fun workPlan(owner: JSONObject) {
        if (!owner.has("workPlan")) return
        val plan = owner.getJSONObject("workPlan")
        plan.optionalString("goal")
        require(plan.optString("goal").length <= 500) { "计划目标过长" }
        val revision = if (plan.has("revision")) plan.get("revision") else 0
        require(
            revision is Number &&
                revision.toDouble().isFinite() &&
                revision.toDouble() == revision.toInt().toDouble() &&
                revision.toInt() >= 0,
        ) {
            "计划版本无效"
        }
        val steps = plan.objects("steps")
        require(steps.size <= 20 && steps.count { it.optString("status") == "in_progress" } <= 1) {
            "计划步骤数量或状态无效"
        }
        val byId = linkedMapOf<String, JSONObject>()
        val dependencies = linkedMapOf<String, List<String>>()
        for (step in steps) {
            val id = step.string("id")
            val title = step.string("title")
            val status = step.string("status")
            step.optionalString("note")
            val note = step.optString("note")
            require(id.matches(Regex("[A-Za-z0-9_-]{1,40}")) && byId.put(id, step) == null) {
                "计划步骤标识无效或重复"
            }
            require(
                title.isNotBlank() &&
                    title.length <= 200 &&
                    note.length <= 500 &&
                    status in setOf("pending", "in_progress", "completed", "blocked") &&
                    (status != "blocked" || note.isNotBlank()),
            ) {
                "计划步骤内容或状态无效"
            }
            step.strings("depends_on")
            val links = step.optJSONArray("depends_on") ?: JSONArray()
            require(links.length() <= 20) { "计划步骤依赖过多" }
            dependencies[id] = (0 until links.length()).map { links.getString(it) }
        }
        for ((id, links) in dependencies) {
            require(links.distinct().size == links.size && links.all { it != id && it in byId }) {
                "计划步骤依赖无效"
            }
            if (byId.getValue(id).getString("status") in setOf("in_progress", "completed")) {
                require(links.all { byId.getValue(it).getString("status") == "completed" }) {
                    "计划步骤依赖尚未完成"
                }
            }
        }
        val visiting = HashSet<String>()
        val visited = HashSet<String>()
        fun visit(id: String) {
            if (id in visited) return
            require(visiting.add(id)) { "计划步骤依赖存在循环" }
            dependencies.getValue(id).forEach(::visit)
            visiting.remove(id)
            visited.add(id)
        }
        byId.keys.forEach(::visit)
        var changed = false
        for (step in steps) if (step.getString("status") == "in_progress") {
            val previous = step.optString("note")
            step
                .put("status", "blocked")
                .put(
                    "note",
                    ("从备份恢复，执行已中断，请确认后继续。" + if (previous.isBlank()) "" else "\n$previous").take(
                        500,
                    ),
                )
            changed = true
        }
        if (changed) {
            require(revision.toInt() < Int.MAX_VALUE) { "计划版本超出范围" }
            plan.put("revision", revision.toInt() + 1)
        }
    }

    private fun safePermissions(value: JSONObject) {
        value
            .put("access", "ask")
            .put("workspace", "")
            .put("terminalEnabled", false)
            .put("terminalLevel", "app")
            .put("terminalConfig", "")
            .put("creatorMode", false)
            .put("sandboxEnabled", false)
            .put("sandboxId", "")
            .put("sandboxIds", JSONArray())
        // Preserved history and drafts do not imply a new grant to device or external files.
        if (value.has("phone")) value.put("phone", false)
        if (value.has("files") && value.opt("files") is Boolean) value.put("files", false)
        if (value.has("phoneTools")) value.put("phoneTools", false)
        if (value.has("fileTools")) value.put("fileTools", false)
    }

    private fun agents(values: JSONArray) {
        val ids = HashSet<String>()
        for (i in 0 until values.length()) {
            val row = values.getJSONObject(i)
            require(row.string("id").isNotBlank() && ids.add(row.string("id"))) { "智能体 ID 重复" }
            row.string("sessionId")
            row.string("name")
            row.optionalString("status")
            if (row.optString("status") in active) row.put("status", "interrupted")
            messages(row.objects("messages", required = true))
        }
    }

    private fun messages(values: List<JSONObject>) {
        for (message in values) {
            val type = message.string("type")
            val text = message.string("text")
            message.strings("images")
            message.strings("files")
            if (type in setOf("stream_assistant", "stream_reasoning"))
                message.put("type", type.removePrefix("stream_"))
            if (type == "tool") {
                val tool = parse(text) as? JSONObject ?: error("工具消息格式无效")
                if (tool.optString("status") in active) {
                    tool.put("status", "interrupted")
                    message.put("text", tool.toString())
                }
            }
        }
    }

    private fun changes(values: JSONArray) {
        for (i in 0 until values.length()) {
            val row = values.getJSONObject(i)
            for (key in listOf("id", "taskId", "sessionId", "path", "kind")) row.string(key)
            require(row.get("binary") is Boolean) { "改动记录类型无效" }
            for (key in listOf("before", "after")) require(
                !row.has(key) || row.isNull(key) || row.get(key) is String,
            ) {
                "改动内容格式无效"
            }
        }
    }

    private fun attachments(root: File) {
        if (!root.exists()) return
        require(root.isDirectory && root.canonicalFile == root.absoluteFile) { "附件目录无效" }
        for (directory in root.listFiles() ?: error("无法读取附件目录")) {
            require(
                directory.isDirectory &&
                    idPattern.matches(directory.name) &&
                    directory.canonicalFile == directory.absoluteFile,
            ) {
                "附件 ID 无效"
            }
            val content = File(directory, "content")
            require(content.isFile && content.canonicalFile == content.absoluteFile) { "附件内容缺失" }
            val metadata = File(directory, "metadata.json")
            require(metadata.isFile) { "附件信息缺失" }
            rewrite(metadata) {
                val value = it as? JSONObject ?: error("附件信息格式无效")
                require(
                    value.string("id") == directory.name &&
                        idPattern.matches(value.string("sessionId")),
                ) {
                    "附件归属无效"
                }
                value.string("name")
                value.string("mime")
                val size = value.get("size")
                require(
                    size is Number &&
                        size.toLong() >= 0 &&
                        size.toDouble() == size.toLong().toDouble() &&
                        size.toLong() == content.length(),
                ) {
                    "附件大小与信息不匹配"
                }
            }
        }
    }

    private fun workspaces(staging: File) {
        val data = File(staging, "workplace")
        if (data.exists()) {
            for (group in data.listFiles() ?: error("无法读取工作区")) {
                require(group.isDirectory && group.name in setOf("projects", "sessions")) {
                    "工作区结构无效"
                }
                for (owner in group.listFiles() ?: error("无法读取工作区归属")) {
                    require(owner.isDirectory && idPattern.matches(owner.name)) { "工作区归属无效" }
                    for (area in owner.listFiles() ?: error("无法读取工作区文件")) {
                        require(area.isDirectory && area.name in setOf("workspace", "worktrees")) {
                            "工作区文件布局无效"
                        }
                        if (area.name == "worktrees") {
                            for (tree in area.listFiles() ?: error("无法读取隔离工作区")) {
                                require(tree.isDirectory && idPattern.matches(tree.name)) {
                                    "隔离工作区 ID 无效"
                                }
                            }
                        }
                    }
                }
            }
            // Contents remain opaque: package.json, source files and binaries are not app records.
            regularFiles(data)
        }
        val metadata = File(staging, "harness/workspaces")
        if (!metadata.exists()) return
        regularFiles(metadata)
        removeAtomicSidecars(metadata) { it.endsWith(".json") || it.endsWith(".merge-progress") }
        val objects = File(metadata, "objects")
        val hashes = HashSet<String>()
        if (objects.exists()) {
            require(objects.isDirectory) { "工作区对象目录无效" }
            for (blob in objects.listFiles() ?: error("无法读取工作区对象")) {
                require(blob.isFile && blob.name.matches(Regex("[a-f0-9]{64}"))) { "工作区对象名称无效" }
                require(blob.length() <= 256L * 1024 * 1024) { "工作区对象过大" }
                val digest = MessageDigest.getInstance("SHA-256")
                blob.inputStream().use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                require(actual == blob.name) { "工作区对象摘要不匹配" }
                hashes.add(blob.name)
            }
        }
        fun version(path: String, value: JSONObject) {
            relativePath(path)
            val hash = value.string("hash")
            require(hash in hashes) { "工作区快照引用了缺失对象" }
            for (key in listOf("link", "executable")) require(
                !value.has(key) || value.get(key) is Boolean,
            ) {
                "工作区对象类型无效"
            }
            if (value.optBoolean("link")) {
                val blob = File(objects, hash)
                require(blob.length() <= 4096) { "工作区链接目标过长" }
                val target =
                    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(blob.readBytes())).toString()
                require(
                    target.isNotEmpty() &&
                        !target.startsWith('/') &&
                        !target.contains('\\') &&
                        !target.contains(':') &&
                        !target.contains('\u0000'),
                ) {
                    "工作区外部链接不可恢复"
                }
                val components =
                    path
                        .substringBeforeLast('/', "")
                        .split('/')
                        .filter { it.isNotEmpty() }
                        .toMutableList()
                for (part in target.split('/')) {
                    if (part == "..") {
                        require(components.isNotEmpty()) { "工作区链接超出工作区" }
                        components.removeAt(components.lastIndex)
                    } else if (part.isNotEmpty() && part != ".") components.add(part)
                }
            }
        }
        fun versions(values: JSONObject) {
            val paths = values.keys().asSequence().toSet()
            require(paths.size <= 20000) { "工作区快照文件过多" }
            for (path in paths) {
                version(path, values.getJSONObject(path))
                var parent = path.substringBeforeLast('/', "")
                while (parent.isNotEmpty()) {
                    require(parent !in paths) { "工作区快照父子路径冲突" }
                    parent = parent.substringBeforeLast('/', "")
                }
            }
        }
        for (group in metadata.listFiles() ?: error("无法读取工作区元数据")) {
            require(
                group.isDirectory &&
                    group.name in setOf("objects", "migrations", "project", "session"),
            ) {
                "工作区元数据范围无效"
            }
            if (group.name == "objects") continue
            if (group.name == "migrations") {
                for (file in group.listFiles() ?: error("无法读取工作区迁移记录")) {
                    require(
                        file.isFile &&
                            file.extension == "json" &&
                            idPattern.matches(file.nameWithoutExtension),
                    ) {
                        "工作区迁移记录路径无效"
                    }
                    rewrite(file) {
                        val value = it as? JSONObject ?: error("工作区迁移记录无效")
                        require(value.string("sessionId") == file.nameWithoutExtension) {
                            "工作区迁移归属不一致"
                        }
                        val scope = value.string("scope").split(':')
                        require(
                            scope.size == 2 &&
                                scope[0] in setOf("project", "session") &&
                                idPattern.matches(scope[1]),
                        ) {
                            "工作区迁移目标无效"
                        }
                    }
                }
                continue
            }
            for (owner in group.listFiles() ?: error("无法读取工作区元数据归属")) {
                require(owner.isDirectory && idPattern.matches(owner.name)) { "工作区元数据归属无效" }
                for (folder in owner.listFiles() ?: error("无法读取工作区任务目录")) {
                    require(folder.isDirectory && folder.name == "tasks") { "工作区任务目录无效" }
                    for (file in folder.listFiles() ?: error("无法读取工作区任务")) {
                        require(file.isFile) { "工作区任务记录无效" }
                        if (file.name.endsWith(".merge-progress")) {
                            require(idPattern.matches(file.name.removeSuffix(".merge-progress"))) {
                                "工作区合并进度路径无效"
                            }
                            deleteStaged(file)
                            continue
                        }
                        require(
                            file.extension == "json" &&
                                idPattern.matches(file.nameWithoutExtension),
                        ) {
                            "工作区任务路径无效"
                        }
                        rewrite(file) {
                            val value = it as? JSONObject ?: error("工作区任务格式无效")
                            require(
                                value.string("scope") == "${group.name}:${owner.name}" &&
                                    value.string("taskId") == file.nameWithoutExtension,
                            ) {
                                "工作区任务归属不一致"
                            }
                            if (value.has("parentTaskId"))
                                require(idPattern.matches(value.string("parentTaskId"))) {
                                    "工作区父任务无效"
                                }
                            versions(value.getJSONObject("base"))
                            if (value.has("head")) versions(value.getJSONObject("head"))
                            for (change in value.objects("changes")) {
                                val path = change.string("path")
                                relativePath(path)
                                for (key in listOf("before", "after")) {
                                    if (change.has(key) && !change.isNull(key))
                                        version(path, change.getJSONObject(key))
                                }
                            }
                            val state = value.string("state")
                            require(
                                state in
                                    setOf(
                                        "creating",
                                        "active",
                                        "ready",
                                        "conflicted",
                                        "merging",
                                        "merged",
                                        "discarded",
                                        "interrupted",
                                    ),
                            ) {
                                "工作区任务状态无效"
                            }
                            if (
                                state in
                                    setOf("creating", "active", "ready", "conflicted", "merging")
                            )
                                value.put("state", "interrupted")
                            for (key in listOf("mergeId", "next", "changes")) value.remove(key)
                        }
                    }
                }
            }
        }
    }

    private fun relativePath(path: String) {
        require(
            path.isNotEmpty() &&
                path.length <= 1024 &&
                !path.startsWith('/') &&
                !path.contains('\\') &&
                !path.contains('\u0000') &&
                !path.contains(':') &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." },
        ) {
            "工作区相对路径无效"
        }
    }

    private fun regularFiles(root: File): List<File> {
        require(root.isDirectory && root.canonicalFile == root.absoluteFile) { "工作区目录无效" }
        return root
            .walkTopDown()
            .onEnter {
                require(it.canonicalFile == it.absoluteFile) { "工作区目录不可含链接" }
                true
            }
            .filter { !it.isDirectory }
            .onEach {
                require(it.isFile && it.canonicalFile == it.absoluteFile) { "工作区文件不可含链接或设备" }
            }
            .toList()
    }

    private fun removeAtomicSidecars(root: File, isRecord: (String) -> Boolean) {
        if (!root.exists()) return
        for (file in regularFiles(root)) {
            val suffix = listOf(".bak", ".new").firstOrNull { file.name.endsWith(it) } ?: continue
            val baseName = file.name.removeSuffix(suffix)
            if (!isRecord(baseName)) continue
            require(File(file.parentFile, baseName).isFile) { "备份只包含未提交记录，请重新创建备份" }
            deleteStaged(file)
        }
    }

    private fun deleteStaged(file: File) {
        require(file.canonicalFile == file.absoluteFile) { "备份暂存文件不可含链接" }
        fun hash(): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest()
        }
        val before = hash()
        check(before.contentEquals(hash())) { "备份暂存文件已变化" }
        check(file.delete()) { "无法移除历史事务临时文件" }
    }

    private fun jsonFiles(root: File, validate: (Any) -> Unit) {
        if (!root.exists()) return
        require(root.isDirectory) { "结构化备份目录无效" }
        root
            .walkTopDown()
            .onEnter {
                require(it.canonicalFile == it.absoluteFile) { "备份目录不可含链接" }
                true
            }
            .filter { it.isFile && it.extension == "json" }
            .forEach { rewrite(it, validate) }
    }

    private fun rewrite(file: File, validate: (Any) -> Unit) {
        require(
            file.isFile &&
                file.canonicalFile == file.absoluteFile &&
                file.length() <= MAX_JSON_BYTES,
        ) {
            "结构化备份文件无效或过大"
        }
        val original = file.readBytes()
        require(original.size <= MAX_JSON_BYTES) { "结构化备份文件过大" }
        val value = parse(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(original)).toString())
        validate(value)
        val encoded = value.toString().toByteArray(Charsets.UTF_8)
        if (original.contentEquals(encoded)) return
        // All mutation is confined to extraction staging and is guarded by the full source digest.
        val sha = MessageDigest.getInstance("SHA-256")
        check(sha.digest(original).contentEquals(sha.digest(file.readBytes()))) { "备份暂存文件已变化" }
        file.writeBytes(encoded)
    }

    private fun parse(text: String): Any {
        val parser = JSONTokener(text)
        val value = parser.nextValue()
        require((value is JSONObject || value is JSONArray) && parser.nextClean() == 0.toChar()) {
            "结构化备份文件格式无效"
        }
        return value
    }

    private fun JSONObject.string(key: String): String =
        (get(key) as? String) ?: error("备份字段必须为文本：$key")

    private fun JSONObject.optionalString(key: String) {
        if (has(key)) string(key)
    }

    private fun JSONObject.objects(key: String, required: Boolean = false): List<JSONObject> {
        if (!has(key)) {
            require(!required) { "备份缺少字段：$key" }
            return emptyList()
        }
        val values = getJSONArray(key)
        return (0 until values.length()).map { values.getJSONObject(it) }
    }

    private fun JSONObject.strings(key: String) {
        if (!has(key)) return
        val values = getJSONArray(key)
        for (i in 0 until values.length()) require(values.get(i) is String) { "附件或步骤列表格式无效" }
    }
}
