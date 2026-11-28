package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Configuration and identity form a single full-screen route, with no persona wizard. */
@Composable
internal fun RoleCreatePage(close: () -> Unit, created: (String) -> Unit) {
    val client = LocalRoleChat.current
    var profiles by remember { mutableStateOf(emptyList<JSONObject>()) }
    var selected by rememberSaveable(client.service) { mutableStateOf("") }
    var name by rememberSaveable(client.service) { mutableStateOf("") }
    var bio by rememberSaveable(client.service) { mutableStateOf("") }
    var avatar by rememberSaveable(client.service) { mutableStateOf("") }
    var uploading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(client.service, attempt) {
        loading = true
        try {
            val result = client.get("profiles")
            profiles = result.items("items")
            if (profiles.none { it.optString("id") == selected })
                selected =
                    result.optString("default").takeIf { id ->
                        profiles.any { it.optString("id") == id }
                    } ?: profiles.firstOrNull()?.optString("id").orEmpty()
            error = ""
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = e.localizedMessage ?: "配置读取失败"
        } finally {
            loading = false
        }
    }
    androidx.activity.compose.BackHandler(onBack = close)
    SettingsEditorContent("创建角色", close) {
        SettingsSection("聊天配置")
        SettingsGroup {
            SettingsChoice(
                AppIcons.WorkspaceTabs,
                "选择配置",
                profiles.firstOrNull { it.optString("id") == selected }?.optString("name")
                    ?: if (loading) "正在读取" else "暂无可用配置",
            ) { dismiss ->
                profiles.forEach { profile ->
                    GlassMenuRow(
                        AppIcons.Description,
                        profile.getString("name"),
                        profile.optString("description"),
                        profile.optString("id") == selected,
                    ) {
                        selected = profile.getString("id")
                        dismiss()
                    }
                }
            }
        }
        SettingsSection("角色资料")
        Column(
            Modifier.fillMaxWidth().testTag("create-role-profile"),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            DshaCard(spacing = 18.dp) {
                AvatarChoice(avatar, "new-role", name.ifBlank { "角色" }, { uploading = it }) {
                    avatar = it
                }
                DshaInputField(
                    "昵称",
                    name,
                    { name = it.take(120) },
                    Modifier.testTag("field-昵称"),
                    outlined = false,
                )
                DshaInputField(
                    "简介",
                    bio,
                    { bio = it.take(4000) },
                    Modifier.testTag("field-简介"),
                    lines = 3,
                    outlined = false,
                )
            }
            if (error.isNotBlank()) {
                Text(
                    error,
                    color = MaterialTheme.colorScheme.error,
                    style = PrismTypography.footnote,
                )
                if (profiles.isEmpty())
                    DshaButton({ attempt++ }, style = DshaButtonStyle.Tonal) {
                        DshaButtonLabel("重新读取配置")
                    }
            }
            DshaButton(
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            val result =
                                client.post(
                                    "role",
                                    chatJson(
                                        "config" to selected,
                                        "name" to name.trim(),
                                        "bio" to bio,
                                        "avatar" to avatar,
                                    ),
                                )
                            client.refresh()
                            created(result.getString("room"))
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            error = e.localizedMessage ?: "创建失败，请重试"
                        } finally {
                            saving = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("create-role-submit"),
                enabled =
                    !loading &&
                        !saving &&
                        !uploading &&
                        client.online &&
                        name.isNotBlank() &&
                        profiles.any { it.optString("id") == selected },
            ) {
                DshaButtonLabel(if (saving) "正在创建" else "创建并开始聊天")
            }
        }
    }
}
