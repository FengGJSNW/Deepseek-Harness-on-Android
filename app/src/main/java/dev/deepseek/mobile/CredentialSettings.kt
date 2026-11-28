package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
private fun KeyField(
    label: String,
    value: String,
    placeholder: String,
    enabled: Boolean,
    secret: Boolean,
    change: (String) -> Unit,
) {
    DshaInputField(
        label,
        value,
        change,
        placeholder = placeholder,
        enabled = enabled,
        secret = secret,
    )
}

private fun updateModel(
    action: String,
    ref: String,
    field: String = "",
    enabled: Boolean = false,
    before: String = "",
) {
    AgentService.current?.perform(
        "model_setting",
        JSONObject()
            .put("action", action)
            .put("ref", ref)
            .put("field", field)
            .put("enabled", enabled)
            .put("before", before),
    )
}

@Composable
internal fun CredentialSettings(account: () -> Unit = {}, back: () -> Unit) {
    val state = AssistantState
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val serviceStore = remember(ctx) { ServiceConnections(ctx) }
    var serviceRevision by remember { mutableIntStateOf(0) }
    var serviceKind by remember { mutableStateOf("") }
    var serviceEdit by remember { mutableStateOf<JSONObject?>(null) }
    val serviceRows = remember(serviceRevision) { serviceStore.all() }
    if (serviceKind.isNotBlank())
        ServiceConnectionEditor(serviceKind, serviceEdit) {
            serviceRevision++
            serviceKind = ""
            serviceEdit = null
        }
    var connection by remember { mutableStateOf("") }
    var modelRef by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf(ApiProvider.DEEPSEEK) }
    val scrollStates = rememberSaveableStateHolder()
    var query by remember(connection) { mutableStateOf("") }
    var bulk by remember(connection) { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    val probeProgress = AgentService.current?.probeProgress(connection)
    val key = state.credentials.find { it.id == connection }
    val row = state.policy.models.find { it.ref == modelRef }
    fun close() {
        when {
            modelRef.isNotBlank() -> modelRef = ""
            adding || connection.isNotBlank() -> {
                connection = ""
                adding = false
                secret = ""
                feedback = ""
            }
            else -> back()
        }
    }
    androidx.activity.compose.BackHandler(adding || connection.isNotBlank()) { close() }
    LaunchedEffect(Unit) { AgentService.current?.perform("list_keys") }
    fun invoke(method: String, args: JSONObject, done: (JSONObject) -> Unit = {}) {
        val service =
            AgentService.current
                ?: run {
                    feedback = "服务尚未就绪，请稍后重试"
                    return
                }
        working = true
        service.perform(method, args) {
            working = false
            if (it is JSONObject) {
                feedback = it.optString("message")
                done(it)
            } else feedback = state.error
        }
    }
    SettingsPageLayout(
        title =
            when {
                row != null -> "模型详情"
                adding -> "添加连接"
                key != null -> "连接详情"
                else -> "模型与连接"
            },
        back = ::close,
    ) { inset ->
        key(connection, modelRef, adding) {
            scrollStates.SaveableStateProvider(
                listOf(connection, modelRef, adding).joinToString("/"),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding =
                        PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = inset + 10.dp,
                            bottom = pageBottomInset + 28.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            when {
                                row != null -> ModelDetails(row)
                                adding ->
                                    NewConnectionForm(
                                        busy = working || state.busy,
                                        feedback = feedback,
                                        saveLlm = { args ->
                                            invoke("save_connection", args) { result ->
                                                if (result.optString("id").isNotBlank()) {
                                                    connection = result.getString("id")
                                                    provider =
                                                        ApiProvider.entries.first {
                                                            it.id == args.getString("provider")
                                                        }
                                                    name = args.getString("name")
                                                    address = args.getString("address")
                                                    adding = false
                                                    secret = ""
                                                }
                                            }
                                        },
                                        savedService = {
                                            serviceRevision++
                                            close()
                                        },
                                    )
                                key != null -> {
                                    SettingsGroup {
                                        SettingsChoice(AppIcons.Globe, "提供商", provider.title) {
                                            dismiss ->
                                            ApiProvider.entries.forEach { p ->
                                                GlassMenuRow(
                                                    AppIcons.Globe,
                                                    p.title,
                                                    selected = p == provider,
                                                ) {
                                                    if (provider != p) {
                                                        secret = ""
                                                        address = p.baseUrl
                                                    }
                                                    provider = p
                                                    dismiss()
                                                }
                                            }
                                        }
                                    }
                                    DshaCard {
                                        KeyField("连接名称", name, "例如：个人连接", !working, false) {
                                            name = it
                                        }
                                        KeyField(
                                            "接口地址",
                                            address,
                                            provider.baseUrl,
                                            !working,
                                            false,
                                        ) {
                                            address = it
                                        }
                                        KeyField(
                                            "API Key",
                                            secret,
                                            key.masked,
                                            !working,
                                            true,
                                        ) {
                                            secret = it
                                        }
                                    }
                                    DshaButton(
                                        onClick = {
                                            invoke(
                                                "edit_connection",
                                                JSONObject()
                                                    .put("id", connection)
                                                    .put("name", name)
                                                    .put("key", secret)
                                                    .put("provider", provider.id)
                                                    .put("address", address),
                                            ) { result ->
                                                if (result.has("count")) close()
                                            }
                                        },
                                        enabled = !working && !state.busy && name.isNotBlank(),
                                    ) {
                                        DshaButtonLabel("保存")
                                    }
                                    if (key != null) {
                                        SettingsGroup {
                                            SettingsLink(AppIcons.Globe, "测试连接", key.status) {
                                                if (!working)
                                                    invoke(
                                                        "test_connection",
                                                        JSONObject().put("id", connection),
                                                    )
                                            }
                                            SettingsLink(
                                                AppIcons.Agents,
                                                "同步模型",
                                                if (working) "正在处理…" else "读取供应商模型列表",
                                            ) {
                                                if (!working)
                                                    invoke(
                                                        "sync_models",
                                                        JSONObject().put("id", connection),
                                                    )
                                            }
                                            SettingsLink(
                                                AppIcons.Spark,
                                                "测试所有模型能力",
                                                probeProgress?.let {
                                                    "已完成 ${it.completed}/${it.total} 项"
                                                } ?: "发送实际请求，可能计费",
                                            ) {
                                                if (!working && probeProgress == null) bulk = true
                                            }
                                            if (probeProgress != null)
                                                SettingsLink(
                                                    AppIcons.Stop,
                                                    if (probeProgress.stopping) "正在停止"
                                                    else "停止后续测试",
                                                    "当前请求完成后停止",
                                                ) {
                                                    AgentService.current?.finishCurrentProbe(
                                                        connection,
                                                    )
                                                }
                                        }
                                        if (feedback.isNotEmpty())
                                            Text(feedback, style = PrismTypography.footnote)
                                        SettingsSection("此连接的模型")
                                        ModelSearch(query) { query = it }
                                    }
                                }
                                else -> {
                                    SettingsSection("已添加的连接")
                                    ModelSearch(query, "搜索连接或标签") { query = it }
                                    SettingsGroup {
                                        state.credentials
                                            .filter { k ->
                                                matchesTags(
                                                    query,
                                                    listOf(
                                                        LLM_TAG,
                                                        k.name,
                                                        k.provider.title,
                                                        if (k.status == "未测试") "未连接" else k.status,
                                                    ),
                                                )
                                            }
                                            .forEach { k ->
                                                ModelListRow(
                                                    AppIcons.Key,
                                                    k.name,
                                                    buildList {
                                                        add(ModelTag(LLM_TAG))
                                                        add(ModelTag(k.provider.title))
                                                        add(
                                                            ModelTag(
                                                                if (k.status == "未测试") "未连接"
                                                                else k.status,
                                                                if (k.status == "已连接") TagColor.OK
                                                                else TagColor.STATUS,
                                                            ),
                                                        )
                                                    },
                                                ) {
                                                    connection = k.id
                                                    name = k.name
                                                    provider = k.provider
                                                    address =
                                                        k.address.ifEmpty {
                                                            k.provider.baseUrl(k.international)
                                                        }
                                                    secret = ""
                                                }
                                            }
                                        serviceRows
                                            .filter {
                                                matchesTags(
                                                    query,
                                                    listOf(
                                                        it.getString("name"),
                                                        it.getString("kind"),
                                                        it.getString("provider"),
                                                    ),
                                                )
                                            }
                                            .forEach { row ->
                                                ModelListRow(
                                                    AppIcons.Key,
                                                    row.getString("name"),
                                                    listOf(
                                                        ModelTag(row.getString("kind")),
                                                        ModelTag(row.getString("provider")),
                                                    ),
                                                ) {
                                                    serviceEdit = row
                                                    serviceKind = row.getString("kind")
                                                }
                                            }
                                        SettingsLink(AppIcons.Add, "添加连接", "") {
                                            adding = true
                                            name = ""
                                            secret = ""
                                            provider = ApiProvider.DEEPSEEK
                                            address = provider.baseUrl
                                        }
                                    }
                                    ApiRechargeSettings()
                                }
                            }
                        }
                    }
                    if (!adding && row == null && key != null) {
                        val models =
                            state.policy.models.filter {
                                it.connection.id == connection && it.matches(query)
                            }
                        items(models, key = { it.ref }) { model ->
                            SettingsGroup {
                                ModelListRow(
                                    AppIcons.Agents,
                                    model.model.title,
                                    model.tags(),
                                    modelTitle = true,
                                ) {
                                    modelRef = model.ref
                                }
                            }
                        }
                        if (models.isEmpty())
                            item {
                                Text(
                                    "没有匹配的模型",
                                    style = PrismTypography.footnote,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        item {
                            DshaTonalButton(
                                onClick = { deleting = true },
                                enabled = !working && !state.busy,
                            ) {
                                DshaButtonLabel("删除连接")
                            }
                        }
                    }
                }
            }
        }
    }
    if (bulk && key != null) {
        val count =
            state.policy.models
                .filter { it.connection.id == key.id }
                .sumOf { it.probeOperations().size }
        WhaleSheet(
            "测试所有模型能力？",
            "将通过「${key.name}」最多发送 ${count} 次实际测试请求，可能包含生图或语音。测试会消耗 API 额度，供应商可能计费。",
            { bulk = false },
        ) {
            DshaActionRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshaTonalButton(onClick = { bulk = false }) { DshaButtonLabel("取消") }
                DshaTonalButton(
                    onClick = {
                        bulk = false
                        invoke(
                            "probe_connection",
                            JSONObject().put("id", key.id).put("confirmed", true),
                        )
                    },
                    enabled = count > 0 && !working,
                ) {
                    DshaButtonLabel("确认测试")
                }
            }
        }
    }
    if (deleting)
        WhaleSheet("删除连接？", "将移除此连接的密钥。", { deleting = false }) {
            DshaActionRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshaTonalButton(onClick = { deleting = false }) { DshaButtonLabel("取消") }
                DshaTonalButton(
                    onClick = {
                        deleting = false
                        invoke("delete_key", JSONObject().put("id", connection)) { close() }
                    },
                ) {
                    DshaButtonLabel("删除")
                }
            }
        }
}

