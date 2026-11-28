package dev.deepseek.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** All creation, conversation selection and sending use the launcher's native screens. */
class RoleChatFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var model: RoleChatTestModel
    private var connection = ""
    private var roleConnection = ""
    private var profileId = ""

    @org.junit.Before
    fun connectFixture() {
        model = RoleChatTestModel()
        roleConnection =
            KeyStore(ui.activity)
                .save("role-only-test-key", "角色专用", address = model.address + "/role-specific")
        connection =
            KeyStore(ui.activity).save("loopback-test-key", "IM 验收模型", address = model.address)
    }

    @org.junit.After
    fun closeFixture() {
        if (connection.isNotEmpty()) KeyStore(ui.activity).delete(connection)
        if (::model.isInitialized) model.close()
        if (roleConnection.isNotEmpty()) KeyStore(ui.activity).delete(roleConnection)
        if (profileId.isNotEmpty()) ChatProfiles(ui.activity).remove(profileId)
    }

    private fun click(text: String) = ui.onAllNodesWithText(text).onLast().performClick()

    private fun field(label: String, value: String) =
        ui.onNodeWithTag("field-" + label).performScrollTo().performTextReplacement(value)

    private fun visible(text: String) =
        ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun state(): JSONObject {
        val p = ui.activity.getSharedPreferences("role-chat-client", 0)
        return JSONObject(p.getString("state.local", "{}")!!)
    }

    private fun openRoom(id: String) {
        ui.onNodeWithTag("im-room-list").performScrollToNode(hasTestTag("chat-row-" + id))
        ui.onNodeWithTag("chat-row-" + id).performClick()
    }

    private fun pickMode(mode: String) {
        ui.onNodeWithTag("drawer-mode").performClick()
        ui.waitUntil(6000) { visible(if (mode == "Chat") "角色与群聊" else "手机与终端工具") }
        click(mode)
    }

    @Test
    fun sameTemplateAccountsAndNativeConversation() {
        ui.waitUntil(30000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
        }
        val old = AssistantState.selectedId
        val name = "流萤"
        val template = "星海 " + System.currentTimeMillis().toString().takeLast(6)
        ui.onNodeWithContentDescription("会话列表").performClick()
        pickMode("Chat")
        if (
            ui.activity.getSharedPreferences("role-chat-client", 0).getString("active", "local") !=
                "local"
        ) {
            ui.runOnUiThread { MainActivity.chatRequested.value = "local" to "" }
            ui.waitUntil(10000) {
                ui.onAllNodesWithContentDescription("聊天列表").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("聊天列表").performClick()
        }
        ui.waitUntil(45000) { state().has("service") }
        profileId =
            roleConfigurationFixture(
                    ui.activity,
                    template,
                    "列车要出发了。",
                    connection + "::" + ApiModels.FLASH,
                )
                .getString("id")
        ui.onNodeWithText("全部").performClick()
        ui.onNodeWithTag("create-role").performClick()
        ui.waitUntil(10000) { visible("选择配置") }
        ui.onNodeWithText("新建人格").assertDoesNotExist()
        click("选择配置")
        click(template)
        field("昵称", name)
        ui.onNodeWithTag("create-role-submit").performScrollTo().performClick()
        ui.waitUntil(15000) { visible("列车要出发了。") }
        val a = state().items("roles").last().getString("id")
        ui.onNodeWithTag("im-input").performTextInput("记住蓝色车票")
        ui.onNodeWithTag("chat-island").assertExists()
        for (label in listOf("附件和互动", "切换语音", "表情包")) {
            ui.onNode(
                    hasContentDescription(label) and
                        hasClickAction() and
                        hasAnyAncestor(hasTestTag("chat-island")),
                )
                .assertIsDisplayed()
        }
        ui.onNodeWithTag("toolbox", true).assertDoesNotExist()
        ui.onNodeWithTag("model-control", true).assertDoesNotExist()
        ui.onNodeWithTag("composer-preview-toggle", true).assertDoesNotExist()
        ui.onNodeWithTag("chat-title").assertTextEquals(name)
        ui.onNodeWithContentDescription("聊天模型与角色配置").assertDoesNotExist()
        ui.onNodeWithTag("toolbar-Terminal", true).assertDoesNotExist()
        ui.onNodeWithContentDescription("执行权限").assertDoesNotExist()
        ui.onNodeWithTag("im-send").performClick()
        ui.waitUntil(20000) { visible("记住了，我们检票时再用。") }
        assertTrue(model.requests.last().toString().contains("记住蓝色车票"))
        ui.onNodeWithContentDescription("聊天列表").performClick()
        ui.onNodeWithTag("create-role").performClick()
        ui.waitUntil(10000) { visible("选择配置") }
        click("选择配置")
        click(template)
        field("昵称", name)
        ui.onNodeWithTag("create-role-submit").performScrollTo().performClick()
        ui.waitUntil(15000) { state().items("roles").last().getString("id") != a }
        val b = state().items("roles").last().getString("id")
        assertNotEquals(a, b)
        ui.onNodeWithTag("im-input").performTextInput("你记得什么")
        ui.onNodeWithTag("im-send").performClick()
        ui.waitUntil(15000) { model.requests.size >= 2 && visible("记住了，我们检票时再用。") }
        assertFalse(model.requests.last().toString().contains("蓝色车票"))
        ui.onNodeWithTag("im-input").performTextInput("给第二位的草稿")
        ui.onNodeWithContentDescription("聊天列表").performClick()
        val privateA = state().items("rooms").first { it.optString("peer") == a }.getString("id")
        ui.onNodeWithContentDescription("搜索内容").performClick()
        ui.onNodeWithTag("drawer-search-field").performTextInput(a.take(12))
        ui.waitUntil(10000) {
            ui.onAllNodesWithTag("drawer-search-result-" + privateA)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        TestSnapshots.capture(ui, "role-search")
        ui.onNodeWithTag("drawer-search-result-" + privateA).performClick()
        ui.waitUntil(12000) { visible("记住蓝色车票") }
        ui.onNodeWithContentDescription("聊天详情").performClick()
        ui.onNodeWithText("进入私聊").assertDoesNotExist()
        ui.onNodeWithText("发起群聊").assertDoesNotExist()
        ui.onNodeWithText("聊天模型").performScrollTo().performClick()
        val ref = roleConnection + "::" + ApiModels.FLASH
        val label =
            ModelConnections(ui.activity)
                .load(KeyStore(ui.activity).list())
                .options(Operation.CHAT)
                .first { it.ref == ref }
                .label
        ui.waitUntil(10000) { visible(label) }
        ui.onNodeWithText(label).performScrollTo().performClick()
        ui.waitUntil(10000) {
            state().items("roles").first { it.getString("id") == a }.optString("model_override") ==
                ref
        }
        assertFalse(state().items("roles").first { it.getString("id") == b }.has("model_override"))
        TestSnapshots.capture(ui, "role-model-profile")
        ui.onAllNodesWithContentDescription("返回").onLast().performClick()
        ui.onNodeWithText("给第二位的草稿").assertDoesNotExist()
        TestSnapshots.capture(ui, "role-im-private")
        ui.onNodeWithContentDescription("聊天列表").performClick()
        ui.onNodeWithText("群聊").performClick()
        ui.onNodeWithText("创建群聊").performClick()
        field("群名", "星海列车")
        val search = ui.onNodeWithTag("group-member-search")
        search.performTextReplacement(b.take(8))
        ui.onNodeWithTag("chat-member-" + b).performClick()
        search.performTextReplacement(a.take(8))
        ui.onNodeWithTag("chat-member-" + a).performClick()
        search.performTextClearance()
        ui.onNode(
                hasTestTag("group-avatar-mosaic") and
                    hasAnyAncestor(hasTestTag("group-avatar-upload")),
                useUnmergedTree = true,
            )
            .assertExists()
        TestSnapshots.capture(ui, "role-group-create")
        ui.onNodeWithText("创建并进入群聊").performScrollTo().performClick()
        ui.waitUntil(15000) {
            ui.onAllNodes(hasTestTag("chat-title") and hasText("星海列车"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        for (id in listOf(b, a)) {
            ui.onNodeWithContentDescription("附件和互动").performClick()
            click("@ 成员")
            ui.onNodeWithTag("mention-" + id).performClick()
        }
        ui.onNodeWithTag("im-input").performTextInput("到站了吗")
        ui.onNodeWithTag("im-input").performImeAction()
        ui.waitUntil(20000) { visible("我也到了，在二号站台见。") }
        assertFalse(model.requests.takeLast(2).toString().contains("蓝色车票"))
        assertTrue(model.requests.last().toString().contains("我先去站台看看"))
        assertFalse(model.chatPaths[model.chatPaths.lastIndex - 1].contains("/role-specific"))
        assertTrue(model.chatPaths.last().contains("/role-specific"))
        ui.activity.runOnUiThread {
            ui.activity
                .getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(ui.activity.window.decorView.windowToken, 0)
        }
        TestSnapshots.capture(
            ui,
            if (
                ui.activity.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            )
                "role-im-dark"
            else "role-im-group",
        )
        ui.onNodeWithContentDescription("聊天列表").performClick()
        ui.onNodeWithTag("im-room-list").performScrollToIndex(0)
        TestSnapshots.capture(ui, "role-im-drawer")
        val privateB = state().items("rooms").first { it.optString("peer") == b }.getString("id")
        openRoom(privateB)
        ui.onNodeWithTag("im-input").assertTextContains("给第二位的草稿")
        ui.onNodeWithContentDescription("聊天列表").performClick()
        pickMode("Work")
        assertEquals(old, AssistantState.selectedId)
        ui.onNodeWithTag("drawer-new-chat").assertIsDisplayed()
        val manager = ui.activity.getSystemService(android.app.NotificationManager::class.java)
        val automation =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= 33)
            automation.grantRuntimePermission(
                ui.activity.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS,
            )
        ChatNotifications.show(ui.activity, "local", privateA, "流萤", "列车到了")
        ui.waitUntil(10000) { manager.activeNotifications.any { it.tag == "local/$privateA" } }
        val notification = manager.activeNotifications.first { it.tag == "local/$privateA" }
        notification.notification.contentIntent.send()
        ui.waitUntil(12000) { visible("记住蓝色车票") && AssistantState.appMode == "chat" }
        ui.onNodeWithTag("im-input").assertIsDisplayed()
        manager.cancel(notification.tag, notification.id)
        ui.activity.startActivity(
            android.content
                .Intent(ui.activity, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("sessionId", old),
        )
        ui.waitUntil(12000) { AssistantState.appMode == "work" && AssistantState.selectedId == old }
    }
}
