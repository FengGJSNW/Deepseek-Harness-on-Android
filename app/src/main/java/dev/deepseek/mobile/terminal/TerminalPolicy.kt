package dev.deepseek.mobile.terminal

import org.json.JSONArray
import org.json.JSONObject

data class PathUse(val path: String, val permissions: String)

/** The policy engine makes no claim to replace the kernel sandbox for arbitrary programs. */
class TerminalPolicy(text: String) {
    val json = JSONObject(text)
    val timeoutSeconds = json.getInt("timeout_seconds").also { require(it in 1..300) }
    val outputBytes = json.getInt("output_bytes").also { require(it in 1024..262144) }
    private val commands = json.getJSONArray("commands")
    private val paths = json.getJSONArray("paths")
    val hasPathRules: Boolean
        get() = paths.length() > 0

    private val argumentRules = json.getJSONArray("arguments")
    private val network = json.getString("network").also { require(it in effects) }

    init {
        require(text.length <= 65536) { "命令策略最多 64KB" }
        fun keys(value: JSONObject, allowed: Set<String>) {
            require(value.keys().asSequence().all { it in allowed }) { "策略包含未知字段" }
        }
        keys(
            json,
            setOf(
                "version",
                "timeout_seconds",
                "output_bytes",
                "network",
                "commands",
                "paths",
                "arguments",
            ),
        )
        require(json.getInt("version") == 1) { "仅支持命令策略 version=1" }
        require(commands.length() + paths.length() + argumentRules.length() <= 512) { "最多 512 条规则" }
        for (i in 0 until commands.length()) commands.getJSONObject(i).let {
            keys(it, setOf("name", "effect", "reason"))
            require(it.getString("effect") in effects)
            require(it.getString("name").matches(Regex("[a-zA-Z0-9_.+-]+")))
        }
        for (i in 0 until paths.length()) paths.getJSONObject(i).let {
            keys(it, setOf("path", "effect", "permissions", "recursive", "reason"))
            require(it.getString("effect") in effects)
            require(
                it.getString("permissions").isNotEmpty() &&
                    it.getString("permissions").all { c -> c in "rwx" },
            )
            require(
                it.getString("path").startsWith('/') ||
                    it.getString("path").startsWith("\${workspace}"),
            )
        }
        for (i in 0 until argumentRules.length()) argumentRules.getJSONObject(i).let {
            keys(it, setOf("command", "equals", "contains", "effect", "reason"))
            require(it.getString("effect") in effects)
            require(it.has("equals") || it.has("contains"))
        }
    }

    fun inspect(
        command: String,
        cwd: String,
        workspace: String,
        canonicalize: (String) -> String = { it },
    ): Inspection = inspectAtDepth(command, cwd, workspace, 0, canonicalize)

    /**
     * Rich programs are allowed only inside the real VM and without fine-grained path policy. A
     * path restriction falls back to the strict modeled grammar rather than claiming to inspect
     * arbitrary Python, dynamic shell scripts or native binaries.
     */
    fun inspectSandbox(command: String, cwd: String, workspace: String): Inspection =
        inspectSandboxDepth(command, cwd, workspace, 0)

