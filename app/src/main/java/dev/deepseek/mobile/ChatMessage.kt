package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

/** 聊天消息：用户/助手气泡、Markdown文字与本地图片。 */
@Composable
internal fun ChatMessage(
    entry: ChatEntry,
    showHeader: Boolean = true,
    onUserTextExpand: () -> Unit = {},
    replyParts: List<String>? = null,
    selectionPath: String = "",
) {
    val id = remember { java.util.UUID.randomUUID().toString() }
    val message =
        remember(id, entry.type) {
            SelectionMessage(id, if (entry.type == "user") "user" else "assistant")
        }
    CompositionLocalProvider(LocalSelectionMessage provides message) {
        ChatMessageBody(entry, showHeader, onUserTextExpand, replyParts, selectionPath)
    }
}

@Composable
private fun ChatMessageBody(
    entry: ChatEntry,
    showHeader: Boolean = true,
    onUserTextExpand: () -> Unit = {},
    replyParts: List<String>? = null,
    selectionPath: String = "",
) {
    if (entry.type == "terminal") {
        TerminalCard(entry.text)
        return
    }
    if (entry.type == "system") {
        val failed = entry.text.contains("失败") || entry.text.startsWith("Error", ignoreCase = true)
        Surface(
            color = if (failed) Color(0xFFFFF5F3) else Color(0xFFF6F5F2),
            shape = ContinuousShape(10.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    if (failed) AppIcons.ShieldOff else AppIcons.Description,
                    null,
                    Modifier.padding(top = 2.dp).size(15.dp),
                    tint = if (failed) Color(0xFFB14940) else ReadingStyle.secondary,
                )
                Text(
                    entry.text,
                    Modifier.padding(start = 8.dp),
                    color = if (failed) Color(0xFF96564D) else ReadingStyle.secondary,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                )
            }
        }
        return
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (entry.type == "user") Alignment.End else Alignment.Start,
    ) {
        if (entry.type == "assistant" && showHeader)
            androidx.compose.foundation.text.selection.DisableSelection {
                AgentMessageHeader(AgentIdentity.name)
            }
        if (entry.images.isNotEmpty()) {
            if (entry.type == "user")
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    entry.images.forEach { AttachmentImage(it, 66) }
                }
            else
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    entry.images.forEach { AttachmentImage(it, 66, preview = false) }
                }
        }
        entry.files.forEach { AttachmentCard(it, upload = entry.type == "user") }
        if (entry.text.isNotBlank()) {
            if (entry.type == "user") {
                Surface(
                    color = Color(0xFFF1F1F1),
                    shape = ContinuousShape(18.dp, 18.dp, 4.dp, 18.dp),
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    UserMessageText(
                        entry.text,
                        Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
                        style =
                            LocalTextStyle.current.copy(
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                fontFamily = DshaFonts.family(FontRole.BODY),
                            ),
                        onExpand = onUserTextExpand,
                    )
                }
            } else {
                WorkReplyText(
                    replyParts ?: listOf(entry.text),
                    Modifier.widthIn(max = 700.dp).padding(vertical = 3.dp),
                    selectionPath,
                )
                if (
                    (entry.text.contains("多模态模型默认调用") || entry.text.contains("能力工具")) &&
                        (entry.text.contains("设置") || entry.text.contains("配置"))
                ) {
                    val navigate = LocalSettingsNavigation.current
                    DshaTonalButton(onClick = { navigate("agents") }) {
                        DshaButtonLabel("打开多模态模型设置")
                    }
                }
            }
        }
    }
}

@Composable
internal fun AgentMessageHeader(name: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AgentAvatar(40.dp)
        Text(name, Modifier.padding(start = 8.dp), fontSize = 12.sp, color = WhaleMuted)
    }
}

@Composable
internal fun AttachmentImage(id: String, size: Int, preview: Boolean = true) {
    val ctx = LocalContext.current
    val jobs = rememberCoroutineScope()
    val open = {
        jobs.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    AttachmentStore(ctx).legacyImage(id, AssistantState.current.id)
                }
            }
                .onSuccess { FilePreviewState.open(it.id) }
                .onFailure { AgentService.current?.toast("图片已不可用") }
        }
        Unit
    }
    if (!preview) {
        DshaInteractiveRow(AppIcons.Image, "图片附件", "点击预览", compact = true, onClick = open)
        return
    }
    val bitmap by
        produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, id) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val options =
                            android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                        android.graphics.BitmapFactory.decodeFile(
                                java.io.File(ctx.filesDir, "screens/$id.jpg").path,
                                options,
                            )
                            ?.asImageBitmap()
                    }
                        .getOrNull()
                }
        }
    if (bitmap != null)
        Image(
            bitmap!!,
            "预览图片",
            Modifier.size(size.dp).clip(ContinuousShape(10.dp)).clickable(onClick = open),
        )
}
