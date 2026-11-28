package dev.deepseek.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ChatField(label: String, value: String, change: (String) -> Unit, lines: Int = 1) {
    DshaInputField(label, value, change, Modifier.testTag("field-" + label), lines = lines)
}

@Composable
private fun rememberImageUpload(
    busy: (Boolean) -> Unit,
    crop: Boolean = false,
    done: (JSONObject) -> Unit,
): () -> Unit {
    val c = LocalRoleChat.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(done)
    val progress by rememberUpdatedState(busy)
    val upload: (android.net.Uri) -> Unit = { uri ->
        progress(true)
        scope.launch {
            try {
                callback(c.upload(uri, if (crop) "image/png" else null))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                c.status = e.message.orEmpty()
            } finally {
                progress(false)
            }
        }
    }
    val cropped = rememberAvatarPicker(upload)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) upload(uri)
        }
    return if (crop) cropped
    else {
        {
            picker.launch(
                androidx.activity.result.PickVisualMediaRequest(
                    ActivityResultContracts.PickVisualMedia.ImageOnly,
                ),
            )
        }
    }
}

@Composable
internal fun AvatarChoice(
    image: String,
    id: String,
    name: String,
    busy: (Boolean) -> Unit,
    change: (String) -> Unit,
) {
    val choose = rememberImageUpload(busy, crop = true) { change(it.getString("id")) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RoleAvatar(id, name, image, true)
        ChatAction("选择头像", choose)
    }
}

@Composable
private fun MemberRow(c: RoleChatClient, role: JSONObject, checked: Boolean?, click: () -> Unit) {
    val id = role.getString("id")
    Row(
        Modifier.testTag("chat-member-$id")
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (checked == null) Modifier.clickable(onClick = click)
                else Modifier.toggleable(checked, role = Role.Checkbox) { click() },
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoleAvatar(id, role.getString("name"), role.optString("avatar"))
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(role.getString("name"))
        }
        if (checked != null) DshaSelectionMark(checked)
    }
}

