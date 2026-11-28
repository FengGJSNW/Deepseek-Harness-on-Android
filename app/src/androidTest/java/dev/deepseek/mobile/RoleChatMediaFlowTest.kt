package dev.deepseek.mobile

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RoleChatMediaFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val files = mutableListOf<Uri>()
    private val suffix = System.currentTimeMillis().toString().takeLast(7)

    private fun click(text: String) = ui.onAllNodesWithText(text).onLast().performClick()

    private fun openStickerTray() {
        ui.onNode(
                hasContentDescription("表情包") and
                    hasClickAction() and
                    hasAnyAncestor(hasTestTag("chat-island")),
            )
            .performClick()
    }

    private fun exists(text: String): Boolean {
        fun matches(node: AccessibilityNodeInfo): Boolean {
            if (
                node.text?.contains(text) == true || node.contentDescription?.contains(text) == true
            )
                return true
            for (i in 0 until node.childCount) if (node.getChild(i)?.let(::matches) == true)
                return true
            return false
        }
        Thread.sleep(80)
        return inst.uiAutomation.rootInActiveWindow?.let(::matches) == true
    }

    private fun waitFor(text: String) = ui.waitUntil(20000) { exists(text) }

    private fun field(name: String, text: String) {
        ui.waitUntil(12000) {
            ui.onAllNodesWithTag("field-" + name).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag("field-" + name).performScrollTo().performTextReplacement(text)
    }

    private fun save(
        name: String,
        mime: String,
        bytes: ByteArray,
        document: Boolean = false,
    ): String {
        val resolver = inst.targetContext.contentResolver
        val isPhoto = !document && mime.startsWith("image/")
        val collection =
            if (isPhoto) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri =
            resolver.insert(
                collection,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        if (isPhoto) "Pictures/" else "Download/",
                    )
                },
            )!!
        resolver.openOutputStream(uri)!!.use { it.write(bytes) }
        resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null,
        )
        files.add(uri)
        return name
    }

    private fun pickPhoto(multiple: Boolean) {
        val automation = inst.uiAutomation
        automation.serviceInfo =
            automation.serviceInfo.apply {
                flags =
                    flags or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
        var selected = false
        var last = ""
        val until = android.os.SystemClock.elapsedRealtime() + 15000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            val root = automation.rootInActiveWindow
            if (root == null) {
                Thread.sleep(150)
                continue
            }
            if (selected && root.packageName.toString() == inst.targetContext.packageName) return
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            fun collect(node: AccessibilityNodeInfo) {
                nodes += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(::collect)
            }
            collect(root)
            if (root.packageName.toString() != inst.targetContext.packageName) {
                val item = nodes.firstOrNull { n ->
                    val id = n.viewIdResourceName.orEmpty().substringAfterLast('/')
                    val desc = n.contentDescription?.toString().orEmpty().lowercase()
                    id in
                        setOf(
                            "icon_thumbnail",
                            "item_photo",
                            "media_thumbnail",
                            "grid_item_thumbnail",
                            "thumbnail",
                        ) ||
                        desc.startsWith("photo taken") ||
                        desc.startsWith("photo,") ||
                        desc.startsWith("photo taken on")
                }
                val confirm = nodes.firstOrNull { n ->
                    val label = (n.text ?: n.contentDescription)?.toString().orEmpty().lowercase()
                    n.isEnabled &&
                        (label.startsWith("add") ||
                            label.startsWith("done") ||
                            label.startsWith("select (") ||
                            label.startsWith("添加") ||
                            label.startsWith("完成"))
                }
                val action = if (selected && multiple) confirm else item
                if (action != null) {
                    var parent: AccessibilityNodeInfo? = action
                    while (
                        parent != null &&
                            !(parent.isClickable &&
                                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    ) parent = parent.parent
                    if (parent != null) selected = true
                }
                last =
                    nodes
                        .map {
                            listOfNotNull(
                                    it.viewIdResourceName?.substringAfterLast('/'),
                                    it.text,
                                    it.contentDescription,
                                )
                                .joinToString("/")
                        }
                        .filter { it.isNotEmpty() }
                        .joinToString()
                        .takeLast(2200)
            }
            Thread.sleep(220)
        }
        error("System photo picker: selected=$selected $last")
    }

    private fun pickDocument(name: String) {
        val automation = inst.uiAutomation
        automation.serviceInfo =
            automation.serviceInfo.apply {
                flags =
                    flags or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
        var last = ""
        var selected = false
        var navigatedAt = 0L
        var selectedAt = 0L
        val until = android.os.SystemClock.elapsedRealtime() + 20000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            val root = automation.rootInActiveWindow
            if (root == null) {
                Thread.sleep(120)
                continue
            }
            if (selected && root.packageName?.toString() == inst.targetContext.packageName) return
            if (!root.packageName.toString().contains("documentsui")) {
                Thread.sleep(150)
                continue
            }
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            fun collect(node: AccessibilityNodeInfo) {
                nodes += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(::collect)
            }
            collect(root)
            fun tap(node: AccessibilityNodeInfo) {
                var parent: AccessibilityNodeInfo? = node
                while (parent != null) {
                    if (
                        parent.isClickable &&
                            parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    )
                        return
                    parent = parent.parent
                }
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                val t = android.os.SystemClock.uptimeMillis()
                for (action in
                    listOf(
                        android.view.MotionEvent.ACTION_DOWN,
                        android.view.MotionEvent.ACTION_UP,
                    )) {
                    val e =
                        android.view.MotionEvent.obtain(
                            t,
                            android.os.SystemClock.uptimeMillis(),
                            action,
                            bounds.exactCenterX(),
                            bounds.exactCenterY(),
                            0,
                        )
                    e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    automation.injectInputEvent(e, true)
                    e.recycle()
                    Thread.sleep(60)
                }
            }
            val t = android.os.SystemClock.elapsedRealtime()
            val confirm = nodes.firstOrNull {
                it.isEnabled &&
                    (it.viewIdResourceName?.endsWith("/action_menu_open") == true ||
                        (it.text ?: it.contentDescription)?.toString()?.lowercase() in
                            setOf("open", "select", "选择", "打开"))
            }
            val file =
                nodes.firstOrNull { it.text?.toString() == name }
                    ?: nodes.firstOrNull {
                        it.contentDescription?.toString()?.startsWith(name) == true
                    }
            val roots = nodes.firstOrNull { it.viewIdResourceName?.endsWith("/roots_list") == true }
            val downloads = nodes.firstOrNull {
                it.text?.toString() in setOf("Downloads", "下载") &&
                    it.className?.toString()?.endsWith("TextView") == true
            }
            val folder = nodes.firstOrNull { it.text?.toString() == "Download" }
            val menu = nodes.firstOrNull {
                it.contentDescription?.toString() in
                    setOf("Show roots", "Show navigation drawer", "显示根目录")
            }
            when {
                selected && confirm != null -> tap(confirm)
                file != null && t - selectedAt > 1800 -> {
                    tap(file)
                    selected = true
                    selectedAt = t
                }
                file != null -> Unit
                roots != null && downloads != null -> {
                    tap(downloads)
                    navigatedAt = t
                }
                folder != null -> {
                    tap(folder)
                    navigatedAt = t
                }
                menu != null && t - navigatedAt > 1200 -> {
                    tap(menu)
                    navigatedAt = t
                }
            }
            last =
                nodes
                    .map {
                        listOfNotNull(
                                it.viewIdResourceName?.substringAfterLast('/'),
                                it.text,
                                it.contentDescription,
                            )
                            .joinToString("/")
                    }
                    .filter { it.isNotEmpty() }
                    .joinToString()
                    .takeLast(1600)
            Thread.sleep(260)
        }
        error("Document picker for $name selected=$selected $last")
    }

    private fun drawer() {
        ui.onNodeWithContentDescription("聊天列表").performClick()
    }

    private fun startChat() {
        ui.waitUntil(30000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
        }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithTag("drawer-mode").performClick()
        click("Chat")
        waitFor("创建角色")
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
    }

    private fun register(
        name: String,
        avatar: String? = null,
        model: String? = null,
        external: Boolean = false,
    ) {
        val profile = roleConfigurationFixture(ui.activity, name, "欢迎上车。", model)
        fixtureProfiles.add(profile.getString("id"))
        click("创建角色")
        waitFor("选择配置")
        ui.onNodeWithText("新建人格").assertDoesNotExist()
        click("选择配置")
        click(name)
        field("昵称", name)
        if (avatar != null) {
            click("选择头像")
            pickPhoto(false)
        }
        ui.onNodeWithTag("create-role-submit").performScrollTo().performClick()
        waitFor("欢迎上车。")
        if (external) {
            // External transport tests do not depend on the former persona registration wizard.
            val store = NativeChatService.get(ui.activity).store
            store.tx { store.exec("UPDATE roles SET external=1 WHERE name=?", name) }
        }
    }

    private fun hello() {
        ui.onNodeWithTag("im-input").performTextInput("/helloworld")
        ui.onNodeWithTag("im-send")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("Hello, 用户")
    }

    private lateinit var modelServer: RoleChatTestModel
    private var modelConnection = ""
    private val fixtureProfiles = mutableListOf<String>()

    private fun modelRef(): String {
        modelServer = RoleChatTestModel()
        modelConnection =
            KeyStore(ui.activity).save("loopback-test-key", "媒体验收", address = modelServer.address)
        return modelConnection + "::" + ApiModels.FLASH
    }

    @org.junit.After
    fun cleanup() {
        if (::modelServer.isInitialized) modelServer.close()
        if (modelConnection.isNotEmpty()) KeyStore(inst.targetContext).delete(modelConnection)
        files.forEach { inst.targetContext.contentResolver.delete(it, null, null) }
        fixtureProfiles.forEach { ChatProfiles(inst.targetContext).remove(it) }
    }

    @Test
    fun settingsPhotoAppearsOnExistingChatMessages() {
        startChat()
        val original = SettingsPreferences.avatar
        val image =
            ByteArrayOutputStream().use { stream ->
                val bmp =
                    android.graphics.Bitmap.createBitmap(
                        96,
                        96,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                bmp.eraseColor(android.graphics.Color.rgb(28, 168, 88))
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
                bmp.recycle()
                stream.toByteArray()
            }
        save("profile-$suffix.png", "image/png", image)
        val nickname = "验收回声 " + suffix
        register(nickname, model = modelRef())
        hello()
        val room =
            inst.targetContext
                .getSharedPreferences("role-chat-client", 0)
                .getString("room.local", "")!!
        try {
            drawer()
            ui.onNodeWithContentDescription("设置").performClick()
            ui.onNodeWithContentDescription("更换用户头像").performScrollTo().performClick()
            pickPhoto(false)
            ui.waitUntil(10000) {
                SettingsPreferences.avatar.isNotBlank() && SettingsPreferences.avatar != original
            }
            val chosen = SettingsPreferences.avatar
            assertTrue(
                inst.targetContext.contentResolver.persistedUriPermissions.any {
                    it.uri.toString() == chosen && it.isReadPermission
                },
            )
            fun checkAvatar(node: SemanticsNodeInteraction) {
                ui.waitUntil(10000) {
                    val pixels =
                        try {
                            node.captureToImage().toPixelMap()
                        } catch (error: Exception) {
                            // After switching windows the emulator may not have presented a frame
                            // yet.
                            val transient =
                                listOf(
                                    android.view.PixelCopy.ERROR_TIMEOUT,
                                    android.view.PixelCopy.ERROR_SOURCE_NO_DATA,
                                )
                            if (
                                transient.none {
                                    error.message == "PixelCopy failed with result $it!"
                                }
                            )
                                throw error
                            return@waitUntil false
                        }
                    val center = pixels[pixels.width / 2, pixels.height / 2]
                    val corner = pixels[0, 0]
                    center.green > .60f &&
                        center.red < .19f &&
                        (corner.red > .3f || corner.alpha < .5f)
                }
            }
            checkAvatar(
                ui.onNode(
                    hasTestTag("user-profile-avatar") and
                        hasAnyAncestor(hasContentDescription("更换用户头像")),
                    useUnmergedTree = true,
                ),
            )
            ui.onAllNodesWithContentDescription("返回").onLast().performClick()
            ui.onNodeWithTag("im-room-list").performScrollToNode(hasTestTag("chat-row-" + room))
            ui.onNodeWithTag("chat-row-" + room).performClick()
            waitFor("Hello, 用户")
            val timelineAvatar =
                hasTestTag("user-profile-avatar") and hasAnyAncestor(hasTestTag("role-chat-screen"))
            checkAvatar(ui.onNode(timelineAvatar, useUnmergedTree = true))
            TestSnapshots.capture(ui, "role-user-photo")
            drawer()
            val second = "搭档 " + suffix
            register(second)
            drawer()
            fun state() =
                JSONObject(
                    inst.targetContext
                        .getSharedPreferences("role-chat-client", 0)
                        .getString("state.local", "{}")!!,
                )
            val roles = state().items("roles")
            ui.onNodeWithText("群聊").performClick()
            ui.onNodeWithText("创建群聊").performClick()
            for (label in listOf(nickname, second)) {
                val id = roles.first { it.optString("name") == label }.getString("id")
                ui.onNodeWithTag("group-member-search").performTextReplacement(id)
                ui.onNodeWithTag("chat-member-" + id).performClick()
            }
            ui.onNodeWithText("创建并进入群聊").performScrollTo().performClick()
            val groupName = nickname + "、" + second
            ui.waitUntil(14000) { state().items("rooms").any { it.optString("name") == groupName } }
            val groupId =
                state().items("rooms").first { it.optString("name") == groupName }.getString("id")
            fun group() = state().items("rooms").first { it.getString("id") == groupId }
            ui.onNodeWithTag("im-input").performTextInput("群里也使用我的圆形头像")
            ui.onNodeWithTag("im-send").performClick()
            waitFor("群里也使用我的圆形头像")
            checkAvatar(
                ui.onNode(
                    hasTestTag("user-profile-avatar") and
                        hasAnyAncestor(hasTestTag("role-chat-screen")),
                    useUnmergedTree = true,
                ),
            )
            ui.onNodeWithContentDescription("聊天详情").performClick()
            ui.onNodeWithText("群成员 · 3").assertExists()
            ui.onNode(
                    hasTestTag("group-avatar-mosaic") and
                        hasAnyAncestor(hasTestTag("chat-detail-page")),
                    useUnmergedTree = true,
                )
                .assertExists()
            TestSnapshots.capture(ui, "role-members")
            ui.onNodeWithText("管理成员与接话方式").performScrollTo().performClick()
            ui.onNodeWithTag("group-avatar-upload").performClick()
            pickPhoto(false)
            ui.waitUntil(12000) {
                ui.onAllNodesWithText("使用成员拼图").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("保存群资料").performScrollTo().performClick()
            ui.waitUntil(12000) { group().optString("avatar").length == 64 }
            assertEquals(chosen, SettingsPreferences.avatar)
        } finally {
            ui.runOnUiThread { SettingsPreferences.update("avatar", original) }
        }
    }

    @Test
    fun nativeUploadsVoiceAndPlayback() {
        startChat()
        val avatar =
            save(
                "photo-$suffix.png",
                "image/png",
                ByteArrayOutputStream().let { out ->
                    val b =
                        android.graphics.Bitmap.createBitmap(
                            40,
                            40,
                            android.graphics.Bitmap.Config.ARGB_8888,
                        )
                    b.eraseColor(android.graphics.Color.rgb(58, 126, 106))
                    b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                    b.recycle()
                    out.toByteArray()
                },
            )
        register("验收回声 " + suffix, avatar, modelRef())
        hello()
        ui.onNodeWithContentDescription("附件和互动").performClick()
        click("相册")
        pickPhoto(true)
        waitFor(" ×")
        ui.onNodeWithTag("im-send")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("收到原件")
        ui.waitUntil(12000) {
            ui.onAllNodesWithContentDescription("图片预览").fetchSemanticsNodes().size >= 2
        }
        ui.onAllNodesWithContentDescription("图片预览")
            .onLast()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(8000) {
            ui.onAllNodesWithContentDescription("大图").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("大图").assertIsDisplayed()
        ui.onNodeWithText("关闭大图")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("大图").fetchSemanticsNodes().isEmpty()
        }
        val filename = save("notes-$suffix.txt", "text/plain", "车次资料".toByteArray())
        ui.onNodeWithContentDescription("附件和互动").performClick()
        click("文件")
        pickDocument(filename)
        waitFor(" ×")
        ui.onNodeWithTag("im-send")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val prefs = inst.targetContext.getSharedPreferences("role-chat-client", 0)
        val room = prefs.getString("room.local", "")!!
        fun fileMessages() =
            org.json
                .JSONArray(prefs.getString("history.local.$room", "[]"))
                .completionObjects()
                .filter { msg ->
                    msg.items("parts").any { it.optString("name") == filename }
                }
        ui.waitUntil(20000) { fileMessages().map { it.getString("author") }.distinct().size == 2 }
        val timeline =
            ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("role-chat-screen")))
        val files = fileMessages()
        for (msg in files) {
            timeline.performScrollToNode(hasTestTag("bubble-" + msg.getString("id")))
            ui.onNode(
                    hasText(filename, substring = true) and
                        hasAnyAncestor(hasTestTag("bubble-" + msg.getString("id"))),
                )
                .assertIsDisplayed()
        }
        val received = files.single { it.getString("author") != "user" }
        val resolver = java.util.concurrent.atomic.AtomicReference<android.content.Intent>()
        val monitor =
            object : android.app.Instrumentation.ActivityMonitor() {
                override fun onStartActivity(
                    intent: android.content.Intent,
                ): android.app.Instrumentation.ActivityResult? {
                    if (intent.action == android.content.Intent.ACTION_CHOOSER)
                        resolver.set(intent.getParcelableExtra(android.content.Intent.EXTRA_INTENT))
                    return null
                }
            }
        inst.addMonitor(monitor)
        try {
            ui.onNode(
                    hasText(filename, substring = true) and
                        hasAnyAncestor(hasTestTag("bubble-" + received.getString("id"))),
                )
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            ui.waitUntil(8000) { resolver.get() != null }
            val view = resolver.get()
            org.junit.Assert.assertEquals(android.content.Intent.ACTION_VIEW, view.action)
            org.junit.Assert.assertEquals("text/plain", view.type)
            org.junit.Assert.assertTrue(
                view.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
            )
            org.junit.Assert.assertEquals(
                "车次资料",
                inst.targetContext.contentResolver
                    .openInputStream(view.data!!)!!
                    .bufferedReader()
                    .use {
                        it.readText()
                    },
            )
            ui.waitUntil(6000) {
                inst.uiAutomation.rootInActiveWindow?.packageName?.toString()?.let {
                    it != inst.targetContext.packageName
                } == true
            }
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            ui.waitUntil(6000) {
                inst.uiAutomation.rootInActiveWindow?.packageName?.toString() ==
                    inst.targetContext.packageName
            }
        } finally {
            inst.removeMonitor(monitor)
        }
        inst.uiAutomation.grantRuntimePermission(
            inst.targetContext.packageName,
            android.Manifest.permission.RECORD_AUDIO,
        )
        ui.onNodeWithContentDescription("切换语音").performClick()
        val record = ui.onNodeWithTag("im-record")
        record.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val cancelVoice =
            record
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
                .single { it.label == "取消录音" }
        ui.runOnIdle { org.junit.Assert.assertTrue(cancelVoice.action()) }
        record.assertTextEquals("按住说话")
        record.performTouchInput { down(center) }
        Thread.sleep(750)
        val swipe = ui.activity.resources.displayMetrics.density * 92
        ui.onNodeWithTag("im-record").performTouchInput {
            moveBy(androidx.compose.ui.geometry.Offset(0f, -swipe))
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("松开取消").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("im-record").performTouchInput { up() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("按住说话").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("▶ 播放语音").assertDoesNotExist()
        ui.onNodeWithText("按住说话").performTouchInput { down(center) }
        Thread.sleep(2400)
        ui.onNodeWithTag("im-record").performTouchInput { up() }
        ui.waitUntil(18000) { ui.onAllNodesWithText("▶ 播放语音").fetchSemanticsNodes().size >= 2 }
        ui.onAllNodesWithText("▶ 播放语音")
            .onLast()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(5000) { ui.onAllNodesWithText("■ 停止播放").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(12000) { ui.onAllNodesWithText("■ 停止播放").fetchSemanticsNodes().isEmpty() }
        TestSnapshots.capture(ui, "role-im-media")
    }

    @Test
    fun cameraAttachmentRoundTrip() {
        val cameraIntent = android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
        val cameraPkg =
            inst.targetContext.packageManager
                .resolveActivity(cameraIntent, 0)
                ?.activityInfo
                ?.packageName
        org.junit.Assume.assumeTrue("System camera required", cameraPkg != null)
        startChat()
        register("验收回声 " + suffix, model = modelRef())
        ui.onNodeWithContentDescription("附件和互动").performClick()
        ui.onNodeWithText("相机")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val automation = inst.uiAutomation
        automation.serviceInfo =
            automation.serviceInfo.apply {
                flags =
                    flags or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
        val until = android.os.SystemClock.elapsedRealtime() + 20000
        var took = false
        var last = ""
        while (android.os.SystemClock.elapsedRealtime() < until) {
            val root = automation.rootInActiveWindow
            if (root == null) {
                Thread.sleep(150)
                continue
            }
            if (root.packageName?.toString() == inst.targetContext.packageName) {
                if (took) break
                Thread.sleep(180)
                continue
            }
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            fun walk(n: AccessibilityNodeInfo) {
                nodes += n
                for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
            }
            walk(root)
            val intro = nodes.firstOrNull {
                it.isEnabled &&
                    it.text?.toString()?.lowercase() in
                        setOf("next", "got it", "下一步", "知道了", "while using the app", "仅在使用期间允许")
            }
            val permission = nodes.firstOrNull {
                it.viewIdResourceName.orEmpty().endsWith("/permission_allow_foreground_only_button")
            }
            if (
                permission != null && permission.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                Thread.sleep(350)
                continue
            }
            if (intro != null && intro.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Thread.sleep(400)
                continue
            }
            val button = nodes.firstOrNull { node ->
                val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
                val label = (node.contentDescription ?: node.text)?.toString().orEmpty().lowercase()
                if (took)
                    id in setOf("done_button", "review_done", "confirm_button") ||
                        label in setOf("done", "confirm", "完成", "确定")
                else
                    id in setOf("shutter_button", "photo_capture_button") ||
                        label in setOf("take photo", "take picture", "capture", "拍照")
            }
            if (
                button != null &&
                    button.isEnabled &&
                    button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            )
                took = true
            last =
                nodes
                    .mapNotNull {
                        (it.contentDescription ?: it.text ?: it.viewIdResourceName)?.toString()
                    }
                    .joinToString()
                    .takeLast(1000)
            Thread.sleep(380)
        }
        org.junit.Assert.assertTrue(last, took)
        waitFor(" ×")
        ui.onNodeWithTag("im-send")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("收到原件")
        ui.waitUntil(12000) {
            ui.onAllNodesWithContentDescription("图片预览").fetchSemanticsNodes().size >= 2
        }
    }

    @Test
    fun roleProfileAndEditorsUseSharedControls() {
        startChat()
        register("资料验收 " + suffix)
        ui.onNodeWithContentDescription("聊天详情").performClick()
        ui.onNodeWithTag("chat-detail-page").assertIsDisplayed()
        TestSnapshots.capture(ui, "0901-role-profile")
        ui.onNodeWithText("编辑资料").performScrollTo().performClick()
        ui.onNodeWithTag("field-昵称").assertExists()
        TestSnapshots.capture(ui, "0901-role-editor")
        ui.onNodeWithContentDescription("关闭面板").performClick()
        ui.onNodeWithText("聊天模型").performScrollTo().performClick()
        TestSnapshots.capture(ui, "0901-role-model")
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("私聊记忆").performScrollTo().performClick()
        ui.onNodeWithText("长按私聊消息可以保存记忆。").assertExists()
        TestSnapshots.capture(ui, "0901-role-memory")
    }

    @Test
    fun externalAstrBotThroughRoleProfile() {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("astrUrl")
        org.junit.Assume.assumeNotNull(url)
        startChat()
        register("AstrBot " + suffix, external = true)
        ui.onNodeWithContentDescription("聊天详情").performClick()
        ui.onNodeWithTag("chat-detail-page").assertIsDisplayed()
        TestSnapshots.capture(ui, "native-profile")
        ui.onNodeWithText("OneBot 连接").performScrollTo().performClick()
        field("AstrBot 反向 WebSocket 地址", url!!)
        ui.onNodeWithText("Bot 独立令牌").performTextInput(args.getString("astrToken")!!)
        click("保存连接")
        waitFor("已连接")
        ui.onNodeWithContentDescription("关闭面板").performClick()
        ui.onNodeWithContentDescription("返回").performClick()
        hello()
        val service = NativeChatService.get(ui.activity)
        val s = service.store
        val bot = s.get("SELECT id,template FROM roles WHERE name=?", "AstrBot " + suffix)
        val guest =
            JSONObject(
                    service
                        .request(
                            "role",
                            chatJson(
                                    "template" to bot.getString("template"),
                                    "name" to "旁听 " + suffix,
                                    "external" to true,
                                )
                                .toString()
                                .toByteArray(),
                            "",
                            "",
                        )
                        .toString(Charsets.UTF_8),
                )
                .getString("id")
        drawer()
        ui.onNodeWithText("群聊").performClick()
        ui.onNodeWithText("创建群聊").performClick()
        field("群名", "AstrBot 群 " + suffix)
        for (id in listOf(bot.getString("id"), guest)) {
            ui.onNodeWithTag("group-member-search").performTextReplacement(id.take(8))
            ui.onNodeWithTag("chat-member-" + id).performClick()
        }
        ui.onNodeWithText("创建并进入群聊").performScrollTo().performClick()
        waitFor("AstrBot 群 " + suffix)
        ui.onNodeWithContentDescription("附件和互动").performClick()
        click("@ 成员")
        ui.onNodeWithTag("mention-" + bot.getString("id")).performClick()
        ui.onNodeWithTag("im-input").performTextInput("/helloworld")
        ui.onNodeWithTag("im-input").performImeAction()
        waitFor("Hello, 用户")
        val group =
            s.get("SELECT id FROM rooms WHERE name=?", "AstrBot 群 " + suffix).getString("id")
        assertTrue(
            s.rows("SELECT * FROM messages WHERE author=? AND room=?", bot.getString("id"), group)
                .any { it.optString("parts").contains("Hello, 用户") },
        )
        ui.onNodeWithContentDescription("附件和互动").performClick()
        click("@ 成员")
        ui.onNodeWithTag("mention-" + bot.getString("id")).performClick()
        ui.onNodeWithTag("im-input").performTextInput("/dsha_test_image")
        ui.onNodeWithTag("im-input").performImeAction()
        waitFor("AstrBot 图片回执")
        ui.waitUntil(12000) {
            ui.onAllNodesWithContentDescription("图片预览").fetchSemanticsNodes().isNotEmpty()
        }
        val attachments =
            s.rows(
                    "SELECT parts FROM messages WHERE room=? AND author=?",
                    group,
                    bot.getString("id"),
                )
                .flatMap {
                    val segments = org.json.JSONArray(it.getString("parts"))
                    (0 until segments.length()).map(segments::getJSONObject)
                }
        val image = attachments.single { it.optString("type") == "image" }
        assertEquals("image/png", image.getString("mime"))
        assertTrue(s.blob(image.getString("id")).length() > 100)
        TestSnapshots.capture(ui, "native-astrbot")
    }

    @Test
    fun withdrawalLeavesTheFirstDeadlineAndNeverReachesTheModel() {
        startChat()
        register("撤回验收 " + suffix, model = modelRef())
        val service = NativeChatService.get(checkNotNull(MainActivity.current))
        val store = service.store
        val room =
            store
                .get(
                    "SELECT id FROM rooms WHERE peer=(SELECT id FROM roles WHERE name=?)",
                    "撤回验收 " + suffix,
                )
                .getString("id")
        fun request(path: String, data: JSONObject) =
            service.request(path, data.toString().toByteArray(), "", "")
        fun send(id: String, text: String) =
            request(
                "send",
                chatJson(
                    "room" to room,
                    "id" to id,
                    "parts" to org.json.JSONArray().put(textPart(text)),
                ),
            )
        val removed = chatId()
        val retained = chatId()
        val before = System.currentTimeMillis()
        send(removed, "不可交给模型的撤回内容")
        val due = store.message(removed).getLong("pendingUntil")
        assertTrue(due - before in 5000..10200)
        Thread.sleep(180)
        send(retained, "保留的下一条")
        assertEquals(due, store.message(retained).getLong("pendingUntil"))
        assertTrue(modelServer.requests.isEmpty())
        request("withdraw", chatJson("room" to room, "id" to removed))
        assertEquals("withdrawn", store.message(removed).getString("status"))
        assertEquals(0, store.message(removed).getJSONArray("parts").length())
        assertTrue(store.rows("SELECT * FROM reception WHERE event=?", removed).isEmpty())
        assertEquals(due, store.message(retained).getLong("pendingUntil"))
        ui.waitUntil(18000) { modelServer.requests.isNotEmpty() }
        assertTrue(System.currentTimeMillis() >= due)
        assertFalse(modelServer.requests.single().toString().contains("不可交给模型的撤回内容"))
        assertTrue(modelServer.requests.single().toString().contains("保留的下一条"))
        assertTrue(
            runCatching { request("withdraw", chatJson("room" to room, "id" to retained)) }
                .isFailure,
        )
        assertTrue(store.rows("SELECT * FROM turns WHERE event=?", removed).isEmpty())
        assertEquals(
            listOf(retained),
            org.json
                .JSONArray(
                    store.get("SELECT v FROM meta WHERE k=?", "batch:" + retained).getString("v"),
                )
                .let { ids -> (0 until ids.length()).map { ids.getString(it) } },
        )
    }

    @Test
    fun randomWindowAndForwardedSticker() {
        startChat()
        register("验收回声 " + suffix, model = modelRef())
        val service = NativeChatService.get(ui.activity)
        val store = service.store
        val room =
            store
                .get(
                    "SELECT id FROM rooms WHERE peer=(SELECT id FROM roles WHERE name=?)",
                    "验收回声 " + suffix,
                )
                .getString("id")
        val author = store.room(room).getString("peer")
        val sticker =
            store.upload(
                android.util.Base64.decode(
                    "R0lGODlhBAAEAIEAAEFv1wAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAFgAAACwAAAAABAAEAAAICQABCBxIsCCAgAAh+QQBFgABACwAAAAABAAEAIFQr2kAAAAAAAAAAAAICQABCBxIsCCAgAA7",
                    0,
                ),
                "tiny.gif",
                "image/gif",
            )
        val first = chatId()
        val second = chatId()
        fun send(id: String, part: org.json.JSONObject) {
            service.request(
                "send",
                chatJson("room" to room, "id" to id, "parts" to org.json.JSONArray().put(part))
                    .toString()
                    .toByteArray(),
                "",
                "",
            )
        }
        send(first, textPart("第一条"))
        send(second, chatJson("type" to "sticker", "id" to sticker.getString("id")))
        ui.waitUntil(20000) {
            store
                .rows("SELECT id FROM messages WHERE author=? AND origin=?", author, second)
                .count { store.message(it.getString("id")).optString("status") == "sent" } == 2
        }
        org.junit.Assert.assertEquals(1, modelServer.requests.size)
        org.junit.Assert.assertTrue(modelServer.requests.single().toString().contains("第一条"))
        org.junit.Assert.assertEquals(
            0,
            store.rows("SELECT * FROM turns WHERE event=?", first).size,
        )
        ui.waitUntil(8000) {
            ui.onAllNodesWithTag("chat-sticker", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        ui.onAllNodesWithTag("chat-sticker", useUnmergedTree = true)
            .onLast()
            .assertWidthIsEqualTo(80.dp)
        TestSnapshots.capture(ui, "native-sticker")
        val firstBubble = ui.onNodeWithTag("bubble-" + first)
        firstBubble.performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.OnLongClick,
        )
        ui.onNodeWithText("复制文字").performClick()
        ui.runOnIdle {
            val clipboard =
                ui.activity.getSystemService(android.content.ClipboardManager::class.java)
            assertEquals("第一条", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        }
        firstBubble.performTouchInput { longClick() }
        ui.onNodeWithText("合并转发").performClick()
        ui.onNodeWithTag("forward-source-" + second).performClick()
        ui.onNodeWithText("转发已选 2 条").performClick()
        ui.onAllNodesWithText("验收回声 " + suffix).onLast().performClick()
        waitFor("合并的聊天记录")
        ui.onNodeWithText("合并的聊天记录").performClick()
        ui.onNodeWithTag("chat-detail-page").assertIsDisplayed()
        TestSnapshots.capture(ui, "native-forward")
    }

    @Test
    fun knowledgeModelsUseSavedConnections() {
        val id = modelRef().substringBefore("::")
        val pref = ui.activity.getSharedPreferences("knowledge-models", 0)
        val previous = pref.all.toMap()
        try {
            pref
                .edit()
                .putString("embedding.model", "fixture-embed")
                .putString("embedding.connection", id)
                .putString("rerank.model", "fixture-rank")
                .putString("rerank.connection", id)
                .commit()
            val knowledge = ChatKnowledge(ui.activity, NativeChatService.get(ui.activity).store)
            val items =
                listOf(
                    chatJson("text" to "列车经停车站", "source" to "时刻表"),
                    chatJson("text" to "餐食供应", "source" to "菜单"),
                )
            repeat(2) {
                assertEquals("时刻表", knowledge.select("列车", items).single().getString("source"))
            }
            assertEquals(4, modelServer.retrievalPaths.count { it.endsWith("/embeddings") })
            assertEquals(2, modelServer.retrievalPaths.count { it.endsWith("/rerank") })
            startChat()
            ui.onNodeWithContentDescription("设置").performClick()
            ui.onNodeWithText("模型管理").performScrollTo().performClick()
            ui.onNodeWithText("嵌入模型").assertExists()
            ui.onNodeWithText("fixture-rank").assertExists()
            TestSnapshots.capture(ui, "native-models")
        } finally {
            pref
                .edit()
                .apply {
                    for (kind in listOf("embedding", "rerank")) for (field in
                        listOf("connection", "model")) {
                        val k = kind + "." + field
                        putString(k, previous[k] as? String)
                    }
                }
                .commit()
        }
    }

    @Test
    fun drawerFiltersRoomsAndSearchesAcrossTabs() {
        startChat()
        val first = "侧栏乘客 " + suffix
        val second = "侧栏向导 " + suffix
        val groupName = "侧栏群 " + suffix
        register(first)
        drawer()
        register(second)
        drawer()
        val db = NativeChatService.get(ui.activity).store
        val roles = db.state().items("roles")
        val privateRoom =
            db.state().items("rooms").single { it.optString("name") == first }.getString("id")
        ui.onNodeWithText("群聊").performClick()
        ui.onNodeWithText("创建群聊").performClick()
        field("群名", groupName)
        for (name in listOf(first, second)) {
            val id = roles.single { it.getString("name") == name }.getString("id")
            ui.onNodeWithTag("group-member-search").performTextReplacement(id)
            ui.onNodeWithTag("chat-member-" + id).performClick()
        }
        ui.onNodeWithText("创建并进入群聊").performScrollTo().performClick()
        ui.waitUntil(12000) {
            ui.onAllNodes(hasTestTag("chat-title") and hasText(groupName))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val group =
            db.state().items("rooms").single { it.optString("name") == groupName }.getString("id")
        drawer()
        fun tab(label: String) =
            ui.onNode(hasText(label) and hasAnyAncestor(hasTestTag("room-filters")))
        fun reveal(id: String): SemanticsNodeInteraction {
            ui.onNodeWithTag("im-room-list").performScrollToNode(hasTestTag("chat-row-" + id))
            return ui.onNodeWithTag("chat-row-" + id)
        }
        tab("群聊").assertIsSelected()
        tab("全部").performClick().assertIsSelected()
        tab("私聊").performClick()
        tab("私聊").assertIsSelected()
        val dm = reveal(privateRoom)
        dm.assertTextContains("欢迎上车。")
        dm.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        ui.onNodeWithText("置顶").performClick()
        ui.waitUntil(10000) {
            db.state()
                .items("rooms")
                .single { it.getString("id") == privateRoom }
                .optInt("pinned") == 1
        }
        ui.onNodeWithTag("chat-row-" + group).assertDoesNotExist()
        tab("群聊").performClick()
        tab("群聊").assertIsSelected()
        reveal(group).assertTextContains(groupName)
        ui.onNodeWithTag("chat-row-" + privateRoom).assertDoesNotExist()
        TestSnapshots.capture(ui, "role-drawer-groups")
        ui.onNodeWithContentDescription("搜索内容").performClick()
        ui.onNodeWithTag("drawer-search-field").performTextInput(first)
        ui.waitUntil(10000) {
            ui.onAllNodesWithTag("drawer-search-result-" + privateRoom)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        ui.onNodeWithTag("drawer-search-result-" + privateRoom).performClick()
        ui.onNodeWithTag("chat-title").assertTextEquals(first)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun stickerTrayUsesSelectionKeepsDraftAndRecordsSentStickers() {
        startChat()
        val name = "表情栏验收 " + suffix
        register(name, model = modelRef())
        val input = ui.onNodeWithTag("im-input")
        val send = ui.onNodeWithTag("im-send")
        val tools = ui.onNodeWithContentDescription("附件和互动")
        val store = NativeChatService.get(ui.activity).store
        val room =
            store
                .get("SELECT r.id FROM rooms r JOIN roles p ON r.peer=p.id WHERE p.name=?", name)
                .getString("id")
        fun sent() =
            store
                .rows("SELECT * FROM messages WHERE room=? AND author='user' ORDER BY seq", room)
                .map { store.unpack(it).items("parts") }
        fun expectSticker(count: Int) {
            ui.waitUntil(15000) { sent().size >= count }
            val parts = sent()
            assertEquals(count, parts.size)
            val sticker = parts.last().single()
            assertEquals("sticker", sticker.getString("type"))
            assertEquals("哦鲸鲸", sticker.getString("name"))
        }
        send.assertIsDisplayed().assertIsNotEnabled()
        val editorBounds = input.fetchSemanticsNode().boundsInRoot
        val toolBounds = tools.fetchSemanticsNode().boundsInRoot
        assertTrue("文字输入与工具应各占一行", editorBounds.bottom <= toolBounds.top + 1f)
        val window = ui.activity.window
        val statusTop = ui.runOnIdle {
            val controller =
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            val dayTheme =
                ui.activity.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK !=
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            assertEquals(dayTheme, controller.isAppearanceLightStatusBars)
            assertEquals(dayTheme, controller.isAppearanceLightNavigationBars)
            androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)!!
                .getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
                )
                .top
        }
        assertTrue(
            ui.onNodeWithContentDescription("聊天列表").fetchSemanticsNode().boundsInWindow.top >=
                statusTop,
        )
        TestSnapshots.capture(ui, "review-chat")

        tools.performClick()
        click("@ 成员")
        ui.onNodeWithText("@$name").performClick()
        input.performTextReplacement("甲需要替换乙")
        input.performTextInputSelection(androidx.compose.ui.text.TextRange(1, 5))
        openStickerTray()
        ui.onNodeWithContentDescription("emoji").assertExists()
        ui.onNodeWithContentDescription("自定义表情包").assertExists()
        val tray = ui.onNodeWithTag("im-sticker-tray").fetchSemanticsNode().boundsInRoot
        val island = ui.onNodeWithTag("chat-island").fetchSemanticsNode().boundsInRoot
        assertTrue(tray.top >= tools.fetchSemanticsNode().boundsInRoot.bottom)
        assertTrue(tray.bottom <= island.bottom + 1)
        input.assertTextEquals("甲需要替换乙")
        ui.onNodeWithContentDescription("鲸鲸").performClick()
        TestSnapshots.capture(ui, "090-sticker-tray")
        click("哦鲸鲸")
        expectSticker(1)
        TestSnapshots.capture(ui, "review-sticker-sent")
        click("最近")
        click("哦鲸鲸")
        expectSticker(2)
        input.assertTextEquals("甲需要替换乙")
        ui.onNodeWithContentDescription("切换到文字输入").performClick()
        input.assertIsFocused()
        ui.onNodeWithTag("im-sticker-tray").assertDoesNotExist()
        send
            .assertIsEnabled()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        try {
            ui.waitUntil(15000) { sent().size == 3 }
        } catch (failure: Throwable) {
            TestSnapshots.capture(ui, "0901-sticker-send-failure")
            val prefs = inst.targetContext.getSharedPreferences("role-chat-client", 0)
            java.io
                .File(inst.targetContext.filesDir, "0901-sticker-send-failure.txt")
                .writeText(
                    prefs.all.filterKeys { it.startsWith("out.") || it.contains(room) }.toString() +
                        "\nMessages: " +
                        sent().toString(),
                )
            throw failure
        }
        val draft = sent().last()
        assertEquals(listOf("at", "text"), draft.map { it.getString("type") })
        assertEquals("甲需要替换乙", draft.last().getString("text"))
        send.assertIsNotEnabled()
        val editable =
            input
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText]
        assertEquals("", editable.text)
    }

    @Test
    fun libraryAndPackSendJpegAndWebpOnTap() {
        startChat()
        val role = "图集验收 " + suffix
        register(role, model = modelRef())
        val store = NativeChatService.get(ui.activity).store
        val room =
            store
                .get("SELECT r.id FROM rooms r JOIN roles p ON r.peer=p.id WHERE p.name=?", role)
                .getString("id")
        val pack = "测试图集"
        val labels = listOf("照片表情" + suffix, "动图库" + suffix)
        val formats =
            listOf(
                android.graphics.Bitmap.CompressFormat.JPEG to "image/jpeg",
                android.graphics.Bitmap.CompressFormat.WEBP_LOSSLESS to "image/webp",
            )
        val ids = mutableListOf<String>()
        try {
            formats.forEachIndexed { index, (format, mime) ->
                val bmp =
                    android.graphics.Bitmap.createBitmap(
                        16,
                        16,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                bmp.eraseColor(
                    android.graphics.Color.rgb(30 + index * 60, suffix.toInt() % 255, 130),
                )
                val bytes =
                    ByteArrayOutputStream().use { out ->
                        bmp.compress(format, 95, out)
                        out.toByteArray()
                    }
                bmp.recycle()
                val file = store.upload(bytes, "图片." + mime.substringAfter('/'), mime)
                ids.add(file.getString("id"))
                store.exec(
                    "INSERT INTO stickers VALUES(?,?,?,?,?,?)",
                    ids.last(),
                    file.getString("hash"),
                    labels[index],
                    "",
                    pack,
                    "",
                )
            }
            openStickerTray()
            ui.onNodeWithContentDescription("自定义表情包").performScrollTo().performClick()
            ui.onNodeWithTag("add-custom-sticker").assertExists()
            click(labels[0])
            ui.onNodeWithText(pack).performScrollTo().performClick()
            click(labels[1])
            fun messages() =
                store
                    .rows(
                        "SELECT * FROM messages WHERE room=? AND author='user' ORDER BY seq",
                        room,
                    )
                    .map { store.unpack(it).items("parts").single() }
            ui.waitUntil(15000) { messages().size >= 2 }
            assertEquals(labels, messages().map { it.getString("name") })
            assertEquals(ids, messages().map { it.getString("id") })
            assertEquals(formats.map { it.second }, messages().map { it.getString("mime") })
            assertTrue(messages().all { it.getString("type") == "sticker" })
            ui.onNodeWithTag("im-send").assertIsNotEnabled()
        } finally {
            ids.forEach { store.exec("DELETE FROM stickers WHERE file=?", it) }
        }
    }

    @Test
    fun largePngFromStickerPicker() {
        startChat()
        register("验收回声 " + suffix, model = modelRef())
        val png =
            ByteArrayOutputStream().use { out ->
                val b =
                    android.graphics.Bitmap.createBitmap(
                        1400,
                        840,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                val canvas = android.graphics.Canvas(b)
                canvas.drawColor(android.graphics.Color.rgb(48, 97, 157))
                val paint =
                    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        textSize = 210f
                    }
                canvas.drawText("PNG", 460f, 500f, paint)
                b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                b.recycle()
                out.toByteArray()
            }
        save("sticker-" + suffix + ".png", "image/png", png)
        openStickerTray()
        ui.onNodeWithContentDescription("从相册选择表情").performClick()
        pickPhoto(false)
        ui.waitUntil(15000) {
            ui.onAllNodesWithTag("chat-sticker", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .size >= 2
        }
        ui.onAllNodesWithTag("chat-sticker", useUnmergedTree = true)
            .onFirst()
            .assertWidthIsEqualTo(160.dp)
        ui.onAllNodesWithTag("chat-sticker", useUnmergedTree = true)
            .onLast()
            .assertWidthIsEqualTo(160.dp)
        TestSnapshots.capture(ui, "native-png")
    }

    @Test
    fun selfieWithPrivateReferenceAndVoiceFallback() {
        startChat()
        register("自拍验收角色 " + suffix, model = modelRef())
        val ctx = ui.activity
        val s = NativeChatService.get(ctx).store
        val actor = s.get("SELECT * FROM roles WHERE name=?", "自拍验收角色 " + suffix)
        val id = actor.getString("id")
        val room = s.get("SELECT id FROM rooms WHERE peer=?", id).getString("id")
        fun png(color: Int): ByteArray {
            val b =
                android.graphics.Bitmap.createBitmap(
                    12,
                    8,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            return ByteArrayOutputStream().use { stream ->
                b.eraseColor(color)
                b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
                b.recycle()
                stream.toByteArray()
            }
        }
        val ref = png(android.graphics.Color.RED)
        val public = png(android.graphics.Color.BLUE)
        val refId = s.upload(ref, "reference.png", "image/png").getString("id")
        val publicId = s.upload(public, "approved.png", "image/png").getString("id")
        val snapshot =
            JSONObject(actor.getString("snapshot"))
                .put(
                    "images",
                    org.json.JSONArray(
                        listOf(
                            chatJson("id" to refId, "reference" to true, "scene" to "站台"),
                            chatJson("id" to publicId, "send" to true, "scene" to "获准发送的旧照"),
                        ),
                    ),
                )
        s.tx { s.exec("UPDATE roles SET snapshot=? WHERE id=?", snapshot.toString(), id) }
        val keys = KeyStore(ctx)
        val media =
            keys.save(
                "media-test-key",
                "生成验收",
                ApiProvider.OPENAI,
                setOf(ApiCapability.IMAGE, ApiCapability.SPEECH),
                address = modelServer.address,
            )
        val settings = ctx.getSharedPreferences("credentials", 0)
        val original = settings.getString("model-policy", null)
        val routes = ModelConnections(ctx)
        fun bind(kind: Operation, model: String) =
            routes.change(keys.list(), "binding", model, kind.field, true)
        fun send(text: String) {
            ui.onNodeWithTag("im-input").performTextInput(text)
            ui.onNodeWithTag("im-input").performImeAction()
        }
        fun parts() =
            s.rows(
                    "SELECT * FROM messages WHERE room=? AND author=? AND status='sent' ORDER BY seq",
                    room,
                    id,
                )
                .map(s::unpack)
                .flatMap { it.items("parts") }
        try {
            bind(Operation.IMAGE, media + "::gpt-image-2.6-flare")
            bind(Operation.SPEAK, media + "::tts-1")
            send("发张新自拍和语音")
            ui.waitUntil(20000) { parts().any { it.optString("type") == "audio" } }
            val selected = modelServer.imageEdits.single().toString(Charsets.ISO_8859_1)
            assertTrue(selected.contains(ref.toString(Charsets.ISO_8859_1)))
            assertFalse(selected.contains(public.toString(Charsets.ISO_8859_1)))
            val image = parts().single { it.optString("type") == "image" }.getString("id")
            assertArrayEquals(modelServer.generatedPng, s.blob(image).readBytes())
            val audio = parts().single { it.optString("type") == "audio" }
            assertEquals(
                "RIFF",
                s.blob(audio.getString("id"))
                    .readBytes()
                    .copyOfRange(0, 4)
                    .toString(Charsets.US_ASCII),
            )
            bind(Operation.IMAGE, "off")
            send("再来一张新自拍")
            waitFor("选择已有照片")
            click("选择已有照片")
            click("获准发送的旧照")
            ui.waitUntil(12000) {
                parts().any { it.optString("type") == "image" && it.optString("id") == publicId }
            }
            assertFalse(parts().any { it.optString("id") == refId })
        } finally {
            settings.edit().putString("model-policy", original).commit()
            keys.delete(media)
        }
    }

    @Test
    fun oneBotEventReplyIsDecodedBeforeStorageAndDisplay() {
        startChat()
        register("事件验收角色 " + suffix, model = modelRef())
        ui.onNodeWithTag("im-input").performTextInput("事件格式验收")
        ui.onNodeWithTag("im-input").performImeAction()
        waitFor("事件正文正确显示")
        val store = NativeChatService.get(ui.activity).store
        val actor =
            store.get("SELECT id FROM roles WHERE name=?", "事件验收角色 " + suffix).getString("id")
        val replies =
            store.rows("SELECT * FROM messages WHERE author=? AND origin!='' ORDER BY seq", actor)
        assertEquals(1, replies.size)
        val parts = org.json.JSONArray(replies.single().getString("parts"))
        assertEquals(1, parts.length())
        assertEquals("事件正文正确显示", parts.getJSONObject(0).getString("text"))
        ui.onAllNodesWithText("self_id", substring = true).assertCountEquals(0)
        TestSnapshots.capture(ui, "52-onebot-reply")
    }

    @Test
    fun deletingAGroupThenNavigatingKeepsTheNewDraftAndClearsOnlyTheDeletedRoom() {
        val key = "navigation-test-$suffix"
        val context =
            object : android.content.ContextWrapper(ui.activity.applicationContext) {
                override fun getSharedPreferences(name: String, mode: Int) =
                    super.getSharedPreferences(if (name == "role-chat-client") key else name, mode)
            }
        val prefs = context.getSharedPreferences("role-chat-client", 0)
        val store = NativeChatService.get(ui.activity).store
        val first = store.tx { store.edit("role", chatJson("name" to "导航一-$suffix")) }
        val second = store.tx { store.edit("role", chatJson("name" to "导航二-$suffix")) }
        val group =
            store
                .tx {
                    store.edit(
                        "group",
                        chatJson(
                            "name" to "导航群-$suffix",
                            "members" to
                                org.json.JSONArray(
                                    listOf(first.getString("id"), second.getString("id")),
                                ),
                        ),
                    )
                }
                .getString("room")
        val other = first.getString("room")
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        lateinit var client: RoleChatClient
        var obsoleteCallback = false
        try {
            ui.runOnIdle {
                client = RoleChatClient(context, scope)
                client.open(group)
            }
            runBlocking { client.refresh() }
            ui.runOnIdle {
                client.compose("即将删除的草稿")
                prefs
                    .edit()
                    .putString("history.local.$group", "[]")
                    .putString("history.local.$other", "[]")
                    .putString("out.local.pending-test", chatJson("room" to group).toString())
                    .commit()
                client.act("dissolve-group", chatJson("room" to group)) { obsoleteCallback = true }
                client.open(other)
                client.compose("保留的新草稿")
            }
            ui.waitUntil(10000) {
                store.rows("SELECT id FROM rooms WHERE id=?", group).isEmpty() &&
                    !prefs.contains("draft.local.$group") &&
                    !prefs.contains("out.local.pending-test")
            }
            ui.runOnIdle {
                assertEquals(other, client.room)
                assertEquals("保留的新草稿", client.draft)
                assertFalse(obsoleteCallback)
                assertFalse(prefs.contains("history.local.$group"))
                assertTrue(prefs.contains("history.local.$other"))
                assertEquals(other, prefs.getString("room.local", ""))
            }
        } finally {
            ui.runOnIdle { job.cancel() }
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun typedMentionMenuDismissesOutsideWithoutOpeningUnderlyingDetails() {
        startChat()
        register("提及验收 " + suffix)
        ui.onNodeWithTag("im-input").performTextInput("先说 @")
        ui.onNodeWithTag("chat-mention-menu").assertIsDisplayed()
        // Real touch must close the menu, not also activate the detail button behind it.
        ui.onNodeWithContentDescription("聊天详情").performTouchInput { click() }
        ui.onNodeWithTag("chat-mention-menu").assertDoesNotExist()
        ui.onNodeWithTag("chat-detail-page").assertDoesNotExist()
        ui.onNodeWithTag("im-input").assertTextContains("先说 @")
        ui.onNodeWithTag("im-input").performTextInput("提")
        ui.onNodeWithTag("chat-mention-menu").assertIsDisplayed()
    }

    @Test
    fun doubleTappingRoleAvatarSendsOnePokeAndPreservesTheDraft() {
        startChat()
        val name = "戳一戳角色 " + suffix
        register(name, external = true)
        val store = NativeChatService.get(ui.activity).store
        val actor = store.get("SELECT id FROM roles WHERE name=?", name).getString("id")
        ui.onNodeWithTag("im-input").performTextInput("这段草稿应当保留")
        ui.onAllNodesWithTag("chat-avatar-$actor").onLast().performTouchInput { click() }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithTag("chat-poke-notice").assertDoesNotExist()
        ui.onAllNodesWithTag("chat-avatar-$actor").onLast().performTouchInput { doubleClick() }
        waitFor("你 戳一戳 " + name)
        ui.onNodeWithText("角色资料").assertDoesNotExist()
        ui.onNodeWithTag("im-input").assertTextEquals("这段草稿应当保留")
        ui.waitUntil(5000) {
            store
                .rows(
                    "SELECT id FROM messages WHERE author='user' AND parts LIKE ?",
                    "%" + actor + "%",
                )
                .size == 1
        }
        val row =
            store
                .rows(
                    "SELECT * FROM messages WHERE author='user' AND parts LIKE ?",
                    "%" + actor + "%",
                )
                .single()
        val parts = store.message(row.getString("id")).getJSONArray("parts")
        assertEquals(1, parts.length())
        assertEquals("poke", parts.getJSONObject(0).getString("type"))
        assertEquals(actor, parts.getJSONObject(0).getString("id"))
        TestSnapshots.capture(ui, "53-avatar-poke")
    }

    @Test
    fun messageOnlyReplyAndOldTextEnvelopeAreDecoded() {
        startChat()
        register("消息包装角色 " + suffix, model = modelRef())
        ui.onNodeWithTag("im-input").performTextInput("消息包装验收")
        ui.onNodeWithTag("im-input").performImeAction()
        waitFor("第二句也保留。")
        val store = NativeChatService.get(ui.activity).store
        val actor =
            store.get("SELECT id FROM roles WHERE name=?", "消息包装角色 " + suffix).getString("id")
        val reply =
            store
                .rows("SELECT * FROM messages WHERE author=? AND origin!='' ORDER BY seq", actor)
                .single()
        val parts = org.json.JSONArray(reply.getString("parts"))
        assertEquals(2, parts.length())
        assertEquals("第一句正确显示。", parts.getJSONObject(0).getString("text"))
        assertEquals("第二句也保留。", parts.getJSONObject(1).getString("text"))
        ui.onAllNodesWithText("{\"message\":", substring = true).assertCountEquals(0)
        TestSnapshots.capture(ui, "53-message-envelope")
        val old = "{\"message\":[{\"type\":\"text\",\"data\":{\"text\":\"旧消息已经恢复\"}}]}"
        val stored = org.json.JSONArray().put(chatJson("type" to "text", "text" to old)).toString()
        store.exec("UPDATE messages SET parts=? WHERE id=?", stored, reply.getString("id"))
        assertEquals(
            "旧消息已经恢复",
            store
                .message(reply.getString("id"))
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text"),
        )
        // The same JSON written by a user remains verbatim.
        val user =
            store.get(
                "SELECT id FROM messages WHERE room=? AND author='user' ORDER BY seq DESC LIMIT 1",
                reply.getString("room"),
            )
        store.exec("UPDATE messages SET parts=? WHERE id=?", stored, user.getString("id"))
        assertEquals(
            old,
            store
                .message(user.getString("id"))
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text"),
        )
    }

    @Test
    fun multipleToolCallsAndMeasuredTokens() {
        startChat()
        register("工具角色 " + suffix, model = modelRef())
        ui.onNodeWithTag("im-input").performTextInput("工具连发验收")
        ui.onNodeWithTag("im-input").performImeAction()
        waitFor("工具回复 1")
        val s = NativeChatService.get(ui.activity).store
        val actor = s.get("SELECT id FROM roles WHERE name=?", "工具角色 " + suffix).getString("id")
        assertEquals(
            listOf("工具回复 0", "工具回复 1"),
            s.rows("SELECT * FROM messages WHERE author=? AND origin!='' ORDER BY seq", actor).map {
                org.json.JSONArray(it.getString("parts")).getJSONObject(0).getString("text")
            },
        )
        ui.onNodeWithContentDescription("聊天详情").performClick()
        waitFor("31 tokens")
        TestSnapshots.capture(ui, "native-usage")
    }
}