@Composable
internal fun ModelDetails(row: ConnectedModel) {
    var probe by remember(row.ref) { mutableStateOf(false) }
    var testing by remember(row.ref) { mutableStateOf(false) }
    var feedback by remember(row.ref) { mutableStateOf("") }
    Text(row.model.title, style = PrismTypography.body)
    Text(
        row.model.id,
        style = PrismTypography.footnote,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SettingsSection("原生能力")
    if (row.labels.isNotEmpty())
        Text(row.labels.joinToString(" · "), style = PrismTypography.footnote)
    SettingsGroup {
        Operation.entries.forEach { op ->
            val supported = row.support[op]
            ToggleSetting(
                if (op == Operation.VISION) "图片输入" else op.title,
                when (supported) {
                    true -> "此连接的模型支持"
                    false -> "此模型不支持"
                    null -> "待验证"
                },
                row.allows(op),
                supported == true,
            ) {
                updateModel("model", row.ref, op.field, it)
            }
        }
    }
    SettingsGroup {
        SettingsLink(AppIcons.Globe, "测试模型能力", if (testing) "测试中…" else feedback) {
            if (!testing) probe = true
        }
    }
    if (probe)
        WhaleSheet("测试模型能力", "选择一项操作，向此连接发送一次示例请求。供应商可能计费。", { probe = false }) {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                Operation.entries
                    .filter {
                        row.support[it] != false && it !in row.disabled && supportsProbe(row, it)
                    }
                    .forEach { op ->
                        SettingsLink(AppIcons.Spark, op.title, "") {
                            probe = false
                            testing = true
                            AgentService.current?.perform(
                                "probe_model",
                                JSONObject().put("ref", row.ref).put("field", op.field),
                            ) {
                                testing = false
                                feedback =
                                    (it as? JSONObject)?.optString("message")
                                        ?: AssistantState.error
                            }
                        }
                    }
            }
        }
}

