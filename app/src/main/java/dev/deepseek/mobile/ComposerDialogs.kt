package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.terminal.TerminalLevel
import org.json.JSONObject

/** Options rendered inside their own toolbar-anchored popup. */
@Composable
internal fun ColumnScope.ComposerOptions(kind: String, c: Conversation) {
    val afterReturn = LocalAfterMenuReturn.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (kind) {
                "attach" -> "添加附件"
                "access" -> "操作权限"
                else -> "终端环境"
            },
            Modifier.weight(1f).padding(start = 10.dp, top = 6.dp, bottom = 8.dp),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = WhaleMuted,
            fontWeight = FontWeight.Medium,
        )
        if (kind == "terminal") SandboxSwitch(c, compact = true)
    }
    val running = AssistantState.running?.takeIf { it.sessionId == c.id }
    if (running != null && kind in setOf("access", "terminal")) {
        val current =
            if (kind == "access") accessTitle(running.access)
            else
                terminalTitle(
                    running.terminalEnabled,
                    runCatching {
                            JSONObject(running.terminalConfig).getString("level")
                        }
                        .getOrDefault("sandbox"),
                )
        val selected =
            if (kind == "access") accessTitle(c.access)
            else if (c.sandboxEnabled) "Sandbox"
            else terminalTitle(c.terminalEnabled, c.terminalLevel)
        Text(
            if (current == selected) "当前任务：$current。改动对新任务生效。" else "当前任务：$current · 新任务：$selected",
            Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
            color = WhaleMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
    }
    when (kind) {
        "attach" -> {
            ToolbarOptionRow(AppIcons.Image, "图片", "最多 4 张", false) {
                MainActivity.current?.pickImage()
            }
            ToolbarOptionRow(AppIcons.Description, "文件与文档", "PDF、Office、文本等 · 最多 32MB", false) {
                MainActivity.current?.pickText()
            }
        }
        "access" ->
            listOf("none", "ask", "auto", "full").forEach { value ->
                ToolbarOptionRow(
                    accessIcon(value),
                    accessTitle(value),
                    when (value) {
                        "none" -> "仅聊天"
                        "ask" -> "敏感操作由你确认"
                        "auto" -> "审查 Agent 替你审批"
                        else -> "跳过命令与 Agent 审查"
                    },
                    c.access == value,
                    accessColor(value),
                ) {
                    c.access = value
                    AssistantState.persist()
                }
            }
        "terminal" -> {
            val terminalContext = androidx.compose.ui.platform.LocalContext.current
            TerminalGroupLabel("手机环境")
            GlassMenuRow(
                AppIcons.Terminal,
                "关闭终端",
                selected = !c.terminalEnabled,
                tint = WhaleMuted,
                compact = true,
            ) {
                c.terminalEnabled = false
                AssistantState.persist()
            }
            phoneTerminalChoices(c).forEach { level ->
                val title = terminalOptionTitle(level)
                GlassMenuRow(
                    terminalIcon(level.key),
                    title.text,
                    detail =
                        listOf(title.status, terminalPolicyDetail(level))
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                    selected = c.terminalEnabled && c.terminalLevel == level.key,
                    tint = terminalColor(level.key),
                    compact = true,
                    strikeTitle = title.unauthorized,
                    singleLineTitle = true,
                ) {
                    selectTerminalLevel(terminalContext, c, level)
                }
            }
            GlassMenuGap()
            TerminalGroupLabel("Sandbox 环境")
            SandboxSelection(c, compact = true)
            GlassMenuRow(AppIcons.Terminal, "Sandbox 终端", compact = true) {
                afterReturn { WorkspaceState.open(WorkspaceTab.SandboxAccess) }
            }
        }
    }
}

@Composable
internal fun TerminalGroupLabel(label: String) {
    Text(
        label,
        Modifier.padding(start = 8.dp, top = 3.dp, bottom = 1.dp),
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = WhaleMuted,
    )
}

private fun terminalTitle(enabled: Boolean, level: String) =
    if (enabled) TerminalLevel.of(level).title else "已关闭"

@Composable
internal fun ToolbarOptionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    selected: Boolean,
    tint: Color = WhaleBlue,
    click: () -> Unit,
) {
    GlassMenuRow(
        icon,
        title,
        detail,
        selected,
        if (tint == WhaleBlue) WhaleInk else tint,
        iconBeforeText = true,
        onClick = click,
    )
}
