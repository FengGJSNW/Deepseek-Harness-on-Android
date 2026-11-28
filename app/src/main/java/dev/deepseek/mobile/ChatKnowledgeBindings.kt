package dev.deepseek.mobile

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.CancellationException

internal data class ChatKnowledgeModelRef(val connection: String, val model: String)

/** Only these two optional retrieval steps own keys in the existing preferences schema. */
internal class ChatKnowledgeBindings(private val prefs: SharedPreferences) {
    fun reference(kind: String): ChatKnowledgeModelRef? {
        require(kind in kinds)
        val values = prefs.all
        val model = (values["$kind.model"] as? String)?.takeIf(String::isNotBlank) ?: return null
        return ChatKnowledgeModelRef((values["$kind.connection"] as? String).orEmpty(), model)
    }

    fun clearConnection(connection: String): Boolean {
        if (connection.isBlank()) return false
        val values = prefs.all
        val owned = kinds.filter { values["$it.connection"] == connection }
        if (owned.isEmpty()) return false
        prefs
            .edit()
            .apply {
                for (kind in owned) remove("$kind.connection").remove("$kind.model")
            }
            .apply()
        return true
    }

    /** Resolve configuration only; callers perform network/model work outside this fallback. */
    fun <T> resolve(
        kind: String,
        service: (ChatKnowledgeModelRef) -> T?,
        legacy: (ChatKnowledgeModelRef) -> T?,
        unavailable: (ChatKnowledgeModelRef) -> Unit,
    ): T? {
        val ref = reference(kind) ?: return null
        val target =
            if (ref.connection.isBlank()) null
            else
                try {
                    service(ref) ?: legacy(ref)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
        if (target == null) unavailable(ref)
        return target
    }

    companion object {
        private val kinds = listOf("embedding", "rerank")
        const val UNAVAILABLE_NOTICE = "知识库模型连接不可用，请重新配置；保留文本检索和其他可用模型。"
        const val DELETED_NOTICE = "已清除此连接的知识库模型绑定，请重新配置；未配置时使用文本检索。"
    }
}

internal fun chatKnowledgeNotice(context: Context, message: String) {
    val application = context.applicationContext
    Handler(Looper.getMainLooper()).post {
        Toast.makeText(application, message, Toast.LENGTH_SHORT).show()
    }
}
