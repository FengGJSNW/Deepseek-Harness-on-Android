package dev.deepseek.mobile

import java.util.Locale

/** Presentation only: these names never grant capabilities or determine execution outcomes. */
internal data class WorkActivityOperation(
    val kind: WorkStatusKind,
    val action: String,
    val detailKeys: List<String> = emptyList(),
    val completed: String = "已$action",
)

internal fun workActivityOperation(method: String): WorkActivityOperation {
    val name = method.lowercase(Locale.ROOT)
    fun operation(kind: WorkStatusKind, action: String, vararg keys: String) =
        WorkActivityOperation(kind, action, keys.toList())
    return when (name) {
        "terminal_exec",
        "terminal_elevate",
        "exec",
        "shell",
        "run_command",
        "verification_run" -> operation(WorkStatusKind.TERMINAL, "执行命令", "command")
        "terminal_status" -> operation(WorkStatusKind.TERMINAL, "检查终端连接")
        "generate_image" -> operation(WorkStatusKind.CREATE, "创作图片")
        "generate_audio" -> operation(WorkStatusKind.CREATE, "合成语音")
        "understand_image" -> operation(WorkStatusKind.READ, "分析图片")
        "transcribe_audio" -> operation(WorkStatusKind.READ, "转写音频")
        "workspace_read",
        "attachment_read" -> operation(WorkStatusKind.READ, "读取文件", "path", "name")
        "workspace_list" -> operation(WorkStatusKind.READ, "浏览文件目录", "path")
        "workspace_search" -> operation(WorkStatusKind.SEARCH, "搜索代码", "query", "pattern")
        "workspace_context",
        "instructions_read" -> operation(WorkStatusKind.READ, "读取项目规则", "path", "scope")
        "workspace_write" -> operation(WorkStatusKind.EDIT, "写入文件", "path", "name")
        "workspace_edit" -> operation(WorkStatusKind.EDIT, "修改文件", "path", "name")
        "memory_read",
        "memory_context" -> operation(WorkStatusKind.READ, "读取记忆", "scope")
        "memory_search" -> operation(WorkStatusKind.SEARCH, "搜索记忆", "query")
        "memory_write",
        "memory_update" -> operation(WorkStatusKind.EDIT, "更新记忆", "scope")
        "context_search" -> operation(WorkStatusKind.SEARCH, "搜索会话历史", "query")
        "context_read" -> operation(WorkStatusKind.READ, "读取会话历史")
        "skill_read" -> operation(WorkStatusKind.READ, "读取技能", "name", "path")
        "browser_search" -> operation(WorkStatusKind.SEARCH, "搜索网页", "query")
        "browser_open" -> operation(WorkStatusKind.WEB, "打开网页", "url")
        "browser_fetch" -> operation(WorkStatusKind.WEB, "读取网页正文", "url")
        "browser_snapshot" -> operation(WorkStatusKind.WEB, "查看网页")
        "browser_source" -> operation(WorkStatusKind.WEB, "读取网页源码")
        "browser_act" -> operation(WorkStatusKind.WEB, "操作网页", "action")
        "mcp_list" -> operation(WorkStatusKind.MCP, "读取 MCP 工具", "server_id")
        "mcp_call" -> operation(WorkStatusKind.MCP, "调用 MCP", "name")
        "plugin_manager" -> operation(WorkStatusKind.MCP, "管理插件", "action")
        "plugin_call" -> operation(WorkStatusKind.MCP, "运行插件", "tool", "plugin_id")
        "spawn_agent" -> operation(WorkStatusKind.AGENT, "启动子 Agent", "name")
        "send_agent" -> operation(WorkStatusKind.AGENT, "向子 Agent 追加说明")
        "stop_agent" -> operation(WorkStatusKind.AGENT, "停止子 Agent")
        "wait_agent" ->
            WorkActivityOperation(WorkStatusKind.WAIT, "等待子 Agent", completed = "已收到子 Agent 结果")
        "wait" -> WorkActivityOperation(WorkStatusKind.WAIT, "等待工具返回", completed = "等待已结束")
        "ask_user" -> WorkActivityOperation(WorkStatusKind.WAIT, "等待用户回复", completed = "已收到用户回复")
        "publish_file" -> operation(WorkStatusKind.UPLOAD, "发布文件", "path")
        "worktree_list" -> operation(WorkStatusKind.READ, "查看工作副本")
        "worktree_review" -> operation(WorkStatusKind.READ, "查看文件差异")
        "worktree_merge" -> operation(WorkStatusKind.EDIT, "合并文件改动")
        "worktree_discard" -> operation(WorkStatusKind.EDIT, "丢弃文件改动")
        "sandbox_list" -> operation(WorkStatusKind.READ, "查看沙箱")
        "sandbox_connect" -> operation(WorkStatusKind.TOOL, "连接沙箱")
        "toolchain_install" -> operation(WorkStatusKind.DOWNLOAD, "准备工具链")
        "observe" -> operation(WorkStatusKind.READ, "查看屏幕")
        "tap" -> operation(WorkStatusKind.TOOL, "点击屏幕")
        "swipe" -> operation(WorkStatusKind.TOOL, "滑动屏幕")
        "input_text" -> operation(WorkStatusKind.TOOL, "输入文字")
        "proxy_control" -> operation(WorkStatusKind.TOOL, "调整网络代理", "action")
        "list_apps" -> operation(WorkStatusKind.READ, "查看应用列表")
        "launch_app" -> operation(WorkStatusKind.TOOL, "打开应用", "package")
        "long_press" -> operation(WorkStatusKind.TOOL, "长按屏幕")
        "global_action" -> operation(WorkStatusKind.TOOL, "操作系统导航", "action")
        "work_status" -> operation(WorkStatusKind.READ, "查看任务状态")
        "work_plan" -> operation(WorkStatusKind.EDIT, "更新任务计划")
        else -> {
            // Token matches keep unknown names such as "research" out of the search category.
            val tokens = name.split('_', '.', '-', '/')
            when {
                "compact" in tokens || "compress" in tokens ->
                    operation(WorkStatusKind.COMPACT, "压缩上下文")
                "upload" in tokens -> operation(WorkStatusKind.UPLOAD, "上传文件", "path", "name")
                "download" in tokens -> operation(WorkStatusKind.DOWNLOAD, "下载文件", "name")
                tokens.any { it in setOf("search", "grep", "find") } ->
                    operation(WorkStatusKind.SEARCH, "搜索内容", "query", "pattern")
                tokens.first() == "browser" -> operation(WorkStatusKind.WEB, "浏览网页")
                tokens.first() == "mcp" -> operation(WorkStatusKind.MCP, "调用 MCP", "name")
                tokens.last() in setOf("read", "list") ->
                    operation(WorkStatusKind.READ, "读取内容", "path", "name")
                tokens.last() in setOf("write", "edit", "patch") ->
                    operation(WorkStatusKind.EDIT, "修改内容", "path", "name")
                else -> operation(WorkStatusKind.TOOL, "调用工具")
            }
        }
    }
}