@Composable
internal fun AgentModelSettings(connections: () -> Unit) {
    val policy = AssistantState.policy
    var picker by remember { mutableStateOf("") }
    var workerQuery by remember { mutableStateOf("") }
    SettingsSection("主 Agent")
    SettingsGroup {
        SettingsLink(
            AppIcons.Agents,
            "已允许 ${policy.options(Operation.CHAT).count { it.visible }} 个模型作为主 Agent",
            "设置聊天模型及顺序",
        ) {
            picker = "main"
        }
    }
    SettingsSection("Ultra 协作")
    DshaCard {
        Text("最大并发数 · ${ExperienceSettings.maxAgents} 个子 Agent", style = PrismTypography.body)
        CleanSlider(
            ExperienceSettings.maxAgents.toFloat(),
            { ExperienceSettings.maxAgents = it.toInt() },
            valueRange = 1f..8f,
            steps = 6,
            onValueChangeFinished = ExperienceSettings::save,
        )
    }
    SettingsGroup {
        SettingsLink(
            AppIcons.Agents,
            "已允许 ${policy.models.count { it.agent && it.authorized }} 个模型作为子 Agent",
            "查看模型与许可",
            {
                workerQuery = ""
                picker = "workers"
            },
        )
    }
    SettingsSection("多模态模型默认调用")
    SettingsGroup {
        Operation.tools.forEach { op ->
            SettingsLink(
                AppIcons.Spark,
                op.title,
                policy.targets(op).let { rows ->
                    rows.firstOrNull()?.label.orEmpty() +
                        if (rows.isEmpty()) "未启用"
                        else if (rows.size > 1) " · ${rows.size - 1} 个回退" else ""
                },
            ) {
                picker = op.field
            }
        }
    }
    if (picker == "main") {
        WhaleSheet("主 Agent 模型", "拖动调整聊天列表顺序", { picker = "" }) {
            ToolRouteList(
                policy,
                Operation.CHAT,
                { action, ref, enabled, before ->
                    if (action == "enableTarget") updateModel("model", ref, "visible", enabled)
                    else updateModel(action, ref, Operation.CHAT.field, enabled, before)
                },
            ) {
                picker = ""
                connections()
            }
        }
    } else if (picker == "workers") {
        WhaleSheet("子 Agent 模型", "", { picker = "" }) {
            Column(Modifier.fillMaxWidth()) {
                ModelSearch(workerQuery) { workerQuery = it }
                val eligible = policy.models.filter { it.agent && it.matches(workerQuery) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(eligible, key = { it.ref }) { row ->
                        ModelListRow(
                            AppIcons.Agents,
                            row.model.title,
                            listOf(ModelTag(row.connection.name)) + row.tags(),
                            row.authorized,
                            modelTitle = true,
                        ) {
                            updateModel("model", row.ref, "worker", !row.authorized)
                        }
                    }
                    if (eligible.isEmpty()) item { Text("没有匹配的可用模型", Modifier.padding(16.dp)) }
                }
            }
        }
    } else if (picker.isNotEmpty()) {
        val op = Operation.tools.single { it.field == picker }
        WhaleSheet(op.title, "默认按顺序尝试已开启的模型；指定模型时只调用该模型", { picker = "" }) {
            ToolRouteList(
                policy,
                op,
                { action, ref, enabled, before ->
                    updateModel(action, ref, op.field, enabled, before)
                },
            ) {
                picker = ""
                connections()
            }
        }
    }
}