@Composable
internal fun RoleChatPanels(open: () -> Unit) {
    val c = LocalRoleChat.current
    var template by remember(c.service) { mutableStateOf(JSONObject()) }
    var returnTo by remember(c.service) { mutableStateOf("library") }
    val clipboard = LocalClipboardManager.current
    val close = { c.panel = "" }
    val go: (String) -> Unit = { id ->
        c.open(id)
        c.panel = ""
        open()
    }
    key(c.service, c.panel) {
        when (c.panel) {
            "create",
            "register" -> RoleCreatePage(close, go)
            "library" -> {
                WhaleSheet("人格库", close = close) {
                    c.state.items("templates").forEach { t ->
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                t.getString("name") + "  ·  v" + t.getInt("version"),
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        template = t
                                        returnTo = c.panel
                                        c.panel = "template"
                                    }
                                    .padding(vertical = 12.dp),
                                fontWeight = FontWeight.Medium,
                            )
                            DshaActionRow {
                                ChatAction("复制设定") {
                                    c.act(
                                        "template",
                                        JSONObject(t.toString()).apply {
                                            remove("id")
                                            remove("version")
                                            put("name", t.getString("name") + " 副本")
                                        },
                                    )
                                }
                                ChatAction("复制 prompt") {
                                    clipboard.setText(AnnotatedString(t.optString("prompt")))
                                }
                            }
                        }
                    }
                    ChatAction("新建人格") {
                        returnTo = c.panel
                        template = JSONObject()
                        c.panel = "template"
                    }
                }
            }
            "template" ->
                TemplateEditor(template, { c.panel = returnTo }) { data ->
                    c.act("template", data) { result ->
                        template =
                            c.state.items("templates").first {
                                it.getString("id") == result.getString("id")
                            }
                        c.panel = "library"
                    }
                }
            "edit-profile" -> {
                val profile = c.role(c.peer) ?: JSONObject()
                var name by remember { mutableStateOf(profile.optString("name")) }
                var bio by remember { mutableStateOf(profile.optString("bio")) }
                var avatar by remember { mutableStateOf(profile.optString("avatar")) }
                var uploading by remember { mutableStateOf(false) }
                RoleProfilePage("编辑角色资料", close = { c.panel = "profile" }) {
                    AvatarChoice(avatar, profile.optString("id"), name, { uploading = it }) {
                        avatar = it
                    }
                    ChatField("昵称", name, { name = it })
                    ChatField("简介", bio, { bio = it }, 2)
                    DshaButton(
                        {
                            c.act(
                                "profile",
                                chatJson(
                                    "id" to c.peer,
                                    "name" to name,
                                    "bio" to bio,
                                    "avatar" to avatar,
                                ),
                            ) {
                                c.panel = "profile"
                            }
                        },
                        enabled = name.isNotBlank() && !uploading && c.online,
                    ) {
                        DshaButtonLabel("保存资料")
                    }
                }
            }
            "details",
            "profile" -> {
                val room = c.roomInfo
                val dm = c.panel == "profile" || room?.optString("kind") == "dm"
                val id = if (c.panel == "profile") c.peer else room?.optString("peer").orEmpty()
                if (dm)
                    c.role(id)?.let { role ->
                        RoleProfilePage("角色资料", close = close) {
                            DshaCard(padding = PaddingValues(18.dp), spacing = 12.dp) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RoleAvatar(
                                        id,
                                        role.getString("name"),
                                        role.optString("avatar"),
                                        size = 76.dp,
                                    )
                                    Column(
                                        Modifier.weight(1f).padding(start = 16.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(
                                            role.getString("name"),
                                            style = PrismTypography.pageTitle,
                                        )
                                    }
                                    DshaIconButton(
                                        "编辑角色资料",
                                        {
                                            c.peer = id
                                            c.panel = "edit-profile"
                                        },
                                        glass = true,
                                    ) {
                                        Icon(AppIcons.Edit, null, Modifier.size(19.dp))
                                    }
                                }
                                if (role.optString("bio").isNotBlank())
                                    Text(
                                        role.getString("bio"),
                                        style = PrismTypography.callout,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                            }
                            val dmRoom =
                                c.state.items("rooms").firstOrNull { it.optString("peer") == id }
                            val created = role.optLong("created", dmRoom?.optLong("created") ?: 0)
                            SettingsSection("账号信息")
                            SettingsGroup {
                                ChatFact(
                                    "创建时间",
                                    if (created > 0)
                                        java.text.DateFormat.getDateTimeInstance()
                                            .format(java.util.Date(created))
                                    else "暂无记录",
                                )
                                ChatFact(
                                    "模型用量",
                                    if (role.has("tokens"))
                                        role.getLong("tokens").toString() + " tokens"
                                    else "暂无供应商用量",
                                )
                                ChatFact(
                                    "消息协议",
                                    if (role.optInt("external") == 1) "OneBot v11 · 远端 AstrBot"
                                    else "OneBot v11 · 本机",
                                )
                            }
                            SettingsSection("角色配置")
                            SettingsGroup {
                                if (c.service == "local" && role.optInt("external") == 0) {
                                    RoleProfileChoice(id)
                                    var stickers by remember { mutableStateOf(false) }
                                    SettingsLink(AppIcons.Image, "可用表情包") { stickers = true }
                                    if (stickers)
                                        WhaleSheet(
                                            "角色表情包",
                                            close = { stickers = false },
                                            scrollable = false,
                                        ) {
                                            StickerLibrary(role = id)
                                        }
                                }
                                SettingsLink(AppIcons.Chat, "聊天模型", roleModelLabel(role)) {
                                    c.peer = id
                                    c.panel = "role-model"
                                }
                                SettingsLink(AppIcons.Edit, "编辑资料", "昵称、头像与简介") {
                                    c.peer = id
                                    c.panel = "edit-profile"
                                }
                                if (role.optString("template").isNotBlank())
                                    SettingsLink(
                                        AppIcons.PersonalData,
                                        "应用新版人格",
                                        "当前快照 v" + role.getInt("version"),
                                    ) {
                                        c.act("profile", chatJson("id" to id, "apply" to true))
                                    }
                                SettingsLink(AppIcons.Description, "私聊记忆", "管理记忆及分享范围") {
                                    c.peer = id
                                    c.panel = "memory"
                                }
                                if (role.optInt("external") == 1)
                                    SettingsLink(AppIcons.Globe, "OneBot 连接", "服务器地址与认证") {
                                        c.peer = id
                                        c.panel = "onebot"
                                    }
                            }
                            SettingsSection("聊天")
                            SettingsGroup {
                                if (dmRoom != null) ChatRoomSwitches(c, dmRoom)
                            }
                        }
                    }
                else if (room != null)
                    RoleProfilePage("群资料", close = close) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GroupChatAvatar(
                                c,
                                room.ids("members"),
                                room.optString("avatar"),
                                room.getString("name"),
                                54.dp,
                            )
                            Text(
                                room.getString("name"),
                                Modifier.padding(start = 12.dp),
                                style = PrismTypography.pageTitle,
                            )
                        }
                        SettingsSection("群成员 · " + (1 + room.ids("members").size))
                        (listOf("user") + room.ids("members")).chunked(4).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                line.forEach { rid ->
                                    Column(
                                        Modifier.width(60.dp).clickable(enabled = rid != "user") {
                                            c.peer = rid
                                            c.panel = "profile"
                                        },
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        ChatMemberAvatar(c, rid)
                                        Text(
                                            c.identity(rid),
                                            maxLines = 1,
                                            style = PrismTypography.callout,
                                        )
                                    }
                                }
                            }
                        }
                        SettingsSection("群设置")
                        SettingsGroup {
                            SettingsLink(AppIcons.Edit, "群名称", room.getString("name")) {
                                c.panel = "edit-group"
                            }
                            SettingsLink(
                                AppIcons.Edit,
                                "管理成员与接话方式",
                                if (room.optString("strategy") == "mention") "仅 @ 时回复" else "自动接话",
                            ) {
                                c.panel = "edit-group"
                            }
                            ChatRoomSwitches(c, room)
                        }
                        DshaTonalButton({ c.panel = "dissolve-group" }) {
                            DshaButtonLabel("解散群聊", color = MaterialTheme.colorScheme.error)
                        }
                    }
            }
            "dissolve-group" ->
                c.roomInfo?.let { room ->
                    WhaleSheet("解散群聊", close = { c.panel = "details" }) {
                        Text("解散“${room.getString("name")}”将移除本群聊天记录与群记忆，角色及其他会话会保留。")
                        DshaButton(
                            {
                                c.act("dissolve-group", chatJson("room" to room.getString("id"))) {
                                    open()
                                }
                            },
                        ) {
                            DshaButtonLabel("确认解散")
                        }
                        DshaTonalButton({ c.panel = "details" }) { DshaButtonLabel("取消") }
                    }
                }
            "group",
            "edit-group" -> {
                val existing = if (c.panel == "edit-group") c.roomInfo else null
                var name by remember { mutableStateOf(existing?.optString("name").orEmpty()) }
                var avatar by remember { mutableStateOf(existing?.optString("avatar").orEmpty()) }
                var uploading by remember { mutableStateOf(false) }
                var only by remember {
                    mutableStateOf(existing?.optString("strategy") == "mention")
                }
                var selected by remember {
                    mutableStateOf(
                        existing?.ids("members")?.toSet()
                            ?: setOf(c.peer).filter { it.isNotBlank() }.toSet(),
                    )
                }
                var memberSearch by remember { mutableStateOf("") }
                val roles = c.state.items("roles")
                val chooseGroupImage =
                    rememberImageUpload({ uploading = it }, crop = true) {
                        avatar = it.getString("id")
                    }
                RoleProfilePage(if (existing == null) "创建群聊" else "管理群聊", close = close) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier.clickable(onClickLabel = "上传群头像", onClick = chooseGroupImage)
                                .testTag("group-avatar-upload"),
                        ) {
                            GroupChatAvatar(c, selected.toList(), avatar, name, 54.dp)
                            Icon(
                                AppIcons.Edit,
                                "上传群头像",
                                Modifier.align(Alignment.BottomEnd)
                                    .size(18.dp)
                                    .background(
                                        MaterialTheme.colorScheme.surface,
                                        androidx.compose.foundation.shape.CircleShape,
                                    )
                                    .padding(3.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            ChatField("群名", name, { name = it.take(120) })
                        }
                    }
                    if (avatar.isNotBlank()) ChatAction("使用成员拼图") { avatar = "" }
                    val focus = remember { FocusRequester() }
                    val keyboard =
                        androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                    PrismSearchField(
                        memberSearch,
                        { memberSearch = it },
                        "搜索成员",
                        "搜索群成员",
                        {
                            focus.requestFocus()
                            keyboard?.show()
                        },
                        Modifier.fillMaxWidth().height(46.dp),
                        fieldModifier =
                            Modifier.focusRequester(focus).testTag("group-member-search"),
                        surface = true,
                    )
                    val matches = roles.filter { role ->
                        val q = memberSearch.trim().removePrefix("#")
                        role.getString("name").contains(q, true) ||
                            role.getString("id").contains(q, true)
                    }
                    if (matches.isEmpty()) Text("没有匹配的成员")
                    androidx.compose.foundation.lazy.LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 248.dp).testTag("group-member-list"),
                    ) {
                        items(matches.size, key = { matches[it].getString("id") }) { index ->
                            val role = matches[index]
                            val id = role.getString("id")
                            MemberRow(c, role, id in selected) {
                                selected = if (id in selected) selected - id else selected + id
                            }
                        }
                    }
                    ToggleSetting("仅 @ 时回复", "", only) { only = it }
                    DshaButton(
                        {
                            val data =
                                chatJson(
                                    "name" to
                                        name.trim().ifEmpty {
                                            selected
                                                .take(3)
                                                .joinToString("、") { c.identity(it) }
                                                .take(120)
                                        },
                                    "avatar" to avatar,
                                    "members" to JSONArray(selected.toList()),
                                    "strategy" to if (only) "mention" else "auto",
                                )
                            if (existing != null) data.put("room", existing.getString("id"))
                            c.act("group", data) { go(it.getString("room")) }
                        },
                        enabled = !uploading && selected.size >= 2,
                    ) {
                        DshaButtonLabel(if (existing == null) "创建并进入群聊" else "保存群资料")
                    }
                }
            }
            "role-model" ->
                c.role(c.peer)?.let { RoleModelSettings(c, it, { c.panel = "profile" }, open) }
            "memory" -> {
                val dm =
                    c.state.items("rooms").first { it.optString("peer") == c.peer }.getString("id")
                var items by remember { mutableStateOf(emptyList<JSONObject>()) }
                var share by remember { mutableStateOf("") }
                LaunchedEffect(dm) {
                    runCatching { c.get("memory?room=$dm&role=" + c.peer) }
                        .onSuccess { items = it.items("items") }
                        .onFailure { c.status = it.message.orEmpty() }
                }
                WhaleSheet("私聊记忆", close = close) {
                    if (items.isEmpty()) Text("长按私聊消息可以保存记忆。")
                    items.forEach { m ->
                        Text(m.getString("body"))
                        ChatAction("分享这一条到群") { share = m.getString("id") }
                    }
                    if (share.isNotBlank())
                        c.state
                            .items("rooms")
                            .filter { it.optString("kind") == "group" }
                            .forEach { r ->
                                ChatAction(r.getString("name")) {
                                    c.act(
                                        "share",
                                        chatJson("id" to share, "room" to r.getString("id")),
                                    ) {
                                        close()
                                    }
                                }
                            }
                }
            }
            "services",
            "remote",
            "plugins",
            "onebot",
            "legacy" -> ChatServicePanel()
        }
    }
}

