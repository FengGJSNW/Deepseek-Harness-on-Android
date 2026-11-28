package dev.deepseek.mobile.terminal

data class Redirect(val kind: String, val path: String)
data class ShellAssignment(val name: String, val value: String) {
    init { require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) }
}

class AssignmentWithoutCommand : IllegalArgumentException("环境赋值必须与具体命令放在同一条语句中")

data class SimpleCommand(
    val argv: List<String>,
    val redirects: List<Redirect>,
    val connector: String,
    val assignments: List<ShellAssignment> = emptyList(),
)

data class CommandPlan(val commands: List<SimpleCommand>) {
    /** Render argv again: reviewed execution never returns to the untrusted original shell text. */
    fun shell(): String =
        commands
            .mapIndexed { i, c ->
                (if (i == 0) "" else " ${commands[i - 1].connector} ") +
                    c.assignments.joinToString("") { "${it.name}=${shellQuote(it.value)} " } +
                    c.argv.joinToString(" ") { shellQuote(it) } +
                    c.redirects.joinToString("") { " ${it.kind} ${shellQuote(it.path)}" }
            }
            .joinToString("")
}

/** Deliberately bounded shell grammar. Expansions, scripts and background jobs fail closed. */
object CommandParser {
    private data class Token(
        val value: String,
        val operator: Boolean = false,
        val assignmentNameLength: Int = -1,
    )

    private val operators = listOf("2>>", "2>", "&&", "||", ">>", ";", "|", ">", "<")

    fun parse(text: String): CommandPlan {
        require(text.isNotBlank() && text.length <= 16_384) { "命令为空或超过 16KB" }
        require(!text.contains('\u0000')) { "命令包含 NUL" }
        val tokens = mutableListOf<Token>()
        var word = StringBuilder()
        var started = false
        var assignmentEligible = true
        var assignmentNameLength = -1
        var quote: Char? = null
        var i = 0
        fun flush() {
            if (started) {
                tokens.add(Token(word.toString(), assignmentNameLength = assignmentNameLength))
                word = StringBuilder()
                started = false
                assignmentEligible = true
                assignmentNameLength = -1
            }
        }
        while (i < text.length) {
            val c = text[i]
            if (quote == '\'') {
                if (c == '\'') quote = null else word.append(c)
                i++
                continue
            }
            if (c == '$' || c == '`') error("审查模式不支持变量或命令替换，请提供展开后的字面参数")
            if (quote == '"') {
                if (c == '"') quote = null
                else if (c == '\\') {
                    require(i + 1 < text.length)
                    if (text[i + 1] in "\"\\$`\n") {
                        val next = text[++i]
                        if (next != '\n') word.append(next)
                    } else word.append(c)
                } else word.append(c)
                i++
                continue
            }
            when {
                c == '\'' || c == '"' -> {
                    if (assignmentNameLength < 0) assignmentEligible = false
                    quote = c
                    started = true
                    i++
                }
                c == '\\' -> {
                    if (assignmentNameLength < 0) assignmentEligible = false
                    require(i + 1 < text.length) { "不完整的转义" }
                    word.append(text[++i])
                    started = true
                    i++
                }
                c == '\n' -> {
                    flush()
                    if (tokens.isNotEmpty() && !tokens.last().operator) tokens.add(Token(";", true))
                    i++
                }
                c.isWhitespace() -> {
                    flush()
                    i++
                }
                c == '*' || c == '?' || c == '[' || c == '~' -> error("请使用明确路径，不支持未展开的通配符或波浪号")
                operators.any { text.startsWith(it, i) && (!it.startsWith('2') || !started) } -> {
                    val op = operators.first {
                        text.startsWith(it, i) && (!it.startsWith('2') || !started)
                    }
                    // A numeric fd prefix belongs to the redirection, not to argv.
                    flush()
                    tokens.add(Token(op, true))
                    i += op.length
                }
                c in "(){}&" -> error("审查模式不支持子 Shell、函数、花括号或后台任务")
                c == '#' && !started -> {
                    while (i < text.length && text[i] != '\n') i++
                }
                else -> {
                    if (c == '=' && assignmentNameLength < 0 && assignmentEligible &&
                        word.toString().matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
                        assignmentNameLength = word.length
                    word.append(c)
                    started = true
                    i++
                }
            }
        }
        require(quote == null) { "引号未闭合" }
        flush()
        val result = mutableListOf<SimpleCommand>()
        var argv = mutableListOf<String>()
        var redirects = mutableListOf<Redirect>()
        var assignments = mutableListOf<ShellAssignment>()
        i = 0
        while (i < tokens.size) {
            val token = tokens[i++]
            if (!token.operator) {
                if (argv.isEmpty() && token.assignmentNameLength >= 0) {
                    val n = token.assignmentNameLength
                    assignments.add(ShellAssignment(token.value.take(n), token.value.drop(n + 1)))
                } else argv.add(token.value)
                continue
            }
            if (token.value in listOf(">", ">>", "2>", "2>>", "<")) {
                require(i < tokens.size && !tokens[i].operator) { "重定向缺少文件路径" }
                redirects.add(Redirect(token.value, tokens[i++].value))
            } else {
                if (argv.isEmpty() && assignments.isNotEmpty()) throw AssignmentWithoutCommand()
                require(argv.isNotEmpty()) { "连接符前缺少命令" }
                result.add(SimpleCommand(argv, redirects, token.value, assignments))
                argv = mutableListOf()
                redirects = mutableListOf()
                assignments = mutableListOf()
            }
        }
        if (argv.isEmpty() && assignments.isNotEmpty()) throw AssignmentWithoutCommand()
        if (argv.isNotEmpty()) result.add(SimpleCommand(argv, redirects, ";", assignments))
        else require(result.isNotEmpty() && result.last().connector == ";") { "连接符后缺少命令" }
        require(result.size <= 32) { "一次最多执行 32 条子命令" }
        return CommandPlan(result)
    }
}
