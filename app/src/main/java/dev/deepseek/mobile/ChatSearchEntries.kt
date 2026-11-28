package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import org.json.JSONObject

/** A short-lived index of existing cache only. The history callback must never fetch remotely. */
internal fun buildChatSearchIndex(
    serviceId: String,
    snapshot: JSONObject,
    history: (String) -> List<JSONObject>,
): DrawerSearchIndex {
    if (serviceId.isBlank()) return DrawerSearchIndex()
    val names = snapshot.items("roles").associate { it.optString("id") to it.optString("name") }
    val records = mutableListOf<DrawerSearchItem>()
    var remainingMessages = 2000
    var remainingCharacters = 1_000_000
    val rooms =
        snapshot
            .items("rooms")
            .filter { it.optString("id").isNotBlank() }
            .distinctBy { it.optString("id") }
            .sortedByDescending { it.optLong("time") }
            .take(100)
    for (room in rooms) {
        if (Thread.currentThread().isInterrupted) throw CancellationException("搜索已取消")
        val roomId = room.getString("id")
        val title = room.optString("name").ifBlank { "聊天" }
        records +=
            DrawerSearchItem(
                id = "chat:$serviceId:$roomId",
                kind = DrawerSearchKind.CHATS,
                title = title,
                detail = room.optString("summary"),
                target = roomId,
                updatedAt = room.optLong("time"),
                terms = room.ids("members").map { names[it].orEmpty() },
                chatServiceId = serviceId,
                chatRoomId = roomId,
            )
        if (remainingMessages <= 0 || remainingCharacters <= 0) continue
        val cached =
            try {
                history(roomId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        for (message in cached.takeLast(200).asReversed().distinctBy { it.optString("id") }) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("搜索已取消")
            if (remainingMessages <= 0 || remainingCharacters <= 0) break
            remainingMessages--
            val id = message.optString("id")
            if (
                id.isBlank() ||
                    message.optString("room", roomId) != roomId ||
                    message.optString("status") in setOf("withdrawn", "deleted")
            )
                continue
            val body = buildString {
                val limit = minOf(16_384, remainingCharacters)
                for (part in message.items("parts")) {
                    if (length >= limit) break
                    val text =
                        when (part.optString("type")) {
                            "text" -> part.optString("text")
                            "image",
                            "audio",
                            "video",
                            "file",
                            "sticker" -> part.optString("name")
                            else -> ""
                        }
                    if (text.isBlank()) continue
                    if (isNotEmpty()) append('\n')
                    append(text.take(limit - length))
                }
            }
            if (body.isBlank()) continue
            remainingCharacters -= body.length
            records +=
                DrawerSearchItem(
                    id = "message:$serviceId:$roomId:$id",
                    kind = DrawerSearchKind.CHATS,
                    title = title,
                    detail =
                        if (message.optString("author") == "user") "你"
                        else names[message.optString("author")].orEmpty(),
                    target = roomId,
                    updatedAt = message.optLong("stamp"),
                    chatServiceId = serviceId,
                    chatRoomId = roomId,
                    chatMessageId = id,
                    snippet = body,
                )
        }
    }
    return DrawerSearchIndex(records.sortedByDescending { it.updatedAt }, notice = "仅搜索已缓存的近期消息")
}

internal fun chatSearchSnippet(body: String, query: String, limit: Int = 120): String {
    require(limit >= 16)
    val words =
        query.trim().split(Regex("\\s+")).map { it.removePrefix("#") }.filter { it.isNotBlank() }
    val hit = words.map { body.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
    var start = (hit - 24).coerceAtLeast(0)
    if (start > 0 && body[start].isLowSurrogate() && body[start - 1].isHighSurrogate()) start--
    var end = minOf(body.length, start + limit)
    if (
        end < body.length &&
            end > 0 &&
            body[end - 1].isHighSurrogate() &&
            body[end].isLowSurrogate()
    )
        end--
    return (if (start > 0) "…" else "") +
        body.substring(start, end).replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim() +
        if (end < body.length) "…" else ""
}
