package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WorkActivityLabelsTest {
    @Test
    fun realToolsUseSpecificDemoKinds() {
        val cases =
            mapOf(
                "terminal_exec" to WorkStatusKind.TERMINAL,
                "verification_run" to WorkStatusKind.TERMINAL,
                "workspace_search" to WorkStatusKind.SEARCH,
                "browser_search" to WorkStatusKind.SEARCH,
                "workspace_read" to WorkStatusKind.READ,
                "memory_read" to WorkStatusKind.READ,
                "skill_read" to WorkStatusKind.READ,
                "memory_write" to WorkStatusKind.EDIT,
                "workspace_edit" to WorkStatusKind.EDIT,
                "browser_fetch" to WorkStatusKind.WEB,
                "mcp_call" to WorkStatusKind.MCP,
                "plugin_call" to WorkStatusKind.MCP,
                "spawn_agent" to WorkStatusKind.AGENT,
                "wait_agent" to WorkStatusKind.WAIT,
                "ask_user" to WorkStatusKind.WAIT,
                "publish_file" to WorkStatusKind.UPLOAD,
                "toolchain_install" to WorkStatusKind.DOWNLOAD,
                "generate_image" to WorkStatusKind.CREATE,
                "generate_audio" to WorkStatusKind.CREATE,
                "understand_image" to WorkStatusKind.READ,
                "transcribe_audio" to WorkStatusKind.READ,
                "context_compact" to WorkStatusKind.COMPACT,
            )
        cases.forEach { (method, kind) -> assertEquals(method, kind, workStatusKind(method)) }
        assertEquals(.55f, WORK_STATUS_PACE, 0f)
    }

    @Test
    fun commandAndFileDetailsUseActualArgumentsWithoutPublishingWriteBodies() {
        assertEquals(
            "正在执行命令 · printf hello",
            workActivityLabel("terminal_exec", "running") {
                    if (it == "command") "printf\nhello" else ""
                }
                .text,
        )
        val requested = mutableListOf<String>()
        val label =
            workActivityLabel("workspace_write", "running") {
                requested += it
                if (it == "name") "report.md" else ""
            }
        assertEquals("正在写入文件 · report.md", label.text)
        assertFalse("text" in requested)
        assertFalse("prompt" in requested)
        assertEquals(
            "正在更新记忆 · project",
            workActivityLabel("memory_write", "running") {
                    if (it == "scope") "project" else ""
                }
                .text,
        )
    }

    @Test
    fun unknownToolsAreNotClassifiedByIncidentalSubstrings() {
        assertEquals(WorkStatusKind.TOOL, workStatusKind("research"))
        assertEquals("正在调用工具 · custom_action", workActivityLabel("custom_action", "running").text)
        assertEquals("正在创作图片", workActivityLabel("generate_image", "running").text)
    }

    @Test
    fun liveOperationWinsOverLaterCompletedRecordsAndWaitsRemainStatic() {
        assertEquals(0, workActivityFocus(listOf("running", "done")))
        assertEquals(1, workActivityFocus(listOf("done", "waiting", "done")))
        assertEquals(1, workActivityFocus(listOf("done", "failed")))
        assertEquals(-1, workActivityFocus(emptyList()))
        val waiting = workActivityLabel("terminal_elevate", "waiting")
        assertTrue(waiting.text.startsWith("等待确认"))
        assertEquals(WorkStatusPhase.QUEUED, workStatusPhase(waiting.status))
        assertEquals("等待用户回复", workActivityLabel("ask_user", "waiting").text)
        assertEquals("等待子 Agent", workActivityLabel("wait_agent", "waiting").text)
    }

    @Test
    fun failedAndInterruptedChildrenNeverAcquireSuccessLabels() {
        for (parent in listOf("done", "failed", "cancelled", "stopping")) {
            val status = workActivityStatus("running", parent)
            val label = workActivityLabel("generate_image", status)
            assertNotEquals(WorkStatusPhase.ACTIVE, workStatusPhase(status))
            assertFalse(label.text.startsWith("已创作"))
        }
        assertEquals("创作图片失败", workActivityLabel("generate_image", "failed").text)
        assertEquals("已创作图片", workActivityLabel("generate_image", "done").text)
        assertEquals("已暂停 · 执行命令", workActivityLabel("terminal_exec", "paused").text)
    }

    @Test
    fun longMultilineCommandsStayBoundedAndSingleLine() {
        val label = workActivityLabel("terminal_exec", "running") { "x\n".repeat(10000) }
        assertFalse(label.text.contains('\n'))
        assertTrue(label.text.length <= 180)
    }
}