    private fun inspectSandboxDepth(
        command: String,
        cwd: String,
        workspace: String,
        depth: Int,
    ): Inspection {
        if (depth >= 4) return Inspection(RuleDecision.DENY, listOf("嵌套命令超过审查深度"), null)
        if (paths.length() > 0) return inspect(command, cwd, workspace)
        val parsed = runCatching { CommandParser.parse(command) }
        if (parsed.exceptionOrNull() is AssignmentWithoutCommand)
            return Inspection(RuleDecision.DENY, listOf("环境赋值必须附属于具体命令，不能改变后续命令的环境"), null)
        val plan = parsed.getOrNull()
        if (plan == null && Regex("(?m)(?:^|[;|&])\\s*[A-Za-z_][A-Za-z0-9_]*=").containsMatchIn(command))
            return Inspection(RuleDecision.DENY,
                listOf("带环境赋值的复杂脚本无法安全重建，请拆成字面命令"), null)
        val hasHardRules =
            network == "deny" ||
                (0 until commands.length()).any {
                    commands.getJSONObject(it).getString("effect") == "deny"
                } ||
                (0 until argumentRules.length()).any {
                    argumentRules.getJSONObject(it).getString("effect") == "deny"
                }
        val hasSensitiveRules =
            network == "sensitive" ||
                (0 until commands.length()).any {
                    commands.getJSONObject(it).getString("effect") == "sensitive"
                } ||
                (0 until argumentRules.length()).any {
                    argumentRules.getJSONObject(it).getString("effect") == "sensitive"
                }
        if (plan == null)
            return Inspection(
                when {
                    hasHardRules -> RuleDecision.DENY
                    hasSensitiveRules -> RuleDecision.SENSITIVE
                    else -> RuleDecision.ALLOW
                },
                listOf(when {
                    hasHardRules -> "存在禁止规则，无法完整审查的脚本必须拆分为字面命令"
                    hasSensitiveRules -> "存在敏感规则，无法完整审查的脚本需要人工确认"
                    else -> "复杂脚本交由独立审查，不推断其文件行为"
                }),
                null,
            )
        var decision = RuleDecision.ALLOW
        var requiresHuman = false
        val reasons = mutableListOf<String>()
        fun hit(effect: String, reason: String) {
            val next =
                when (effect) {
                    "deny" -> RuleDecision.DENY
                    "sensitive" -> RuleDecision.SENSITIVE
                    else -> RuleDecision.ALLOW
                }
            if (next.ordinal > decision.ordinal) decision = next
            if (next != RuleDecision.ALLOW) reasons += reason
        }
        // Each state is a possible cwd and the previous command's success status.
        var states = setOf(normalizePath(cwd, workspace) to true)
        for ((index, simple) in plan.commands.withIndex()) {
            val name = simple.argv.first().substringAfterLast('/')
            if (simple.assignments.isNotEmpty()) {
                if (hasHardRules || hasSensitiveRules)
                    hit("deny", "存在精细命令或网络规则，环境赋值可能改变命令行为，请移除前缀或使用逐项工具")
                if (simple.assignments.any { unsafeEnvironmentName(it.name) })
                    hit("deny", "此环境变量可能改变程序查找、加载或执行行为")
                if (name in setOf("export", "readonly", "set", "unset", "eval", "exec", ".", "source", "alias", "trap", "command", "builtin", "env"))
                    hit("deny", "环境赋值不能用于可能影响后续语句或转发执行的 shell 命令")
            }
            val previous = plan.commands.getOrNull(index - 1)
            fun executes(success: Boolean) =
                when (previous?.connector) {
                    "&&" -> success
                    "||" -> !success
                    else -> true
                }
            val executing = states.filter { executes(it.second) }
            val possibleCwds = executing.map { it.first }.toSet()
            if (
                name == "curl" &&
                    actualOptions(
                            simple.argv.drop(1),
                            setOf(
                                "-o",
                                "--output",
                                "-T",
                                "--upload-file",
                                "-d",
                                "--data",
                                "--data-binary",
                            ),
                        )
                        .any {
                            it == "-k" || it == "--insecure"
                        }
            )
                hit("sensitive", "下载时关闭了 HTTPS 证书核验")
            if (unverifiedPackageInstall(name, simple.argv.drop(1))) {
                requiresHuman = true
                hit("sensitive", "安装时跳过包签名或 HTTPS 证书核验，需要人工确认")
            }
            if (
                name in setOf("sh", "bash") &&
                    simple.argv.drop(1).all { it == "-s" } &&
                    previous?.connector == "|" &&
                    previous.argv.first().substringAfterLast('/') in setOf("curl", "wget")
            ) {
                requiresHuman = true
                hit("sensitive", "联网响应直接交给 shell 执行，需要确认代码来源")
            }
            if (
                name == "rm" &&
                    simple.argv.drop(1).any { target ->
                        possibleCwds.any { directory ->
                            normalizePath(target, directory) in
                                setOf("/", "/bin", "/etc", "/usr", "/var")
                        }
                    }
            )
                hit("deny", "拒绝删除 Sandbox 根目录或系统目录")
            if (name == "curl") {
                for (source in curlFileSources(simple.argv.drop(1))) for (directory in
                    possibleCwds) {
                    val path = normalizePath(source, directory)
                    val basename = path.substringAfterLast('/')
                    val privateKey =
                        path.contains("/.ssh/") &&
                            basename.startsWith("id_") &&
                            !basename.endsWith(".pub")
                    val credentials =
                        path.endsWith("/.env") ||
                            path.endsWith("/.aws/credentials") ||
                            path.endsWith("/.config/gcloud/application_default_credentials.json")
                    if (privateKey || credentials) {
                        requiresHuman = true
                        hit("sensitive", "联网请求可能发送私钥或凭据文件，需要人工确认")
                    }
                }
            }
            if (name == "rm" && simple.argv.drop(1).any {
                    it == "--recursive" || (it.startsWith("-") && !it.startsWith("--") &&
                        (it.contains('r') || it.contains('R')))
                } && simple.argv.drop(1).filterNot { it.startsWith('-') }.any { target ->
                    possibleCwds.any { directory -> within(workspace, normalizePath(target, directory)) }
                }) {
                requiresHuman = true
                hit("sensitive", "递归删除工作区或其上级目录需要人工确认")
            }
            if (name in known && runCatching {
                    possibleCwds.any { directory ->
                        pathUses(simple, directory).any {
                            sensitiveCommandPath(it, simple, directory)
                        }
                    }
                }.getOrDefault(false)) {
                requiresHuman = true
                hit("sensitive", "涉及项目敏感文件或用户隐私，需要人工确认")
            }
            for (i in 0 until commands.length()) {
                val rule = commands.getJSONObject(i)
                if (rule.getString("name") == name)
                    hit(rule.getString("effect"), rule.optString("reason", "命中命令规则"))
            }
            for (i in 0 until argumentRules.length()) {
                val rule = argumentRules.getJSONObject(i)
                if (
                    rule.optString("command", name) == name &&
                        simple.argv.drop(1).any {
                            (rule.has("equals") && it == rule.getString("equals")) ||
                                (rule.has("contains") && it.contains(rule.getString("contains")))
                        }
                )
                    hit(rule.getString("effect"), rule.optString("reason", "命中参数规则"))
            }
            if (name in networkCommands) hit(network, "命中联网规则")
            if (hasHardRules && simple.argv.first().contains('/')) hit("deny", "存在禁止规则，无法信任指定路径的程序")
            if (
                name in setOf("sh", "bash", "su") &&
                    simple.argv.size >= 3 &&
                    simple.argv[1] in setOf("-c", "-lc")
            ) {
                for (directory in possibleCwds) {
                    val nested =
                        inspectSandboxDepth(simple.argv[2], directory, workspace, depth + 1)
                    if (nested.decision.ordinal > decision.ordinal) decision = nested.decision
                    reasons += nested.reasons
                    requiresHuman = requiresHuman || nested.requiresHuman
                }
            } else if (
                hasHardRules &&
                    (name !in known || simple.argv.first().contains('/') || !validOptions(simple))
            ) {
                hit("deny", "存在禁止规则，未建模的程序或参数无法保证不会间接调用被禁止的命令")
            }
            val nextStates = states.filterNot { executes(it.second) }.toMutableSet()
            val pipeline = previous?.connector == "|" || simple.connector == "|"
            for ((directory) in executing) {
                if (name == "cd" && simple.argv.size == 2 && !pipeline) {
                    nextStates.add(normalizePath(simple.argv[1], directory) to true)
                    nextStates.add(directory to false)
                } else {
                    nextStates.add(directory to true)
                    nextStates.add(directory to false)
                }
            }
            if (nextStates.size > 128)
                return Inspection(RuleDecision.DENY, listOf("目录分支过多，无法审查相对路径"), null)
            states = nextStates
        }
        return Inspection(decision, reasons.distinct(), plan, requiresHuman)
    }

