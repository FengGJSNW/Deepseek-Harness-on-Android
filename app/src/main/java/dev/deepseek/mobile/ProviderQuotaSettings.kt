package dev.deepseek.mobile

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private data class QuotaReading(
    val loading: Boolean = true,
    val values: List<ProviderQuotaValue> = emptyList(),
    val error: String = "",
    val updatedAt: Long = 0,
)

@Composable
internal fun ProviderQuotaSettings(go: (String) -> Unit) {
    val context = LocalContext.current
    val revision = statusRevision()
    val credentials = AssistantState.credentials
    var refresh by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var connections by remember { mutableStateOf(emptyList<QuotaConnection>()) }
    val readings = remember { mutableStateMapOf<String, QuotaReading>() }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf("") }
    LaunchedEffect(revision, credentials, refresh) {
        loading = true
        failure = ""
        readings.clear()
        try {
            connections =
                withContext(Dispatchers.IO) { quotaConnections(context.applicationContext) }
            val permits = Semaphore(3)
            coroutineScope {
                connections
                    .filter { it.spec != null }
                    .forEach { connection ->
                        readings[connection.id] = QuotaReading()
                        launch {
                            permits.withPermit {
                                try {
                                    val secret =
                                        try {
                                            withContext(Dispatchers.IO) { connection.readSecret() }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            throw ProviderQuotaFailure("无法读取连接密钥，请检查连接配置后刷新")
                                        }
                                    val values =
                                        ProviderQuota.fetch(requireNotNull(connection.spec), secret)
                                    readings[connection.id] =
                                        QuotaReading(
                                            false,
                                            values,
                                            updatedAt = System.currentTimeMillis(),
                                        )
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: ProviderQuotaFailure) {
                                    readings[connection.id] =
                                        QuotaReading(false, error = error.message.orEmpty())
                                } catch (_: Exception) {
                                    readings[connection.id] =
                                        QuotaReading(false, error = "查询失败，请稍后刷新")
                                }
                            }
                        }
                    }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            connections = emptyList()
            failure = "无法读取连接列表，请检查 API 连接配置"
        } finally {
            loading = false
        }
    }
    SettingsSection("用量与额度")
    DshaActionRow {
        DshaTonalButton(onClick = { refresh++ }, enabled = !loading) {
            DshaButtonLabel(if (loading) "查询中" else "刷新额度")
        }
        DshaTonalButton(onClick = { go("usage") }) { DshaButtonLabel("本地用量") }
    }
    Text(
        "按连接查询官方数据；同一账户的多个密钥可能共享余额。金额、密钥预算和积分分别显示，不合计。",
        style = PrismTypography.footnote,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ModelSearch(query, "搜索提供商、连接或用途") { query = it }
    val visible = connections.filter {
        val text = "${it.name} ${it.portal?.title.orEmpty()} ${it.provider} ${it.kind}"
        query.trim().split(Regex("\\s+")).all { term -> text.contains(term, ignoreCase = true) }
    }
    if (failure.isNotEmpty()) Text(failure, style = PrismTypography.footnote)
    else if (connections.isEmpty() && !loading) Info("尚未配置连接", "在 API 设置中添加模型、搜索或知识库连接后，可在这里查看额度。")
    else if (visible.isEmpty() && !loading) Info("没有匹配的连接", "试试提供商名称或“知识库”“搜索”。")
    visible.forEach { connection ->
        key(connection.id) {
            SettingsSection(connection.name)
            SettingsGroup {
                Info(
                    connection.portal?.title
                        ?: if (connection.provider == "custom") "自定义提供商" else connection.provider,
                    connection.kind,
                )
                val spec = connection.spec
                if (spec == null) Info("官网查看", connection.unavailable)
                else {
                    val reading = readings[connection.id]
                    when {
                        reading == null || reading.loading -> Info(spec.label, "正在查询…")
                        reading.error.isNotEmpty() -> Info("查询未完成", reading.error)
                        else -> {
                            reading.values.forEach { Info(it.label, it.value) }
                            Info(
                                "更新时间",
                                DateFormat.getTimeInstance(DateFormat.MEDIUM)
                                    .format(Date(reading.updatedAt)),
                            )
                        }
                    }
                }
                connection.portal?.let { portal ->
                    SettingsLink(AppIcons.Globe, "官方额度与充值", Uri.parse(portal.url).host.orEmpty()) {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(portal.url))
                                    .addCategory(Intent.CATEGORY_BROWSABLE),
                            )
                        } catch (_: Exception) {
                            Toast.makeText(context, "无法打开官网，请检查浏览器设置", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }
}
