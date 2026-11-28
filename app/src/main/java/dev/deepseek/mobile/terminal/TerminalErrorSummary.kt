package dev.deepseek.mobile.terminal

/** Preserve the pip index error while surfacing earlier, concrete transport evidence. */
internal fun terminalErrorDetail(command: String, stderr: String): String {
    val trimmed = stderr.trimEnd()
    val last = trimmed.substringAfterLast('\n').trim()
    val original = last.take(320)
    if (!last.startsWith("ERROR: No matching distribution found for ")) return original
    val plan = runCatching { CommandParser.parse(command) }.getOrNull() ?: return original
    val pip =
        plan.commands.any { simple ->
            val argv = simple.argv
            val name = argv.first().substringAfterLast('/')
            name in setOf("pip", "pip3") ||
                (name in setOf("python", "python3") &&
                    argv.getOrNull(1) == "-m" &&
                    argv.getOrNull(2) == "pip")
        }
    if (!pip) return original
    val earlier = trimmed.substringBeforeLast('\n', "")
    val reason =
        when {
            Regex("CERTIFICATE_VERIFY_FAILED|certificate verify failed", RegexOption.IGNORE_CASE)
                .containsMatchIn(earlier) -> "TLS 证书校验失败"
            Regex(
                    "SSLEOFError|UNEXPECTED_EOF_WHILE_READING|EOF occurred in violation of protocol",
                    RegexOption.IGNORE_CASE,
                )
                .containsMatchIn(earlier) -> "TLS 连接提前关闭"
            Regex(
                    "NameResolutionError|Temporary failure in name resolution|Name or service not known|getaddrinfo failed|nodename nor servname provided",
                    RegexOption.IGNORE_CASE,
                )
                .containsMatchIn(earlier) -> "DNS 解析失败"
            else -> return original
        }
    return "$reason · $original"
}
