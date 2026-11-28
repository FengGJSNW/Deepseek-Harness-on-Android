package dev.deepseek.mobile

import android.content.SharedPreferences
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal class KnowledgeModelBindings(private val prefs: SharedPreferences) {
    fun model(role: String, connection: String): String =
        if (connection.isNotBlank() && prefs.getString("$role.connection", "") == connection)
            prefs.getString("$role.model", "").orEmpty()
        else ""

    fun save(previous: String, connection: String, embedding: String, rerank: String) {
        require(connection.isNotBlank())
        val edit = prefs.edit()
        for ((role, model) in listOf("embedding" to embedding.trim(), "rerank" to rerank.trim())) {
            val owner = prefs.getString("$role.connection", "").orEmpty()
            if (model.isNotEmpty()) {
                edit.putString("$role.connection", connection).putString("$role.model", model)
            } else if (owner.isNotBlank() && (owner == previous || owner == connection)) {
                edit.remove("$role.connection").remove("$role.model")
            }
        }
        edit.apply()
    }
}

internal class KnowledgeModelDraft(
    private val bindings: KnowledgeModelBindings,
    private val previous: String,
) {
    var embedding by mutableStateOf(bindings.model("embedding", previous))
    var rerank by mutableStateOf(bindings.model("rerank", previous))

    fun save(connection: String) = bindings.save(previous, connection, embedding, rerank)
}

@Composable
internal fun rememberKnowledgeModelDraft(connection: String = ""): KnowledgeModelDraft {
    val context = LocalContext.current
    return remember(context, connection) {
        KnowledgeModelDraft(
            KnowledgeModelBindings(context.getSharedPreferences("knowledge-models", 0)),
            connection,
        )
    }
}

@Composable
internal fun ColumnScope.KnowledgeModelFields(draft: KnowledgeModelDraft, enabled: Boolean = true) {
    DshaInputField("嵌入模型 ID（可选）", draft.embedding, { draft.embedding = it }, enabled = enabled)
    DshaInputField("重排序模型 ID（可选）", draft.rerank, { draft.rerank = it }, enabled = enabled)
    Text(
        "填写后用于角色知识库检索，分别调用此连接的 /embeddings 和 /rerank 接口。留空的新连接不会替换已有模型。",
        style = PrismTypography.footnote,
        color = WhaleMuted,
    )
}
