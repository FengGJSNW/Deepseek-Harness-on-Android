package dev.deepseek.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.harness.InstalledSkill
import kotlinx.coroutines.*

@Composable
internal fun SkillSettings(projectId: String) {
    val context = LocalContext.current
    val store = remember { HarnessCoordinator.get(context).skills }
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(emptyList<InstalledSkill>()) }
    var currentProject by remember(projectId) { mutableStateOf(false) }
    var uninstall by remember { mutableStateOf<InstalledSkill?>(null) }
    var restore by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<Pair<InstalledSkill, String>?>(null) }
    val owner = if (currentProject) projectId else ""
    fun change(block: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val loaded =
                    withContext(Dispatchers.IO) {
                        block()
                        store.list() to store.builtinIssue()
                    }
                items = loaded.first
                status = loaded.second ?: "已保存"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status = error.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(store) {
        try {
            val loaded = withContext(Dispatchers.IO) { store.list() to store.builtinIssue() }
            items = loaded.first
            status = loaded.second.orEmpty()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            status = error.message.orEmpty()
        }
    }
    if (restore) {
        WhaleSheet("恢复内置技能？", "恢复六项内置技能并启用。已导入的同名技能会保留，仍优先使用。", { restore = false }) {
            DshaActionRow {
                DshaTonalButton(onClick = { restore = false }) { DshaButtonLabel("取消") }
                DshaTonalButton(
                    onClick = {
                        restore = false
                        change { store.restoreBuiltins() }
                    },
                    enabled = !busy,
                ) {
                    DshaButtonLabel("恢复")
                }
            }
        }
    }
    uninstall?.let { skill ->
        WhaleSheet(
            if (skill.builtin) "移除内置技能？" else "卸载技能？",
            if (skill.builtin) "${skill.name} 将从技能列表移除，不会在重启后自动恢复。"
            else skill.name + " 将从当前安装范围移除。",
            { uninstall = null },
        ) {
            DshaActionRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshaTonalButton(onClick = { uninstall = null }) { DshaButtonLabel("取消") }
                DshaTonalButton(
                    onClick = {
                        change { store.remove(skill.id) }
                        uninstall = null
                    },
                ) {
                    DshaButtonLabel(if (skill.builtin) "移除" else "卸载")
                }
            }
        }
    }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                change {
                    val input = context.contentResolver.openInputStream(uri) ?: error("无法打开技能包")
                    store.install(input, owner)
                }
        }
    SettingsStatusCard(
        AppIcons.Spark,
        "安装 Agent Skills",
        "内置技能开箱可用，正文按需读取。也可导入 SKILL.md 或 ZIP；同名自定义技能优先。",
    )
    if (projectId.isNotBlank())
        SettingsGroup {
            ToggleSetting("仅当前项目", "关闭时管理所有会话共享的技能", currentProject) { currentProject = it }
        }
    DshaActionRow {
        DshaButton(onClick = { pick.launch(arrayOf("*/*")) }, enabled = !busy) {
            DshaButtonLabel("导入技能包")
        }
        if (!currentProject) {
            DshaTonalButton(onClick = { restore = true }, enabled = !busy) {
                DshaButtonLabel("恢复内置")
            }
        }
    }
    val visible = items.filter { it.projectId == owner }
    SectionLabel(if (currentProject) "当前项目的技能" else "共享技能")
    if (visible.isEmpty()) SettingsStatusCard(AppIcons.FolderOpen, "还没有安装技能")
    visible.forEach { item ->
        SettingsGroup {
            ToggleSetting(
                item.name,
                (if (item.builtin) "内置 · " else "自定义 · ") + item.description,
                item.enabled,
            ) { enabled ->
                if (enabled)
                    scope.launch {
                        try {
                            preview = item to withContext(Dispatchers.IO) { store.preview(item.id) }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            status = error.message.orEmpty()
                        }
                    }
                else change { store.enable(item.id, false) }
            }
            DshaActionRow(
                Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshaButton(
                    style = DshaButtonStyle.Tonal,
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            try {
                                preview =
                                    item to withContext(Dispatchers.IO) { store.preview(item.id) }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                status = error.message.orEmpty()
                            }
                        }
                    },
                ) {
                    DshaButtonLabel("查看指令")
                }
                DshaButton(
                    style = DshaButtonStyle.Tonal,
                    enabled = !busy,
                    onClick = { uninstall = item },
                ) {
                    DshaButtonLabel(if (item.builtin) "移除" else "卸载")
                }
            }
        }
    }
    SettingsSection("Codex 技能包")
    SettingsGroup {
        for ((name, detail) in
            listOf(
                "skill-creator" to "创建、整理和验证技能包",
                "skill-installer" to "查找与安装 Codex 技能的参考工作流",
            )) {
            val installed = visible.any { it.name == name }
            SettingsLink(AppIcons.Spark, name, if (installed) "已安装" else detail) {
                if (!installed)
                    change { store.install(context.assets.open("skills/$name.zip"), owner) }
            }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotBlank())
        SettingsStatusCard(
            if (status == "已保存") AppIcons.Check else AppIcons.Description,
            status,
            announce = true,
        )
    preview?.let { (item, body) ->
        WhaleSheet(item.name, "正文按需读取，不会安装程序或增加工具权限。", { preview = null }) {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                Text(body, fontSize = 13.sp, lineHeight = 20.sp)
            }
            if (!item.enabled)
                DshaButton(
                    onClick = {
                        preview = null
                        change { store.enable(item.id, true) }
                    },
                ) {
                    DshaButtonLabel("启用技能")
                }
        }
    }
}