    private fun inspectAtDepth(
        command: String,
        cwd: String,
        workspace: String,
        depth: Int,
        canonicalize: (String) -> String,
    ): Inspection {
        if (depth > 3) return Inspection(RuleDecision.DENY, listOf("解释器嵌套超过3层，请拆分命令"), null)
        val reasons = mutableListOf<String>()
        var decision = RuleDecision.ALLOW
        var requiresHuman = false
        fun hit(effect: String, reason: String) {
            val next =
                when (effect) {
                    "deny" -> RuleDecision.DENY
                    "sensitive" -> RuleDecision.SENSITIVE
                    else -> RuleDecision.ALLOW
                }
            if (next.ordinal > decision.ordinal) decision = next
            if (next != RuleDecision.ALLOW) reasons.add(reason)
        }
        val plan =
            try {
                CommandParser.parse(command)
            } catch (e: Exception) {
                return Inspection(RuleDecision.DENY, listOf(e.message ?: "命令无法解析"), null)
            }
        var current = normalizePath(cwd, workspace)
        for (c in plan.commands) {
            val name = c.argv.first()
            if (c.assignments.isNotEmpty())
                hit("deny", "此受限终端不支持命令前置环境赋值；请使用 Sandbox 执行")
            if (name in setOf("sh", "su") && c.argv.size == 3 && c.argv[1] == "-c") {
                val nested = inspectAtDepth(c.argv[2], current, workspace, depth + 1, canonicalize)
                if (nested.decision.ordinal > decision.ordinal) decision = nested.decision
                reasons.addAll(nested.reasons.map { "$name -c：$it" })
                requiresHuman = requiresHuman || nested.requiresHuman
            }
            if (name == "ssh-keygen" && "-t" in c.argv) hit("sensitive", "生成 SSH 私钥，需确认目标文件和用户意图")
            if (!validOptions(c)) hit("deny", "$name 包含未建模的选项或参数；请使用明确的基础文件命令")
            // Only the system binaries below have reviewed, known argument semantics.
            // Never let a workspace executable shadow a trusted command name.
            if (name !in known || name.contains('/')) hit("deny", "未建模的命令 $name：审查模式不能确认其文件或执行行为")
            for (i in 0 until commands.length()) commands.getJSONObject(i).let {
                if (it.getString("name") == name)
                    hit(it.getString("effect"), "命令 $name：${it.optString("reason", "命中命令规则")}")
            }
            for (i in 0 until argumentRules.length()) argumentRules.getJSONObject(i).let { rule ->
                if (
                    rule.optString("command", name) == name &&
                        c.argv.drop(1).any {
                            (rule.has("equals") && it == rule.getString("equals")) ||
                                (rule.has("contains") && it.contains(rule.getString("contains")))
                        }
                )
                    hit(rule.getString("effect"), "$name 参数：${rule.optString("reason", "命中参数规则")}")
            }
            if (name in networkCommands) hit(network, "命中联网命令 $name")
            // These options execute programs, load plugins, traverse arbitrary paths or write
            // outside named targets.
            if (
                (name == "find" &&
                    c.argv.any {
                        it.startsWith("-exec") ||
                            it in listOf("-delete", "-ok", "-fprint", "-fprintf")
                    }) ||
                    (name == "sort" &&
                        c.argv.any {
                            it == "-o" || it.startsWith("--output") || it.startsWith("--compress")
                        }) ||
                    (name == "date" &&
                        c.argv.any { it.startsWith("-s") || it.startsWith("--set") }) ||
                    (name == "curl" &&
                        c.argv.any { it != "--" && it.startsWith('-') && it !in curlFlags }) ||
                    (name in listOf("grep", "ls", "cp", "mv", "rm", "chmod") &&
                        c.argv.any { it.startsWith("--") && it !in longFlags }) ||
                    (name == "chmod" &&
                        c.argv.any { it in listOf("--reference", "--preserve-root") })
            ) {
                hit("deny", "$name 包含尚未建模的参数，请拆分为明确的文件命令")
            }
            if (name == "rm" && c.argv.drop(1).any {
                    it == "--recursive" || (it.startsWith("-") && !it.startsWith("--") &&
                        (it.contains('r') || it.contains('R')))
                } && c.argv.drop(1).filterNot { it.startsWith('-') }.any {
                    within(workspace, normalizePath(it, current))
                }) {
                requiresHuman = true
                hit("sensitive", "递归删除工作区或其上级目录需要人工确认")
            }
            val uses =
                try {
                    pathUses(c, current)
                        .flatMap { use -> listOf(use, use.copy(path = canonicalize(use.path))) }
                        .distinct()
                } catch (error: Exception) {
                    hit("deny", error.message ?: "无法解析嵌套命令路径")
                    emptyList()
                }
            for (use in uses) {
                if (sensitiveCommandPath(use, c, current)) {
                    requiresHuman = true
                    hit("sensitive", "涉及项目敏感文件或用户隐私，需要人工确认")
                }
                for (i in 0 until paths.length()) paths.getJSONObject(i).let {
                    val configured = it.getString("path").replace("\${workspace}", workspace)
                    val parent = canonicalize(normalizePath(configured, workspace))
                    if (
                        (if (it.optBoolean("recursive", true))
                            within(use.path, parent) ||
                                (use.permissions.contains('w') && within(parent, use.path))
                        else use.path == parent) &&
                            use.permissions.any { p -> p in it.getString("permissions") }
                    ) {
                        hit(
                            it.getString("effect"),
                            "${use.permissions} ${use.path}：${it.optString("reason", "命中路径规则")}",
                        )
                    }
                }
            }
            if (name == "cd") {
                if (plan.commands.size != 1)
                    hit("deny", "审查模式请用 terminal_exec 的 cwd 指定目录，避免复合命令中 cd 的条件分支导致路径歧义")
                current = normalizePath(c.argv.getOrElse(1) { workspace }, current)
            }
        }
        return Inspection(decision, reasons.distinct(), plan, requiresHuman)
    }

