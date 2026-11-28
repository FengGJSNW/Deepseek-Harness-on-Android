package dev.deepseek.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ChatProfileSettings() {
    val ctx = LocalContext.current
    val chat = LocalRoleChat.current
    if (chat.service != "local") {
        Info("配置库", "切换到本机聊天服务以管理本机配置。")
        return
    }
    val store = remember(ctx) { ChatProfiles(ctx) }
    var rev by remember { mutableIntStateOf(0) }
    val list = remember(rev) { store.all() }
    val p = list.firstOrNull { it.getString("id") == store.currentId() } ?: list.first()
    var panel by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("ai") }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var output by remember { mutableStateOf("") }
    val export =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")).use {
                                it.write(output.toByteArray())
                            }
                        }
                    } catch (e: java.io.IOException) {
                        error = e.localizedMessage.orEmpty()
                    }
                }
        }
    val import =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    runCatching {
                        val raw =
                            withContext(Dispatchers.IO) {
                                requireNotNull(ctx.contentResolver.openInputStream(uri)).use {
                                    it.readApiBytes(256 * 1024).toString(Charsets.UTF_8)
                                }
                            }
                        store.select(store.import(raw).getString("id"))
                        rev++
                    }
                        .onFailure {
                            if (it is CancellationException) throw it
                            error = it.localizedMessage ?: "配置文件无效"
                        }
                }
        }
    fun change(k: String, v: Any) {
        runCatching {
            store.update(p, k, v)
            rev++
            panel = ""
            error = ""
        }
            .onFailure { error = it.message ?: "输入无效" }
    }
    ModelSearch(query, "搜索配置名称、字段 Key、描述或提示") { query = it }
    if (query.isBlank())
        PrismSlidingSegments(
            listOf("ai" to "AI 配置", "platform" to "平台配置", "extension" to "扩展功能"),
            tab,
            { tab = it },
            Modifier.fillMaxWidth(),
            optionTag = { "config-tab-$it" },
        )
    Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "当前配置",
            style = PrismTypography.footnote,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        var configMenu by remember { mutableStateOf(false) }
        DshaGlassGroup {
            LiquidMenuAnchor(
                configMenu,
                { configMenu = false },
                bare = true,
                anchor = {
                    DshaTextButton(
                        { configMenu = true },
                        Modifier.widthIn(max = 220.dp).testTag("current-chat-profile"),
                    ) {
                        Text(
                            p.getString("name"),
                            Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        Icon(AppIcons.ExpandMore, null, Modifier.padding(start = 6.dp).size(16.dp))
                    }
                },
            ) {
                list.forEach { row ->
                    GlassMenuRow(
                        AppIcons.Description,
                        row.getString("name"),
                        if (row.getString("id") == store.defaultId()) "默认" else "",
                        row == p,
                    ) {
                        store.select(row.getString("id"))
                        rev++
                        configMenu = false
                    }
                }
                GlassMenuRow(AppIcons.Edit, "配置文件管理", "") {
                    configMenu = false
                    panel = "manage"
                }
            }
        }
    }
    val templates = chat.state.items("templates")
    val matches =
        store.groups
            .filter { query.isNotBlank() || it.optString("tab", "ai") == tab }
            .map { group ->
                group to
                    group.items("fields").filter { f ->
                        listOf("key", "label", "desc", "hint").any {
                            f.optString(it).contains(query.trim(), true)
                        }
                    }
            }
            .filter { it.second.isNotEmpty() }
    if (matches.isEmpty()) Info("没有匹配的配置项", query)
    for ((group, fields) in matches) {
        SettingsSection(group.getString("title"))
        SettingsGroup {
            for (f in fields) {
                val k = f.getString("key")
                val title = f.getString("label")
                val v = store.value(p, k)
                val type = f.getString("type")
                when (type) {
                    "switch" ->
                        ToggleSetting(title, f.optString("desc"), v == true) { change(k, it) }
                    "preview" ->
                        Info(
                            title,
                            templates
                                .find {
                                    it.optString("id") ==
                                        store.text(p, "provider_settings.default_personality")
                                }
                                ?.optString("prompt") ?: "沿用角色人格",
                        )
                    "knowledge" -> {
                        val selected = p.getJSONObject("values").ids(k)
                        val libraries =
                            templates
                                .filter { it.items("knowledge").isNotEmpty() }
                                .associateBy {
                                    it.getString("id")
                                }
                        SettingsChoice(
                            AppIcons.Description,
                            title,
                            "已选 " + selected.size + " 个知识库",
                        ) { close ->
                            val ids = (libraries.keys + selected)
                            if (ids.isEmpty())
                                Text(
                                    "暂无可选知识库",
                                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            ids.forEach { id ->
                                val row = libraries[id]
                                val checked = id in selected
                                GlassMenuRow(
                                    AppIcons.Description,
                                    row?.getString("name") ?: "已移除的知识库",
                                    if (row == null) id.take(8) else "",
                                    selected = checked,
                                ) {
                                    change(
                                        k,
                                        JSONArray(if (checked) selected - id else selected + id),
                                    )
                                }
                            }
                            GlassMenuGap()
                            GlassMenuRow(AppIcons.Check, "完成") { close() }
                        }
                    }
                    "personality",
                    "compress",
                    "select" -> {
                        val options =
                            when (type) {
                                "personality" ->
                                    listOf("" to "沿用角色人格") +
                                        templates.map { it.getString("id") to it.getString("name") }
                                "compress" ->
                                    listOf("" to "沿用对话模型") +
                                        AssistantState.policy.options(Operation.CHAT).map {
                                            it.ref to it.label
                                        }
                                else ->
                                    f.getJSONArray("options").let { a ->
                                        (0 until a.length()).map {
                                            a.getJSONArray(it).let { r ->
                                                r.getString(0) to r.getString(1)
                                            }
                                        }
                                    }
                            }
                        SettingsChoice(
                            AppIcons.Description,
                            title,
                            options.find { it.first == v }?.second ?: "未选择",
                        ) { close ->
                            options.forEach { (id, name) ->
                                GlassMenuRow(AppIcons.Check, name, "", id == v) {
                                    change(k, id)
                                    close()
                                }
                            }
                        }
                    }
                    else ->
                        SettingsLink(
                            AppIcons.Edit,
                            title,
                            when (type) {
                                "models" ->
                                    profileQueue(p, k)?.let { "启用 " + it.size + " 个模型" }
                                        ?: "沿用模型与连接"
                                else -> v.toString().take(72).ifEmpty { f.optString("hint") }
                            },
                        ) {
                            error = ""
                            panel = k
                        }
                }
            }
        }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    if (panel == "manage")
        WhaleSheet("配置文件管理", close = { panel = "" }) {
            list.forEach { r ->
                SettingsLink(
                    AppIcons.Edit,
                    r.getString("name"),
                    if (r.getString("id") == store.defaultId()) "默认" else "",
                ) {
                    panel = "edit/" + r.getString("id")
                }
            }
            ChatAction("新增配置文件") { panel = "new" }
            ChatAction("导入配置文件") { import.launch(arrayOf("application/json", "text/plain")) }
        }
    if (panel == "new" || panel.startsWith("edit/"))
        key(panel) {
            val old = list.find { it.getString("id") == panel.substringAfter('/') }
            var name by remember { mutableStateOf(old?.optString("name").orEmpty()) }
            var desc by remember { mutableStateOf(old?.optString("description").orEmpty()) }
            WhaleSheet(if (old == null) "新增配置文件" else "修改配置文件", close = { panel = "manage" }) {
                ChatField("名称", name, { name = it.take(60) })
                ChatField("描述", desc, { desc = it.take(300) })
                DshaButton(
                    {
                        val row =
                            (old ?: store.newProfile(name))
                                .put("name", name.trim())
                                .put("description", desc)
                        store.save(row)
                        store.select(row.getString("id"))
                        rev++
                        panel = "manage"
                    },
                    enabled = name.isNotBlank() && (old != null || list.size < 100),
                ) {
                    DshaButtonLabel("保存")
                }
                if (old != null) {
                    ChatAction("设为默认") {
                        store.setDefault(old.getString("id"))
                        rev++
                        panel = "manage"
                    }
                    if (list.size < 100)
                        ChatAction("复制配置文件") {
                            val copy =
                                JSONObject(old.toString())
                                    .put("id", chatId())
                                    .put("name", old.getString("name").take(55) + " 副本")
                            store.save(copy)
                            store.select(copy.getString("id"))
                            rev++
                            panel = "manage"
                        }
                    ChatAction("导出配置文件") {
                        output = store.export(old)
                        export.launch(old.getString("name") + ".json")
                    }
                    if (list.size > 1)
                        ChatAction("删除配置文件") { panel = "delete/" + old.getString("id") }
                }
            }
        }
    if (panel.startsWith("delete/"))
        WhaleSheet("删除配置文件？", "引用此文件的角色将使用默认配置。", { panel = "manage" }) {
            ChatAction("确认删除") {
                store.remove(panel.substringAfter('/'))
                rev++
                panel = "manage"
            }
        }
    store.fields[panel]?.let { field ->
        key(panel, p.getString("id")) {
            val k = field.getString("key")
            val type = field.getString("type")
            WhaleSheet(
                field.getString("label"),
                field.optString("desc"),
                { panel = "" },
                scrollable = type != "models",
            ) {
                when (type) {
                    "models" ->
                        ModelQueueEditor(p, k) { queue, on ->
                            val groups =
                                p.optJSONObject("modelGroups")
                                    ?: JSONObject().also { p.put("modelGroups", it) }
                            groups.put(k, on)
                            change(k, queue)
                        }
                    else -> {
                        var input by remember { mutableStateOf(store.text(p, k)) }
                        ChatField(
                            field.getString("label"),
                            input,
                            { input = it.take(8000) },
                            if (type == "textarea") 3 else 1,
                        )
                        Text(
                            field.optString("hint").ifBlank { k },
                            style = PrismTypography.footnote,
                        )
                        if (error.isNotBlank()) Text(error)
                        ChatAction("保存") { change(k, input) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelQueueEditor(profile: JSONObject, key: String, save: (JSONArray, Boolean) -> Unit) {
    var groupEnabled by remember {
        mutableStateOf(profile.optJSONObject("modelGroups")?.optBoolean(key, true) ?: true)
    }
    val op = profileOperations.getValue(key)
    val options = AssistantState.policy.options(op)
    val initial = profile.getJSONObject("values").optJSONArray(key)?.completionObjects()
    val ids = remember {
        mutableStateListOf<String>().apply {
            addAll(
                (initial.orEmpty().map { it.getString("ref") } + options.map { it.ref }).distinct(),
            )
        }
    }
    val enabled = remember {
        mutableStateListOf<String>().apply {
            addAll(
                initial?.filter { it.getBoolean("enabled") }?.map { it.getString("ref") }
                    ?: (if (op == Operation.CHAT) listOfNotNull(AssistantState.policy.firstChat())
                        else AssistantState.policy.targets(op))
                        .map { it.ref },
            )
        }
    }
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    fun move(id: String, delta: Int) {
        val at = ids.indexOf(id)
        if (at >= 0 && at + delta in ids.indices) {
            ids.removeAt(at)
            ids.add(at + delta, id)
        }
    }
    val optionsById = remember(options) { options.associateBy { it.ref } }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("启用此类模型", style = PrismTypography.body)
                Text(
                    "关闭后保留顺序和选择",
                    style = PrismTypography.footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DshaSwitch(groupEnabled, { groupEnabled = it })
        }
        if (ids.isEmpty()) Text("请先在模型与连接中配置支持此能力的模型。")
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).testTag("profile-model-queue"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(ids, key = { _, id -> id }) { index, id ->
                val option = optionsById[id]
                Row(
                    Modifier.fillMaxWidth().animateItem().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        AppIcons.Menu,
                        "长按拖动调整顺序",
                        Modifier.size(36.dp)
                            .pointerInput(id, threshold) {
                                var dy = 0f
                                detectDragGesturesAfterLongPress(onDragStart = { dy = 0f }) {
                                    change,
                                    offset ->
                                    change.consume()
                                    dy += offset.y
                                    if (kotlin.math.abs(dy) >= threshold) {
                                        move(id, if (dy > 0) 1 else -1)
                                        dy = 0f
                                    }
                                }
                            }
                            .padding(9.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            option?.model?.title ?: "模型已移除",
                            style = PrismTypography.body,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            option?.connection?.name ?: "保留原有选择，可关闭后保存",
                            style = PrismTypography.footnote,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column {
                        DshaIconButton("上移", { move(id, -1) }, enabled = index > 0, size = 44.dp) {
                            Icon(AppIcons.ArrowUpward, null, Modifier.size(18.dp))
                        }
                        DshaIconButton(
                            "下移",
                            { move(id, 1) },
                            enabled = index < ids.lastIndex,
                            size = 44.dp,
                        ) {
                            Icon(AppIcons.ExpandMore, null, Modifier.size(18.dp))
                        }
                    }
                    DshaSwitch(
                        id in enabled,
                        {
                            if (it) {
                                if (id !in enabled) enabled.add(id)
                            } else enabled.remove(id)
                        },
                        Modifier.semantics { contentDescription = option?.label ?: "模型已移除" },
                    )
                }
                if (index < ids.lastIndex) HorizontalDivider(color = WhaleLine.copy(alpha = .45f))
            }
        }
        DshaButton(
            {
                save(
                    JSONArray(ids.map { chatJson("ref" to it, "enabled" to (it in enabled)) }),
                    groupEnabled,
                )
            },
            Modifier.fillMaxWidth(),
        ) {
            DshaButtonLabel("保存顺序")
        }
    }
}

@Composable
internal fun RoleProfileChoice(role: String) {
    val ctx = LocalContext.current
    val store = remember(ctx) { ChatProfiles(ctx) }
    var selected by remember(role) { mutableStateOf(store.assignment(role)) }
    val profiles = store.all()
    SettingsChoice(
        AppIcons.WorkspaceTabs,
        "配置文件",
        profiles.find { it.optString("id") == selected }?.optString("name") ?: "跟随默认配置",
    ) { dismiss ->
        (listOf(null to "跟随默认配置") + profiles.map { it.getString("id") to it.getString("name") })
            .forEach { (id, label) ->
                GlassMenuRow(AppIcons.Check, label, "", id == selected) {
                    store.assign(role, id)
                    selected = id
                    dismiss()
                }
            }
    }
}
