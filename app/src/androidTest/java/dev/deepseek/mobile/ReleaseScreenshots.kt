package dev.deepseek.mobile

import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.time.LocalDate
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

/** Offline demonstration data for README screenshots; this entry point refuses physical phones. */
class ReleaseScreenshots {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun screen(content: @Composable () -> Unit) {
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme(
                    colorScheme =
                        lightColorScheme(
                            primary = WhaleBlue,
                            onPrimary = androidx.compose.ui.graphics.Color.White,
                            background = androidx.compose.ui.graphics.Color.White,
                            surface = androidx.compose.ui.graphics.Color.White,
                            onSurface = WhaleInk,
                            onSurfaceVariant = WhaleMuted,
                            outline = WhaleLine,
                            secondaryContainer = WhaleTint,
                        ),
                ) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val scope = rememberCoroutineScope()
                    val host = remember { RoleChatClient(context, scope) }
                    DisposableEffect(host) { onDispose { host.close() } }
                    CompositionLocalProvider(LocalRoleChat provides host) {
                        FontEnvironment { GlassWindowContent { MenuOverlayHost(content) } }
                    }
                }
            }
        }
        ui.waitForIdle()
        Thread.sleep(700)
    }

    private fun capture(name: String) = TestSnapshots.capture(ui, "release-" + name)

    @Test
    fun captureReadme() {
        check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone")) {
            "README capture only runs on a dedicated emulator"
        }
        ui.waitUntil(60000) { AssistantState.ready && DshaFonts.ready }
        ui.runOnUiThread {
            SettingsPreferences.update("background", "solid")
            SettingsPreferences.update("name", "DSHA")
            SettingsPreferences.update("description", "记录想法，也把想法变成作品。")
            resetTransientUiForTest()
            val c = AssistantState.addSession()
            c.title = "给周末留一点空白"
            c.messages.add(ChatEntry("user", "帮我把周末的想法整理成一份轻量计划：散步、读书，再留一点时间做自己的项目。"))
            c.messages.add(
                ChatEntry(
                    "assistant",
                    "## 不赶时间的周末\n\n把安排留得松一些，才有余地发现新的想法。\n\n| 时间 | 安排 |\n| --- | --- |\n| 周六上午 | 沿河散步，顺路买早餐 |\n| 周六下午 | 给自己的项目留两小时 |\n| 周日上午 | 读书，记下三个想法 |\n\n**留白也是计划的一部分。** 其余时间不预先安排。",
                ),
            )
            var usage = ConversationUsage()
            for (i in 0..13) usage =
                usage.record(
                    JSONObject()
                        .put("prompt_tokens", 2400 + i * 350)
                        .put("completion_tokens", 650 + i * 90)
                        .put("prompt_cache_hit_tokens", 900 + i * 160),
                    "DeepSeek V4.1 Flash",
                    day = LocalDate.now().minusDays(i.toLong()).toString(),
                )
            c.usage = usage
            AssistantState.totalTokens = usage.total
            AssistantState.appMode = "work"
            val keys = KeyStore(ui.activity)
            keys.save(
                "demo-not-a-real-secret",
                "DeepSeek · 日常",
                address = "https://api.example.com",
            )
            AssistantState.credentials.clear()
            AssistantState.credentials.addAll(keys.list())
            AssistantState.policy = ModelConnections(ui.activity).load(keys.list())
            ui.activity.setContent { MenuOverlayHost { FishApp() } }
        }
        ui.waitForIdle()
        Thread.sleep(900)
        capture("work")
        screen { SettingsScreen(entry = "personal", onCreatePlugin = {}, back = {}) }
        capture("usage")
        screen { SettingsScreen(entry = "keys", onCreatePlugin = {}, back = {}) }
        capture("api")
        screen { SettingsScreen(entry = "sandbox", onCreatePlugin = {}, back = {}) }
        ui.onNodeWithTag("sandbox-tab-Images").performClick()
        capture("sandbox")
        screen { SettingsScreen(entry = "main", onCreatePlugin = {}, back = {}) }
        capture("settings")
        screen { SettingsScreen(entry = "about", onCreatePlugin = {}, back = {}) }
        capture("about")
        val store = NativeChatService.get(ui.activity).store
        val role = store.tx { store.edit("role", chatJson("name" to "小鲸", "bio" to "一起聊聊今天的新发现")) }
        val room = role.getString("room")
        store.tx {
            store.append(
                room,
                "user",
                JSONArray().put(chatJson("type" to "text", "text" to "今天在回家的路上，看到了一片很好看的晚霞。")),
            )
            store.append(
                room,
                role.getString("id"),
                JSONArray().put(chatJson("type" to "text", "text" to "像是一天结束前的小小礼物。你有停下来多看一会儿吗？")),
            )
            store.append(
                room,
                "user",
                JSONArray().put(chatJson("type" to "text", "text" to "有，顺便决定周末去河边走一走。")),
            )
            store.append(
                room,
                role.getString("id"),
                JSONArray()
                    .put(chatJson("type" to "text", "text" to "那就把天气和心情都装进周末。记得带水，也留一点时间慢慢走。")),
            )
        }
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        lateinit var client: RoleChatClient
        ui.runOnUiThread {
            client = RoleChatClient(ui.activity, scope)
            client.open(room)
        }
        runBlocking { client.refresh() }
        screen {
            CompositionLocalProvider(LocalRoleChat provides client) { RoleChatScreen(true, {}) }
        }
        capture("chat")
        screen {
            CompositionLocalProvider(LocalRoleChat provides client) { RoleCreatePage({}, {}) }
        }
        capture("create-role")
        ui.runOnUiThread {
            client.close()
            job.cancel()
        }
    }
}
