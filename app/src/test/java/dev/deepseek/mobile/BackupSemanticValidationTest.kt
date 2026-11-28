package dev.deepseek.mobile

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupSemanticValidationTest {
    @get:Rule val temporary = TemporaryFolder()
    private val sid = "11111111-1111-1111-1111-111111111111"
    private val tid = "22222222-2222-2222-2222-222222222222"

    private fun task() =
        JSONObject()
            .put("id", tid)
            .put("sessionId", sid)
            .put("text", "历史任务")
            .put("model", "test")
            .put("effort", "low")
            .put("access", "full")

    private fun root(session: JSONObject = JSONObject().put("id", sid)) =
        JSONObject().put("sessions", JSONArray().put(session))

    @Test
    fun interruptsPendingTasksAndVerificationWithoutGrantingExecution() {
        val directory = temporary.newFolder()
        val session =
            JSONObject()
                .put("id", sid)
                .put("access", "full")
                .put("workspace", "content://old-grant")
                .put("terminalEnabled", true)
                .put("terminalLevel", "root")
                .put("sandboxEnabled", true)
        val running =
            task()
                .put("status", "running")
                .put(
                    "verifications",
                    JSONArray().put(JSONObject().put("outcome", "running").put("exit_code", 0)),
                )
        val source = File(directory, "conversations-v3.json")
        source.writeText(root(session).put("tasks", JSONArray().put(running)).toString())
        BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        val restored = JSONObject(source.readText())
        val saved = restored.getJSONArray("sessions").getJSONObject(0)
        assertEquals("ask", saved.getString("access"))
        assertEquals("", saved.getString("workspace"))
        assertFalse(saved.getBoolean("terminalEnabled"))
        assertFalse(saved.getBoolean("sandboxEnabled"))
        val historical = restored.getJSONArray("tasks").getJSONObject(0)
        assertEquals("interrupted", historical.getString("status"))
        val check = historical.getJSONArray("verifications").getJSONObject(0)
        assertEquals("interrupted", check.getString("outcome"))
        assertTrue(check.isNull("exit_code"))
    }

    @Test
    fun rejectsCorruptMessageAndDuplicateSessionBeforeAnyLiveStateIsUsed() {
        val directory = temporary.newFolder()
        val source = File(directory, "conversations-v3.json")
        val invalid =
            root(
                JSONObject()
                    .put("id", sid)
                    .put(
                        "messages",
                        JSONArray().put(JSONObject().put("type", "user").put("text", JSONObject())),
                    ),
            )
        source.writeText(invalid.toString())
        assertThrows(IllegalStateException::class.java) {
            BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        }
        assertEquals(invalid.toString(), source.readText())
        source.writeText(
            root()
                .put(
                    "sessions",
                    JSONArray().put(JSONObject().put("id", sid)).put(JSONObject().put("id", sid)),
                )
                .toString(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        }
    }

    @Test
    fun preservesExcludedScopeAndDoesNotParseWorkspaceProjectJson() {
        val directory = temporary.newFolder()
        val excluded =
            File(directory, "conversations-v3.json").apply { writeText("not valid json") }
        val project = File(directory, "terminal/workplace/package.json")
        project.parentFile.mkdirs()
        project.writeText("user source under edit")
        BackupSemanticValidation.validateAndSanitize(directory, setOf("terminal/workplace"))
        assertEquals("not valid json", excluded.readText())
        assertEquals("user source under edit", project.readText())
    }

    @Test
    fun rejectsMismatchedAttachmentSizeAndOwner() {
        val directory = temporary.newFolder()
        val attachment = File(directory, "attachments/$tid").apply { mkdirs() }
        File(attachment, "content").writeText("abc")
        val metadata = File(attachment, "metadata.json")
        val value =
            JSONObject()
                .put("id", tid)
                .put("sessionId", sid)
                .put("name", "a.bin")
                .put("mime", "application/octet-stream")
                .put("size", 99)
        metadata.writeText(value.toString())
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(directory, setOf("attachments"))
        }
        metadata.writeText(value.put("size", 3).toString())
        BackupSemanticValidation.validateAndSanitize(directory, setOf("attachments"))
        metadata.writeText(value.put("id", sid).toString())
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(directory, setOf("attachments"))
        }
    }

    @Test
    fun keepsFinishedFactsAndConvertsOnlyTransientMessages() {
        val directory = temporary.newFolder()
        val session =
            JSONObject()
                .put("id", sid)
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("type", "stream_assistant").put("text", "已有输出"))
                        .put(
                            JSONObject()
                                .put("type", "tool")
                                .put("text", "{\"status\":\"running\"}"),
                        ),
                )
        val source = File(directory, "conversations-v3.json")
        source.writeText(
            root(session)
                .put("tasks", JSONArray().put(task().put("status", "completed")))
                .toString(),
        )
        BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        val result = JSONObject(source.readText())
        assertEquals("completed", result.getJSONArray("tasks").getJSONObject(0).getString("status"))
        val messages = result.getJSONArray("sessions").getJSONObject(0).getJSONArray("messages")
        assertEquals("assistant", messages.getJSONObject(0).getString("type"))
        assertEquals(
            "interrupted",
            JSONObject(messages.getJSONObject(1).getString("text")).getString("status"),
        )
    }

    @Test
    fun interruptsSessionAndTaskPlansWhilePreservingCompletedStepsAndPendingDependencies() {
        val plan =
            JSONObject()
                .put("revision", 2)
                .put("goal", "验证备份")
                .put(
                    "steps",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "done")
                                .put("title", "已完成")
                                .put("status", "completed"),
                        )
                        .put(
                            JSONObject()
                                .put("id", "active")
                                .put("title", "执行中")
                                .put("status", "in_progress")
                                .put("note", "原始说明")
                                .put("depends_on", JSONArray().put("done")),
                        )
                        .put(
                            JSONObject()
                                .put("id", "next")
                                .put("title", "待执行")
                                .put("status", "pending")
                                .put("depends_on", JSONArray().put("active")),
                        ),
                )
        val directory = temporary.newFolder()
        val source = File(directory, "conversations-v3.json")
        source.writeText(
            root(JSONObject().put("id", sid).put("workPlan", plan))
                .put("tasks", JSONArray().put(task().put("workPlan", JSONObject(plan.toString()))))
                .toString(),
        )
        BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        val restored = JSONObject(source.readText())
        for (key in listOf("sessions", "tasks")) {
            val saved = restored.getJSONArray(key).getJSONObject(0).getJSONObject("workPlan")
            assertEquals(3, saved.getInt("revision"))
            val steps = saved.getJSONArray("steps")
            assertEquals("completed", steps.getJSONObject(0).getString("status"))
            assertEquals("blocked", steps.getJSONObject(1).getString("status"))
            assertTrue(steps.getJSONObject(1).getString("note").contains("从备份恢复"))
            assertTrue(steps.getJSONObject(1).getString("note").contains("原始说明"))
            assertEquals("pending", steps.getJSONObject(2).getString("status"))
        }
        BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        assertEquals(
            3,
            JSONObject(source.readText())
                .getJSONArray("sessions")
                .getJSONObject(0)
                .getJSONObject("workPlan")
                .getInt("revision"),
        )
    }

    @Test
    fun rejectsCyclicPlanDependenciesInsteadOfLoadingASilentlyCorruptPlan() {
        val steps =
            JSONArray()
                .put(
                    JSONObject()
                        .put("id", "a")
                        .put("title", "A")
                        .put("status", "pending")
                        .put("depends_on", JSONArray().put("b")),
                )
                .put(
                    JSONObject()
                        .put("id", "b")
                        .put("title", "B")
                        .put("status", "pending")
                        .put("depends_on", JSONArray().put("a")),
                )
        val directory = temporary.newFolder()
        val source = File(directory, "conversations-v3.json")
        source.writeText(
            root(
                    JSONObject()
                        .put("id", sid)
                        .put(
                            "workPlan",
                            JSONObject().put("revision", 1).put("goal", "目标").put("steps", steps),
                        ),
                )
                .toString(),
        )
        val before = source.readText()
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(directory, setOf(source.name))
        }
        assertEquals(before, source.readText())
    }

    private fun workspaceFixture(
        directory: File,
        content: String = "project file",
    ): Pair<File, JSONObject> {
        val hash =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(content.toByteArray())
                .joinToString("") { "%02x".format(it) }
        File(directory, "harness/workspaces/objects/$hash").apply {
            parentFile.mkdirs()
            writeText(content)
        }
        File(directory, "workplace/sessions/$sid/workspace/package.json").apply {
            parentFile.mkdirs()
            writeText("source is intentionally not JSON yet")
        }
        val record = File(directory, "harness/workspaces/session/$sid/tasks/$tid.json")
        record.parentFile.mkdirs()
        val value =
            JSONObject()
                .put("scope", "session:$sid")
                .put("taskId", tid)
                .put("parentTaskId", tid)
                .put("state", "merging")
                .put("mergeId", "old")
                .put("next", 1)
                .put("changes", JSONArray())
                .put(
                    "base",
                    JSONObject()
                        .put(
                            "notes.txt",
                            JSONObject()
                                .put("hash", hash)
                                .put("link", false)
                                .put("executable", false),
                        ),
                )
        record.writeText(value.toString())
        return record to value
    }

    @Test
    fun restoresWorkspacePairWithoutResumingMergeOrParsingProjectSources() {
        val directory = temporary.newFolder()
        val (record, _) = workspaceFixture(directory)
        val progress =
            File(record.parentFile, "$tid.merge-progress").apply { writeText("old progress") }
        val backup =
            File(record.parentFile, "$tid.json.bak").apply { writeText("stale transaction") }
        BackupSemanticValidation.validateAndSanitize(
            directory,
            setOf("workplace", "harness/workspaces"),
        )
        val restored = JSONObject(record.readText())
        assertEquals("interrupted", restored.getString("state"))
        assertFalse(restored.has("mergeId"))
        assertFalse(restored.has("changes"))
        assertFalse(progress.exists())
        assertFalse(backup.exists())
        assertEquals(
            "source is intentionally not JSON yet",
            File(directory, "workplace/sessions/$sid/workspace/package.json").readText(),
        )
    }

    @Test
    fun rejectsWorkspacePathEscapeAndWrongScopeOrBlobDigest() {
        val directory = temporary.newFolder()
        val (record, value) = workspaceFixture(directory)
        val original = value.toString()
        val version = value.getJSONObject("base").getJSONObject("notes.txt")
        value.put("base", JSONObject().put("../escape", version))
        record.writeText(value.toString())
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(
                directory,
                setOf("workplace", "harness/workspaces"),
            )
        }
        record.writeText(JSONObject(original).put("scope", "session:$tid").toString())
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(
                directory,
                setOf("workplace", "harness/workspaces"),
            )
        }
        record.writeText(original)
        File(directory, "harness/workspaces/objects/${version.getString("hash")}")
            .writeText("tampered")
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(
                directory,
                setOf("workplace", "harness/workspaces"),
            )
        }
    }

    @Test
    fun rejectsIncompleteWorkspacePairAndExternalLinkMetadata() {
        val directory = temporary.newFolder()
        val (record, value) = workspaceFixture(directory, "../../outside")
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(directory, setOf("workplace"))
        }
        val version = value.getJSONObject("base").getJSONObject("notes.txt").put("link", true)
        value.put("base", JSONObject().put("directory/link", version))
        record.writeText(value.toString())
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(
                directory,
                setOf("workplace", "harness/workspaces"),
            )
        }
    }
}