    private fun unsafeEnvironmentName(name: String): Boolean =
        name in setOf(
            "PATH", "HOME", "IFS", "ENV", "BASH_ENV", "CDPATH", "SHELLOPTS", "BASHOPTS",
            "GLOBIGNORE", "PROMPT_COMMAND", "PYTHONPATH", "PYTHONHOME", "NODE_PATH",
            "NODE_OPTIONS", "RUBYOPT", "RUBYLIB", "PERL5OPT", "PERL5LIB", "JAVA_TOOL_OPTIONS",
            "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "GIT_EXEC_PATH", "GIT_CONFIG", "SSH_AUTH_SOCK",
        ) || name.startsWith("LD_") || name.startsWith("DYLD_") ||
            name.startsWith("BASH_FUNC_") || name.startsWith("GIT_CONFIG_")

    private fun sensitiveCommandPath(use: PathUse, command: SimpleCommand, cwd: String): Boolean {
        if (use.path == cwd && use.permissions == "rx") return false
        if (command.argv.first() == "cd" && command.redirects.none {
                normalizePath(it.path, cwd) == use.path
            }) return false
        return sensitivePath(use)
    }

    private fun sensitivePath(use: PathUse): Boolean {
        if (use.permissions.none { it == 'r' || it == 'w' }) return false
        val path = use.path.lowercase()
        val name = path.substringAfterLast('/')
        return name == ".env" || name.startsWith(".env.") ||
            name in setOf("agents.md", "claude.md", "credentials", "id_rsa", "id_ed25519",
                ".npmrc", ".pypirc", ".netrc", ".git-credentials", "application_default_credentials.json") ||
            name.endsWith(".pem") || name.endsWith(".p12") || name.endsWith(".keystore") ||
            path.endsWith("/.ssh") || path.contains("/.ssh/") ||
            path.endsWith("/.aws") || path.contains("/.aws/") ||
            path.endsWith("/.git") || path.endsWith("/.git/config") ||
            ('w' in use.permissions && (path.contains("/.git/hooks/") || path.contains("/.github/workflows/"))) ||
            path.startsWith("/sdcard/") ||
            path.startsWith("/storage/")
    }

