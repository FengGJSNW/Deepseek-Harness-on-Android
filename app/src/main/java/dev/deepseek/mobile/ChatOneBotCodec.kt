package dev.deepseek.mobile

import org.json.JSONArray
import org.json.JSONObject

/** v11 string messages are CQ-coded unless auto_escape is explicitly enabled. */
internal object ChatOneBotCodec {
    fun parse(message: String, autoEscape: Boolean = false): JSONArray {
        require(message.length <= 65536) { "消息文字过长" }
        if (autoEscape) return JSONArray().put(segment("text", chatJson("text" to message)))
        val out = JSONArray()
        var offset = 0
        fun append(type: String, data: JSONObject) {
            require(out.length() < 64) { "消息段过多" }
            out.put(segment(type, data))
        }
        while (offset < message.length) {
            val begin = message.indexOf("[CQ:", offset)
            if (begin < 0) {
                append("text", chatJson("text" to unescape(message.substring(offset), false)))
                break
            }
            if (begin > offset)
                append(
                    "text",
                    chatJson("text" to unescape(message.substring(offset, begin), false)),
                )
            val end = message.indexOf(']', begin + 4)
            require(end >= 0) { "CQ 消息段未闭合" }
            val fields = message.substring(begin + 4, end).split(',')
            val type = fields.first()
            require(type.matches(Regex("[a-z_]+"))) { "CQ 消息段类型无效" }
            val data = JSONObject()
            for (field in fields.drop(1)) {
                val split = field.indexOf('=')
                require(split > 0) { "CQ 消息段参数无效" }
                val key = field.substring(0, split)
                require(key.matches(Regex("[a-zA-Z_]+")) && !data.has(key)) { "CQ 参数重复或无效" }
                data.put(key, unescape(field.substring(split + 1), true))
            }
            append(type, data)
            offset = end + 1
        }
        if (out.length() == 0) out.put(segment("text", chatJson("text" to "")))
        return out
    }

    fun render(chain: JSONArray): String = buildString {
        for (segment in chain.completionObjects()) {
            val type = segment.getString("type")
            val data = segment.getJSONObject("data")
            if (type == "text") append(escape(data.getString("text"), false))
            else {
                append("[CQ:").append(type)
                data.keys().forEach { key ->
                    append(',')
                        .append(key)
                        .append('=')
                        .append(escape(data.get(key).toString(), true))
                }
                append(']')
            }
        }
    }

    private fun escape(value: String, parameter: Boolean): String =
        value.replace("&", "&amp;").replace("[", "&#91;").replace("]", "&#93;").let {
            if (parameter) it.replace(",", "&#44;") else it
        }

    private fun unescape(value: String, parameter: Boolean): String =
        value
            .replace("&#91;", "[")
            .replace("&#93;", "]")
            .let { if (parameter) it.replace("&#44;", ",") else it }
            .replace("&amp;", "&")

    private fun segment(type: String, data: JSONObject) = chatJson("type" to type, "data" to data)
}

internal class ChatOneBotUnsupported(action: String) : IllegalArgumentException("不支持的动作 $action")
