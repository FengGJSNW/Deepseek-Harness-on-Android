package dev.deepseek.mobile

import org.json.JSONObject

/** Some document providers return no MIME even for an ordinary named video. */
internal fun chatAttachmentMime(name: String, provided: String?): String {
    val mime = provided.orEmpty().substringBefore(';').trim().lowercase()
    if (mime.isNotEmpty() && mime != "application/octet-stream") return mime
    return when (name.substringAfterLast('.', "").lowercase()) {
        "mp4",
        "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "3gp" -> "video/3gpp"
        else -> mime.ifBlank { "application/octet-stream" }
    }
}

internal fun ChatVideoCache.importPart(
    turn: ChatTurnRequest,
    bytes: ByteArray,
    name: String,
    mime: String,
): JSONObject {
    require(mime.startsWith("video/")) { "请选择视频文件" }
    val entry = importVideo(turn, bytes.inputStream(), bytes.size.toLong())
    return part("video-" + entry.id, name, mime)
}

internal fun ChatVideoCache.part(
    id: String,
    name: String = "视频",
    mime: String = "",
): JSONObject {
    require(id.startsWith("video-")) { "视频标识无效" }
    val entry =
        metadata(id.removePrefix("video-"))
            ?: throw ChatVideoException("expired", "视频缓存已过期，请重新发送视频。")
    return chatJson(
        "type" to "video",
        "id" to id,
        "name" to name.filterNot(Char::isISOControl).take(180).ifBlank { "视频" },
        "mime" to
            chatAttachmentMime(name, mime)
                .take(80)
                .takeIf { it.matches(Regex("video/[a-zA-Z0-9.+-]+")) }
                .orEmpty()
                .ifBlank { "video/mp4" },
        "size" to entry.size,
        "temporary" to true,
    )
}
