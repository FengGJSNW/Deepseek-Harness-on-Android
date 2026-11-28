package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun ChatOutboxActions(c: RoleChatClient, message: JSONObject) {
    val service = c.service
    val room = message.getString("room")
    val id = message.getString("id")
    var open by remember(service, room, id) { mutableStateOf(false) }
    var conflict by remember(service, room, id) { mutableStateOf<String?>(null) }
    var feedback by remember(service, room, id) { mutableStateOf("") }
    val sending = message.optString("status") == "sending"
    val restorable = message.optBoolean("can_restore_draft")
    fun result(value: ChatOutboxResult) {
        feedback = value.message
        conflict = value.draftConflict
        if (value.done) open = false
    }
    DshaTonalButton(
        onClick = {
            open = true
            conflict = null
            feedback = ""
        },
    ) {
        DshaButtonLabel("待发操作")
    }
    if (open)
        WhaleSheet("待发消息", close = { open = false }) {
            Text(
                when {
                    sending -> "请求已经发出，正在等待回执。停止重试不会撤回当前请求。"
                    restorable -> "可取消发送，或把正文、附件和提及转回草稿。"
                    else -> "发送结果尚不确定，或记录来自备份。远端可能已经收到，请先核对会话；移除本地记录不是撤回。"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (feedback.isNotBlank()) {
                Spacer(androidx.compose.ui.Modifier.height(12.dp))
                Text(feedback, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(androidx.compose.ui.Modifier.height(16.dp))
            if (conflict != null)
                DshaActionRow {
                    DshaTonalButton(
                        onClick = { result(c.restorePending(service, room, id, conflict)) },
                    ) {
                        DshaButtonLabel("替换现有草稿")
                    }
                    DshaTonalButton(
                        onClick = {
                            conflict = null
                            feedback = "现有草稿已保留"
                        },
                    ) {
                        DshaButtonLabel("保留现有草稿")
                    }
                }
            else
                DshaActionRow {
                    DshaTonalButton(onClick = { result(c.cancelPending(service, room, id)) }) {
                        DshaButtonLabel(
                            if (sending) "停止后续重试" else if (restorable) "取消发送" else "移除本地记录",
                        )
                    }
                    DshaTonalButton(
                        onClick = { result(c.restorePending(service, room, id)) },
                        enabled = restorable,
                    ) {
                        DshaButtonLabel("转回草稿")
                    }
                    DshaTonalButton(
                        onClick = { result(c.retryPending(service, room, id)) },
                        enabled = !sending,
                    ) {
                        DshaButtonLabel("重试发送")
                    }
                }
        }
}