    /**
     * Path-only inspection for native shared-memory operations; never pretend to run a shell
     * command.
     */
    fun inspectPaths(uses: List<PathUse>, workspace: String): Inspection {
        var decision = RuleDecision.ALLOW
        var requiresHuman = false
        val reasons = mutableListOf<String>()
        for (use in uses) {
            val target = normalizePath(use.path, workspace)
            if (sensitivePath(use.copy(path = target))) {
                requiresHuman = true
                if (decision == RuleDecision.ALLOW) decision = RuleDecision.SENSITIVE
                reasons.add("涉及项目敏感文件或用户隐私，需要人工确认")
            }
            for (i in 0 until paths.length()) {
                val rule = paths.getJSONObject(i)
                val parent = normalizePath(
                    rule.getString("path").replace("\${workspace}", workspace), workspace,
                )
                val matches = if (rule.optBoolean("recursive", true)) within(target, parent)
                    else target == parent
                if (matches && use.permissions.any { it in rule.getString("permissions") }) {
                    val effect = when (rule.getString("effect")) {
                        "deny" -> RuleDecision.DENY
                        "sensitive" -> RuleDecision.SENSITIVE
                        else -> RuleDecision.ALLOW
                    }
                    if (effect.ordinal > decision.ordinal) decision = effect
                    if (effect != RuleDecision.ALLOW)
                        reasons.add(rule.optString("reason", "命中路径规则"))
                }
            }
        }
        return Inspection(decision, reasons.distinct(), null, requiresHuman)
    }

