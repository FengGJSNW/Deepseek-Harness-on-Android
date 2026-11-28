package dev.deepseek.mobile

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** Metadata-only discovery. Every request stays on the configured origin. */
internal fun discoverModels(
    credential: ApiCredential,
    sync: Boolean,
    open: (ApiCredential, String, Int, Boolean) -> HttpURLConnection,
): JSONArray {
    val info = credential.info
    val host = info.catalogHost()
    val uri = URI(info.address.ifBlank { info.provider.baseUrl(info.international) })
    val gemini = host == "generativelanguage.googleapis.com"
    val aliyun = host.endsWith(".maas.aliyuncs.com") || host == "dashscope-us.aliyuncs.com"
    val base =
        when {
            gemini -> uri.resolve("/v1beta").toString()
            aliyun -> uri.resolve("/api/v1").toString()
            else -> null
        }
    val key = base?.let { ApiCredential(info.copy(address = it), credential.secret) } ?: credential
    fun get(path: String): JSONObject {
        val connection = open(key, path, 20000, false)
        try {
            if (gemini) {
                connection.setRequestProperty("Authorization", "")
                connection.setRequestProperty("x-goog-api-key", key.secret)
            }
            connection.requireSuccess(info.provider)
            val body = connection.inputStream.readApiBytes(8 * 1024 * 1024).toString(Charsets.UTF_8)
            return if (host == "api.mistral.ai" && body.trimStart().startsWith("["))
                JSONObject().put("data", JSONArray(body))
            else JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }
    val rows = linkedMapOf<String, JSONObject>()
    var pageNumber = 1
    var cursor = ""
    val cursors = mutableSetOf<String>()
    do {
        val encoded = URLEncoder.encode(cursor, "UTF-8")
        val path =
            when {
                gemini ->
                    "/models?pageSize=100" + if (cursor.isEmpty()) "" else "&pageToken=$encoded"
                aliyun -> "/models?page_size=100&page_no=$pageNumber"
                host == "openrouter.ai" -> "/models?output_modalities=all"
                cursor.isNotEmpty() -> "/models?after_id=$encoded"
                else -> "/models"
            }
        val page = get(path)
        val output = page.optJSONObject("output")
        val entries =
            when {
                gemini -> page.getJSONArray("models")
                aliyun -> page.getJSONObject("output").getJSONArray("models")
                else -> page.getJSONArray("data")
            }
        for (row in entries.completionObjects()) {
            val id =
                when {
                    gemini -> row.getString("name").removePrefix("models/")
                    aliyun -> row.getString("model")
                    else -> row.getString("id")
                }
            require(id.isNotBlank() && id.length <= 200) { "供应商返回了无效的模型 ID" }
            rows[id] = row.put("id", id)
        }
        cursor =
            when {
                !sync -> ""
                gemini -> page.optString("nextPageToken")
                aliyun && rows.size < (output?.optInt("total") ?: 0) && entries.length() > 0 ->
                    (pageNumber + 1).toString()
                page.optBoolean("has_more") -> page.getString("last_id")
                else -> ""
            }
        check(
            rows.size <= 10000 && pageNumber++ <= 200 && (cursor.isEmpty() || cursors.add(cursor)),
        ) {
            "模型列表分页无效"
        }
    } while (cursor.isNotEmpty())

    fun enrich(path: String, array: String, update: (JSONObject, JSONObject) -> Unit) {
        val page =
            try {
                get(path)
            } catch (failure: ProviderFailure) {
                if (failure.status == 404 || failure.status == 405) return
                throw failure
            }
        for (extra in page.getJSONArray(array).completionObjects()) {
            val ids =
                listOf(extra.getString("id")) + extra.optJSONArray("aliases").values().orEmpty()
            ids.forEach { id -> rows[id]?.let { update(it, extra) } }
        }
    }
    if (sync && host == "api.x.ai") {
        enrich("/language-models", "models") { row, extra ->
            for (field in listOf("input_modalities", "output_modalities", "context_length")) if (
                !extra.isNull(field)
            )
                row.put(field, extra.get(field))
            extra.optJSONObject("capabilities")?.let { richer ->
                val caps = row.optJSONObject("capabilities") ?: JSONObject()
                richer.keys().forEach { field ->
                    if (!richer.isNull(field)) caps.put(field, richer.get(field))
                }
                row.put("capabilities", caps)
            }
        }
        enrich("/image-generation-models", "models") { row, _ ->
            val caps = row.optJSONObject("capabilities") ?: JSONObject()
            row.put("capabilities", caps.put("image_generation", true))
        }
    }
    if (sync && host in setOf("api.siliconflow.cn", "api.siliconflow.com")) {
        for ((type, field) in
            mapOf(
                "chat" to "chat",
                "text-to-image" to "image_generation",
                "speech-to-text" to "transcription",
                "embedding" to "向量嵌入",
                "reranker" to "重排序",
                "text-to-video" to "视频生成",
                "image-to-image" to "图像编辑",
            )) {
            enrich("/models?sub_type=$type", "data") { row, _ ->
                if (Operation.entries.any { it.field == field }) {
                    val caps = row.optJSONObject("capabilities") ?: JSONObject()
                    row.put("capabilities", caps.put(field, true))
                } else {
                    val tags = row.optJSONArray("catalog_labels") ?: JSONArray()
                    row.put("catalog_labels", tags.put(field))
                }
            }
        }
    }
    return JSONArray(rows.values.toList())
}