@Composable
internal fun TemplateEditor(template: JSONObject, close: () -> Unit, save: (JSONObject) -> Unit) {
    val c = LocalRoleChat.current
    var name by remember { mutableStateOf(template.optString("name")) }
    var prompt by remember { mutableStateOf(template.optString("prompt")) }
    var examples by remember { mutableStateOf(template.items("examples")) }
    SettingsEditorPage(if (template.has("id")) "编辑人格" else "新建人格", close = close) {
        SettingsSection("基本资料")
        DshaCard {
            ChatField("人格名称", name, { name = it })
            ChatField("人设 prompt", prompt, { prompt = it }, 4)
        }
        SettingsSection("对话示范")
        DshaCard {
            examples.forEachIndexed { index, item ->
                fun edit(key: String, value: String) {
                    examples =
                        examples.toMutableList().apply {
                            set(index, JSONObject(item.toString()).put(key, value))
                        }
                }
                ChatField("用户示范", item.optString("user"), { edit("user", it) })
                ChatField("角色示范", item.optString("role"), { edit("role", it) })
                ChatAction("移除此轮示范") { examples = examples - item }
            }
            ChatAction("添加一轮对话示范") { examples = examples + JSONObject() }
        }
        DshaButton(
            {
                save(
                    JSONObject(template.toString()).apply {
                        put("name", name)
                        put("prompt", prompt)
                        put("examples", JSONArray(examples))
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = name.isNotBlank() && c.online,
        ) {
            DshaButtonLabel("保存人格")
        }
    }
}