    data class SimilarPreview(val key: String, val lines: Int, val path: String)

    /** Both supported backends enforce the same regular-file and bounded-preview constraints. */
    fun similarPreview(
        scope: String,
        snapshot: TerminalSnapshot,
        cwd: String,
        workspace: String,
        plan: CommandPlan?,
    ): SimilarPreview? {
        if (snapshot.level !in setOf("isolated", "sandbox")) return null
        val command = plan?.commands?.singleOrNull() ?: return null
        if (command.argv.size != 4 || command.argv[0] != "head" ||
            command.argv[1] != "-n" || command.redirects.isNotEmpty() ||
            command.assignments.isNotEmpty()) return null
        val lines = command.argv[2].toIntOrNull()?.takeIf { it in 1..100 } ?: return null
        val path = normalizePath(command.argv[3], cwd)
        if (!within(path, workspace) || path.substringAfterLast('/') !in setOf("AGENTS.md", "CLAUDE.md"))
            return null
        return SimilarPreview(sha256("preview-v1\n$scope\n${snapshot.digest}\n$cwd\n$path"), lines, path)
    }

    companion object {
        private val effects = setOf("allow", "sensitive", "deny")
        val known =
            setOf(
                "pwd",
                "cd",
                "ls",
                "cat",
                "echo",
                "printf",
                "mkdir",
                "touch",
                "cp",
                "mv",
                "rm",
                "head",
                "tail",
                "wc",
                "grep",
                "sort",
                "uniq",
                "cut",
                "tr",
                "date",
                "id",
                "uname",
                "df",
                "du",
                "stat",
                "chmod",
                "find",
                "true",
                "false",
                "sleep",
                "curl",
                "sh",
                "su",
                "which",
                "command",
                "ssh-keygen",
            )
        private val networkCommands = setOf("curl")
        private val curlFlags =
            setOf(
                "-I",
                "--head",
                "-s",
                "--silent",
                "-S",
                "--show-error",
                "--fail",
                "-f",
                "--http1.1",
                "--https-only",
            )
        private val longFlags =
            setOf(
                "--",
                "--recursive",
                "--force",
                "--verbose",
                "--parents",
                "--directory",
                "--all",
                "--human-readable",
                "--no-preserve-root",
            )
        private val shortFlags =
            mapOf(
                "ls" to "alhRrdtS1",
                "cat" to "nbsETv",
                "mkdir" to "pv",
                "touch" to "c",
                "rm" to "rfRvi",
                "cp" to "rfRvip",
                "mv" to "fiv",
                "chmod" to "Rv",
                "head" to "n",
                "tail" to "n",
                "wc" to "lwcmL",
                "grep" to "FinvcrRhH",
                "sort" to "rnuf",
                "uniq" to "cdu",
                "du" to "sah",
                "df" to "h",
                "stat" to "",
                "find" to "",
                "cd" to "",
                "echo" to "n",
                "printf" to "",
                "date" to "",
                "pwd" to "",
                "id" to "ugGnrz",
                "uname" to "asmnrpv",
                "true" to "",
                "false" to "",
                "sleep" to "",
            )

        // Skip option values so a filename or repository is not treated as a flag.
        private fun actualOptions(args: List<String>, takesValue: Set<String>): List<String> {
            val result = mutableListOf<String>()
            var index = 0
            while (index < args.size) {
                val arg = args[index++]
                if (arg == "--") break
                result.add(arg)
                if (arg in takesValue && index < args.size) index++
            }
            return result
        }

        private fun unverifiedPackageInstall(name: String, args: List<String>): Boolean {
            if (name == "apk") {
                val options =
                    actualOptions(
                        args,
                        setOf(
                            "-X",
                            "--repository",
                            "--root",
                            "--keys-dir",
                            "--arch",
                            "--cache-dir",
                        ),
                    )
                return "add" in options && "--allow-untrusted" in options
            }
            val pipArgs =
                when {
                    name == "pip" || name == "pip3" -> args
                    name in setOf("python", "python3") &&
                        args.size >= 2 &&
                        args[0] == "-m" &&
                        args[1] == "pip" -> args.drop(2)
                    else -> return false
                }
            val options =
                actualOptions(
                    pipArgs,
                    setOf(
                        "-t",
                        "--target",
                        "-r",
                        "--requirement",
                        "-i",
                        "--index-url",
                        "--extra-index-url",
                        "--prefix",
                        "--root",
                    ),
                )
            return "install" in options &&
                options.any {
                    it == "--trusted-host" || it.startsWith("--trusted-host=")
                }
        }

        private fun curlFileSources(args: List<String>): List<String> {
            val sources = mutableListOf<String>()
            var index = 0
            while (index < args.size) {
                val arg = args[index++]
                if (arg == "--") break
                val upload = arg == "-T" || arg == "--upload-file"
                val data = arg in setOf("-d", "--data", "--data-binary", "--data-ascii")
                val value =
                    when {
                        upload || data -> args.getOrNull(index++)
                        arg.startsWith("--upload-file=") -> arg.substringAfter('=')
                        arg.startsWith("-T") && arg.length > 2 -> arg.substring(2)
                        arg.startsWith("--data=") ||
                            arg.startsWith("--data-binary=") ||
                            arg.startsWith("--data-ascii=") -> arg.substringAfter('=')
                        arg.startsWith("-d") && arg.length > 2 -> arg.substring(2)
                        else -> null
                    } ?: continue
                val isUpload =
                    upload ||
                        arg.startsWith("--upload-file=") ||
                        (arg.startsWith("-T") && arg.length > 2)
                if (isUpload && value != "-") sources.add(value)
                else if (!isUpload && value.startsWith('@') && value != "@-")
                    sources.add(value.drop(1))
            }
            return sources
        }

        private fun validOptions(c: SimpleCommand): Boolean {
            val name = c.argv[0]
            val args = c.argv.drop(1)
            if (name in setOf("sh", "su")) return args.size == 2 && args[0] == "-c"
            if (name == "command")
                return args.size == 2 &&
                    args[0] == "-v" &&
                    args[1].matches(Regex("[A-Za-z0-9_.+-]+"))
            if (name == "which")
                return args.isNotEmpty() && args.all { it.matches(Regex("[A-Za-z0-9_.+-]+")) }
            if (name == "ssh-keygen") return validKeygen(args)
            if (name == "curl")
                return args.filterNot { it.startsWith('-') }.all { it.startsWith("https://") } &&
                    args.filter { it.startsWith('-') }.all { it in curlFlags }
            if (name == "find" || name == "cut" || name == "tr") return false
            if (name == "date" && args.any { !it.startsWith('+') }) return false
            var literal = false
            for ((index, arg) in args.withIndex()) {
                if (literal) continue
                if (arg == "--") {
                    literal = true
                    continue
                }
                if (arg.startsWith("--")) {
                    if (arg !in longFlags) return false
                } else if (arg.startsWith('-') && arg != "-") {
                    if (arg.drop(1).any { it !in shortFlags.getOrElse(name) { "" } }) return false
                    if (
                        name in setOf("head", "tail") &&
                            (arg != "-n" || args.getOrNull(index + 1)?.toIntOrNull() == null)
                    )
                        return false
                }
            }
            return true
        }

        private fun validKeygen(args: List<String>): Boolean {
            val values = mutableMapOf<String, String>()
            var index = 0
            while (index < args.size) {
                val key = args[index++]
                if (key in setOf("-q", "-y", "-l")) {
                    if (values.put(key, "") != null) return false
                    continue
                }
                if (
                    key !in setOf("-t", "-f", "-N", "-C") ||
                        index >= args.size ||
                        values.containsKey(key)
                )
                    return false
                values[key] = args[index++]
            }
            if (values["-f"].isNullOrBlank()) return false
            return if (values["-t"] == "ed25519")
                values.containsKey("-N") && "-y" !in values && "-l" !in values
            else
                values.keys.all { it in setOf("-f", "-y", "-l") } &&
                    (values.containsKey("-y") xor values.containsKey("-l"))
        }

        fun pathUses(c: SimpleCommand, cwd: String): List<PathUse> = pathUses(c, cwd, 0)

        private fun pathUses(c: SimpleCommand, cwd: String, depth: Int): List<PathUse> {
            require(depth <= 3) { "解释器嵌套超过3层" }
            val name = c.argv[0]
            var literal = false
            val args =
                c.argv.drop(1).filter { arg ->
                    if (literal) true
                    else if (arg == "--") {
                        literal = true
                        false
                    } else !arg.startsWith('-')
                }
            fun use(path: String, p: String) = PathUse(normalizePath(path, cwd), p)
            val result = mutableListOf<PathUse>()
            if (name !in setOf("cd", "echo", "printf", "pwd", "true", "false", "command"))
                result.add(PathUse("/system/bin/$name", "x"))
            result.add(use(cwd, "rx"))
            when (name) {
                "sh",
                "su" ->
                    if (c.argv.size == 3 && c.argv[1] == "-c") {
                        CommandParser.parse(c.argv[2]).commands.forEach {
                            result.addAll(pathUses(it, cwd, depth + 1))
                        }
                    }
                "ssh-keygen" ->
                    c.argv
                        .indexOf("-f")
                        .takeIf { it >= 0 }
                        ?.let { index ->
                            val path = c.argv.getOrNull(index + 1) ?: return@let
                            val generating = "-t" in c.argv
                            result.add(use(path, if (generating) "w" else "r"))
                            if (generating) result.add(use("$path.pub", "w"))
                        }
                "which",
                "command" -> Unit
                "echo",
                "printf",
                "pwd",
                "id",
                "uname",
                "true",
                "false",
                "sleep",
                "curl",
                "date" -> Unit
                "cp" -> {
                    args.dropLast(1).forEach { result.add(use(it, "r")) }
                    args.lastOrNull()?.let { result.add(use(it, "w")) }
                }
                "mv" -> args.forEach { result.add(use(it, "rw")) }
                "rm",
                "mkdir",
                "touch" -> args.forEach { result.add(use(it, "w")) }
                "chmod" -> args.drop(1).forEach { result.add(use(it, "wx")) }
                "grep" -> args.drop(1).forEach { result.add(use(it, "r")) }
                "cut",
                "tr" -> args.drop(1).forEach { result.add(use(it, "r")) }
                else -> args.forEach { result.add(use(it, "r")) }
            }
            c.redirects.forEach { result.add(use(it.path, if (it.kind == "<") "r" else "w")) }
            val traversal = mutableListOf<PathUse>()
            result.forEach { target ->
                var parent = target.path.substringBeforeLast('/').ifEmpty { "/" }
                while (true) {
                    traversal.add(PathUse(parent, "x"))
                    if (parent == "/") break
                    parent = parent.substringBeforeLast('/').ifEmpty { "/" }
                }
            }
            return (result + traversal).distinct()
        }

        fun sandboxDefaults(): String =
            JSONObject(defaults())
                .put("network", "allow")
                .put("paths", JSONArray())
                .put("arguments", JSONArray())
                .toString(2)

        fun legacyDefaults(): String = JSONObject(defaults())
            .put(
                "commands",
                JSONArray()
                    .put(JSONObject().put("name", "rm").put("effect", "sensitive")
                        .put("reason", "删除文件需要批准"))
                    .put(JSONObject().put("name", "chmod").put("effect", "sensitive")
                        .put("reason", "修改文件权限")),
            ).toString(2)

        fun legacySandboxDefaults(): String = JSONObject(legacyDefaults())
            .put("network", "allow").put("paths", JSONArray()).put("arguments", JSONArray())
            .toString(2)

        fun defaults(): String =
            JSONObject()
                .put("version", 1)
                .put("timeout_seconds", 30)
                .put("output_bytes", 65536)
                .put("network", "sensitive")
                .put("commands", JSONArray())
                .put(
                    "paths",
                    JSONArray(
                        listOf(
                                "/system",
                                "/vendor",
                                "/product",
                                "/apex",
                                "/proc",
                                "/sys",
                                "/dev",
                                "/data/adb",
                            )
                            .map {
                                JSONObject()
                                    .put("path", it)
                                    .put("recursive", true)
                                    .put("permissions", "w")
                                    .put("effect", "deny")
                                    .put("reason", "保护系统及 Root 管理器数据")
                            },
                    ),
                )
                .put(
                    "arguments",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("command", "rm")
                                .put("equals", "--no-preserve-root")
                                .put("effect", "deny")
                                .put("reason", "禁止移除根目录保护"),
                        ),
                )
                .toString(2)
    }
}
