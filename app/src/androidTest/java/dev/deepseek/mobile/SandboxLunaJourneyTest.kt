package dev.deepseek.mobile

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.*
import dev.deepseek.mobile.terminal.TerminalConfigStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SandboxLunaJourneyTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Before
    fun emulatorOnly() {
        assumeTrue(android.os.Build.MODEL.contains("sdk_gphone"))
    }

    @Test
    fun phoneAlbumImagesCsvRoundTripAndRuntimeTimings() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val harness = HarnessCoordinator.get(context)
        val manager = SandboxManager.get(context)
        val session =
            withContext(Dispatchers.Main) {
                AssistantState.initialize(context)
                AssistantState.addSession()
            }
        val suffix = UUID.randomUUID().toString().take(8)
        val report =
            JSONObject()
                .put("test", "SandboxLunaJourneyTest")
                .put("device", android.os.Build.MODEL)
                .put("arrayBufferBridgeAvailable",
                    androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER) &&
                        androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER),
                )
                .put("startedElapsedRealtimeMs", SystemClock.elapsedRealtime())
        val timings = JSONArray()
        val images = mutableListOf<LocalAttachment>()
        var record: SandboxRecord? = null
        var fixedTask: PhoneTask? = null

        suspend fun waitForOperation(target: SandboxRecord) {
            withTimeout(240000) {
                while (target.id in manager.operations.value) delay(80)
            }
            assertNull(manager.errors.value[target.id])
        }

        fun task(target: SandboxRecord): PhoneTask =
            fixedTask ?: PhoneTask(
                sessionId = session.id,
                text = "检查本轮相册图片，并汇总 CSV 小样例",
                images = images.map { it.id },
                model = "deepseek-flash",
                effort = "low",
                access = "full",
                phoneTools = false,
                fileTools = true,
                workspace = "",
                terminalEnabled = true,
                terminalConfig = TerminalConfigStore(context).load("sandbox").json().toString(),
                sandboxId = target.id,
                sandboxOnly = true,
                sandboxIds = setOf(target.id),
            ).also { fixedTask = it }

        suspend fun terminal(target: SandboxRecord, command: String) =
            harness.runtimes.execute(task(target), command, timeout = 60)

        suspend fun write(target: SandboxRecord, name: String, text: String) =
            harness.runtimes.workspaceTool(
                task(target),
                "workspace_write",
                JSONObject().put("name", name).put("text", text),
            )

        suspend fun read(target: SandboxRecord, name: String) =
            harness.runtimes.workspaceTool(
                task(target),
                "workspace_read",
                JSONObject().put("name", name),
            )

        fun recordTiming(phase: String, name: String, elapsedMs: Long, detail: String = "") {
            timings.put(
                JSONObject()
                    .put("phase", phase)
                    .put("operation", name)
                    .put("elapsedRealtimeMs", elapsedMs)
                    .put("detail", detail),
            )
        }

        fun persistReport() {
            report.put("timings", timings)
            report.put("finishedElapsedRealtimeMs", SystemClock.elapsedRealtime())
            val text = report.toString(2)
            File(context.cacheDir, "sandbox-luna-journey.json").writeText(text)
            Log.i("SandboxLunaJourney", text)
        }

        try {
            repeat(3) { index ->
                val bitmap = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(0xff000000.toInt() or ((index + 1) * 0x00010101))
                val bytes =
                    ByteArrayOutputStream()
                        .also { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                        .toByteArray()
                bitmap.recycle()
                images +=
                    AttachmentStore(context).save(
                        bytes.inputStream(),
                        session.id,
                        "album-photo-${index + 1}.jpg",
                        "image/jpeg",
                    )
            }
            report.put("phoneAlbumImageCount", images.size)
            persistReport()

            val preset = SandboxPreset.defaults(RuntimeKind.ALPINE).copy(offlineTools = false)
            val createStarted = SystemClock.elapsedRealtime()
            record =
                withContext(Dispatchers.Main) {
                    manager.create(
                        "Luna-Journey-$suffix",
                        RuntimeKind.ALPINE,
                        SandboxOwner.SESSION,
                        session.id,
                        "",
                        preset,
                    )
                }
            val sandbox = requireNotNull(record)
            waitForOperation(sandbox)
            manager.allowSession(sandbox.id, session.id, true)
            recordTiming("first-run", "create-minimal-alpine", SystemClock.elapsedRealtime() - createStarted)

            val job = task(sandbox)
            val listStarted = SystemClock.elapsedRealtime()
            val rootListing =
                harness.runtimes.workspaceTool(
                    job,
                    "workspace_list",
                    JSONObject(),
                )
            recordTiming("baseline", "workspace-list", SystemClock.elapsedRealtime() - listStarted)

            val findStarted = SystemClock.elapsedRealtime()
            val find =
                terminal(
                    sandbox,
                    "find /workspace -maxdepth 4 -type f -name 'album-photo-*.jpg' -print 2>/dev/null || true",
                )
            assertEquals("guest find command", 0, find.getInt("exitCode"))
            val foundPaths =
                find.getString("stdout")
                    .lineSequence()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .toSet()
            val expectedPaths = images.map { sandboxAttachmentPath(it.id, it.name) }
            val missingPaths = expectedPaths.filterNot { "/workspace/$it" in foundPaths }
            val imageReport =
                JSONObject()
                    .put("workspaceRootEntries", rootListing.optJSONArray("files") ?: JSONArray())
                    .put("phoneTaskImages", JSONArray(images.map { it.name }))
                    .put("guestFindStdout", find.getString("stdout"))
                    .put("expectedGuestPaths", JSONArray(expectedPaths.map { "/workspace/$it" }))
                    .put("missingGuestPaths", JSONArray(missingPaths.map { "/workspace/$it" }))
                    .put("guestFindElapsedRealtimeMs", SystemClock.elapsedRealtime() - findStarted)
            report.put("imageRouteBaseline", imageReport)
            persistReport()
            recordTiming(
                "baseline",
                "find-phone-images",
                imageReport.getLong("guestFindElapsedRealtimeMs"),
                "found=${foundPaths.size}; missing=${missingPaths.size}",
            )
            persistReport()

            val csv =
                listOf(
                    "类别,名称,金额",
                    "饮品,\"咖啡,拿铁\",18",
                    "饮品,\"茶 \"\"茉莉\"\"\",12",
                    "餐食,\"馄饨\",23",
                    "饮品,\"咖啡,拿铁\",5",
                ).joinToString("\n", postfix = "\n")
            val csvWriteStarted = SystemClock.elapsedRealtime()
            write(sandbox, "luna-input.csv", csv)
            recordTiming("baseline", "write-csv", SystemClock.elapsedRealtime() - csvWriteStarted)

            val prepareStarted = SystemClock.elapsedRealtime()
            val mkdir = terminal(sandbox, "mkdir -p /workspace/luna-bench")
            assertEquals("mkdir", 0, mkdir.getInt("exitCode"))
            recordTiming("baseline", "mkdir", SystemClock.elapsedRealtime() - prepareStarted)

            val writeStarted = SystemClock.elapsedRealtime()
            write(sandbox, "luna-bench/persist.txt", "survives-restart:$suffix")
            recordTiming("baseline", "workspace-write", SystemClock.elapsedRealtime() - writeStarted)

            val aggregateStarted = SystemClock.elapsedRealtime()
            val aggregate =
                terminal(
                    sandbox,
                    """cat > /workspace/luna-aggregate.awk <<'AWK'
function csv_fields(line, fields,    i, ch, quoted, field, n) {
    quoted = 0
    field = ""
    n = 1
    for (i = 1; i <= length(line); i++) {
        ch = substr(line, i, 1)
        if (ch == "\"") {
            if (quoted && substr(line, i + 1, 1) == "\"") {
                field = field "\""
                i++
            } else {
                quoted = !quoted
            }
        } else if (ch == "," && !quoted) {
            fields[n++] = field
            field = ""
        } else {
            field = field ch
        }
    }
    fields[n] = field
    return n
}
BEGIN {
    input = "/workspace/luna-input.csv"
    row = 0
    while ((getline line < input) > 0) {
        row++
        if (row == 1) continue
        n = csv_fields(line, fields)
        if (n != 3) exit 2
        category = fields[1]
        amount = fields[3] + 0
        if (!(category in count)) order[++groups] = category
        count[category]++
        total[category] += amount
    }
    close(input)
    printf "{\"groups\":["
    for (i = 1; i <= groups; i++) {
        category = order[i]
        if (i > 1) printf ","
        printf "{\"category\":\"%s\",\"count\":%d,\"total\":%d}", category, count[category], total[category]
    }
    print "]}"
}
AWK
awk -f /workspace/luna-aggregate.awk /workspace/luna-input.csv > /workspace/luna-summary.json && cat /workspace/luna-summary.json""",
                )
            assertEquals("CSV aggregation", 0, aggregate.getInt("exitCode"))
            recordTiming("baseline", "csv-to-json", SystemClock.elapsedRealtime() - aggregateStarted)
            val jsonReadStarted = SystemClock.elapsedRealtime()
            val resultText = read(sandbox, "luna-summary.json").getString("text")
            recordTiming("baseline", "read-json", SystemClock.elapsedRealtime() - jsonReadStarted)
            report.put("summaryJson", JSONObject(resultText))
            persistReport()
            val groups = JSONObject(resultText).getJSONArray("groups")
            assertEquals(2, groups.length())
            assertEquals("饮品", groups.getJSONObject(0).getString("category"))
            assertEquals(3, groups.getJSONObject(0).getInt("count"))
            assertEquals(35, groups.getJSONObject(0).getInt("total"))
            assertEquals("餐食", groups.getJSONObject(1).getString("category"))
            assertEquals(1, groups.getJSONObject(1).getInt("count"))
            assertEquals(23, groups.getJSONObject(1).getInt("total"))

            val shortCommandsStarted = SystemClock.elapsedRealtime()
            repeat(5) { index ->
                val command = terminal(sandbox, "printf 'ok-$index\\n'")
                assertEquals("short command $index", 0, command.getInt("exitCode"))
                assertEquals("ok-$index\n", command.getString("stdout"))
            }
            recordTiming(
                "baseline",
                "5-short-terminal-commands",
                SystemClock.elapsedRealtime() - shortCommandsStarted,
            )

            val restartStarted = SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main) { manager.restart(sandbox.id) }
            waitForOperation(sandbox)
            val persisted = read(sandbox, "luna-bench/persist.txt").getString("text")
            val persistedSummary = read(sandbox, "luna-summary.json").getString("text")
            recordTiming(
                "baseline",
                "restart-and-readback",
                SystemClock.elapsedRealtime() - restartStarted,
                "persisted=${persisted == "survives-restart:$suffix"}; summary=${persistedSummary == resultText}",
            )
            assertEquals("survives-restart:$suffix", persisted)
            assertEquals(resultText, persistedSummary)

            // Repeat the same timing operations in the same guest to record warm-run latency.
            val warmMkdirStarted = SystemClock.elapsedRealtime()
            assertEquals(0, terminal(sandbox, "mkdir -p /workspace/luna-bench/warm").getInt("exitCode"))
            recordTiming("repeat-run", "mkdir", SystemClock.elapsedRealtime() - warmMkdirStarted)
            val warmWriteStarted = SystemClock.elapsedRealtime()
            write(sandbox, "luna-bench/warm/persist.txt", "warm-survives-restart:$suffix")
            recordTiming("repeat-run", "workspace-write", SystemClock.elapsedRealtime() - warmWriteStarted)
            val warmCommandsStarted = SystemClock.elapsedRealtime()
            repeat(5) { index ->
                assertEquals(0, terminal(sandbox, "printf 'warm-$index\\n'").getInt("exitCode"))
            }
            recordTiming(
                "repeat-run",
                "5-short-terminal-commands",
                SystemClock.elapsedRealtime() - warmCommandsStarted,
            )
            val warmRestartStarted = SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main) { manager.restart(sandbox.id) }
            waitForOperation(sandbox)
            val warmPersisted = read(sandbox, "luna-bench/warm/persist.txt").getString("text")
            recordTiming(
                "repeat-run",
                "restart-and-readback",
                SystemClock.elapsedRealtime() - warmRestartStarted,
                "persisted=${warmPersisted == "warm-survives-restart:$suffix"}",
            )
            assertEquals("warm-survives-restart:$suffix", warmPersisted)

            report.put("csvRows", 4)
            report.put("csvGroupCount", groups.length())
            report.put("imageAssertionExpectedCount", 3)
            report.put("imageAssertionMissingCount", missingPaths.size)
        } finally {
            persistReport()
            images.forEach { AttachmentStore(context).discardUnpublished(it) }
            record?.let { target ->
                withContext(Dispatchers.Main) {
                    if (manager.get(target.id) != null) manager.delete(target.id)
                }
                waitForOperation(target)
            }
        }

        assertEquals(
            "all three phone image attachments must be available in the real guest; see cache report",
            0,
            report.getJSONObject("imageRouteBaseline").getJSONArray("missingGuestPaths").length(),
        )
    }
}