internal data class WorkActivityLabel(
    val kind: WorkStatusKind,
    val text: String,
    val status: String,
)

private val workActivityWhitespace = Regex("\\s+")

internal fun workActivityLabel(
    method: String,
    status: String,
    argument: (String) -> String = { "" },
): WorkActivityLabel {
    val operation = workActivityOperation(method)
    val detail =
        operation.detailKeys
            .firstNotNullOfOrNull { key ->
                argument(key).takeIf { it.isNotBlank() }
            }
            .orEmpty()
            .ifBlank { if (operation.action == "调用工具") method else "" }
    // Never show entire prompts, write bodies, MCP arguments or result payloads in a heading.
    val shortDetail = detail.take(512).replace(workActivityWhitespace, " ").trim().take(160)
    val action =
        when {
            status == "stopping" -> "正在停止 · ${operation.action}"
            status == "waiting" ->
                if (operation.kind == WorkStatusKind.WAIT) operation.action
                else "等待确认 · ${operation.action}"
            status == "paused" -> "已暂停 · ${operation.action}"
            else ->
                when (workStatusPhase(status)) {
                    WorkStatusPhase.ACTIVE -> "正在${operation.action}"
                    WorkStatusPhase.COMPLETED -> operation.completed
                    WorkStatusPhase.FAILED -> "${operation.action}失败"
                    WorkStatusPhase.CANCELLED -> "已中断 · ${operation.action}"
                    WorkStatusPhase.QUEUED -> "等待执行 · ${operation.action}"
                    WorkStatusPhase.IDLE -> operation.action
                }
        }
    return WorkActivityLabel(
        operation.kind,
        action + if (shortDetail.isBlank()) "" else " · $shortDetail",
        status,
    )
}

/** Select live work first; completed counts do not impersonate a currently running operation. */
internal fun workActivityFocus(statuses: List<String>): Int =
    statuses.indexOfLast { workStatusPhase(it) == WorkStatusPhase.ACTIVE }.takeIf { it >= 0 }
        ?: statuses.indexOfLast { it == "stopping" }.takeIf { it >= 0 }
        ?: statuses.indexOfLast { workStatusPhase(it) == WorkStatusPhase.QUEUED }.takeIf { it >= 0 }
        ?: statuses.lastIndex
