package dev.deepseek.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import java.text.NumberFormat

internal fun usageCount(value: Long?): String =
    value?.let { NumberFormat.getIntegerInstance().format(it) } ?: "—"

internal fun usagePercent(value: Float?): String = value?.let { "%.1f%%".format(it * 100) } ?: "—"

internal fun contextColor(ratio: Float) =
    when {
        ratio >= .9f -> Color(0xFFDB5C57)
        ratio >= .75f -> Color(0xFFE1AB38)
        else -> Color(0xFF49A67D)
    }

@Composable
internal fun UsageRings(usage: ConversationUsage?, sizeDp: Dp) {
    val contextPath = androidx.compose.ui.res.stringResource(R.string.context_ring_path)
    val cachePath = androidx.compose.ui.res.stringResource(R.string.cache_ring_path)
    val paths =
        remember(contextPath, cachePath) {
            listOf(contextPath, cachePath).map {
                androidx.compose.ui.graphics.vector.PathParser().parsePathString(it).toPath()
            }
        }
    val ratios = listOf(usage?.contextRatio, usage?.cacheRatio)
    val arcs =
        remember(paths, ratios) {
            paths.mapIndexed { i, path ->
                val measure = PathMeasure().apply { setPath(path, false) }
                Path().also {
                    measure.getSegment(
                        0f,
                        measure.length * (ratios[i] ?: 0f).coerceIn(0f, 1f),
                        it,
                        true,
                    )
                }
            }
        }
    Canvas(Modifier.size(sizeDp)) {
        scale(size.minDimension / 100f, size.minDimension / 100f, Offset.Zero) {
            val stroke = Stroke(10.5f, cap = StrokeCap.Round)
            paths.forEachIndexed { i, path ->
                drawPath(path, if (i == 0) Color(0xFFD9DDDF) else Color(0xFFE4E8EB), style = stroke)
                val ratio = ratios[i]
                if (ratio != null && ratio > 0f) {
                    val color = if (i == 0) contextColor(ratio) else Color(0xFF91C7F2)
                    drawPath(arcs[i], color, style = stroke)
                }
            }
        }
    }
}

@Composable
internal fun ContextUsageButton(
    usage: ConversationUsage?,
    enabled: Boolean = true,
    glass: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) open = false }
    LiquidMenuAnchor(
        expanded = open,
        close = { open = false },
        openOnPress = if (enabled) ({ open = true }) else null,
        width = 340.dp,
        placement = MenuPlacement.BelowControl,
        toggleAnchor = true,
        bare = false,
        sharedGlass = !glass,
        anchor = {
            DshaIconButton(
                "上下文与 Token 用量",
                { open = !open },
                enabled = enabled,
                size = 52.dp,
                glass = glass,
                modifier = Modifier.testTag("context-usage-toggle"),
            ) {
                UsageRings(usage, 24.dp)
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(6.dp).testTag("context-usage-card"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("仪表盘", style = PrismTypography.headline)
            DashboardDetails(usage, projectRequests(usage))
        }
    }
}

@Composable
private fun projectRequests(usage: ConversationUsage?): Long? {
    if (usage == null || AssistantState.sessions.isEmpty()) return null
    val project = AssistantState.current.projectId.takeIf { it.isNotBlank() } ?: return null
    return AssistantState.sessions.filter { it.projectId == project }.sumOf { it.usage.requests }
}

@Composable
private fun DashboardDetails(usage: ConversationUsage?, project: Long?) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        UsageRings(usage, 68.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(usageCount(usage?.total) + " tokens", style = PrismTypography.headline)
            Metric("上下文占用", usagePercent(usage?.contextRatio))
            Metric("缓存命中率", usagePercent(usage?.cacheRatio))
        }
    }
    GlassMenuGap()
    Metric("本会话请求次数", usageCount(usage?.requests))
    Metric("项目请求次数", usageCount(project))
    GlassMenuGap()
    Text("本轮详情", style = PrismTypography.headline)
    Metric("Token 用量", usageCount(usage?.takeIf { it.turn.isNotBlank() }?.turnTokens))
    val growth = usage?.let {
        if (
            it.turnMeasured &&
                it.prompt != null &&
                it.baseline != null &&
                (it.contextBudget ?: 0) > 0
        )
            (it.prompt - it.baseline).toFloat() / it.contextBudget!!
        else null
    }
    Metric("上下文变化", (if (growth != null && growth > 0) "+" else "") + usagePercent(growth))
    if (usage?.compacted == true) Metric("上下文压缩", "已压缩")
    if (usage != null) {
        Metric("输入 / 上下文窗口", usageCount(usage.prompt) + " / " + usageCount(usage.contextBudget))
        Metric("输出", usageCount(usage.output))
        Metric("缓存命中 Token", usageCount(usage.cached))
        if (usage.model.isNotBlank()) Metric("模型", usage.model)
    }
}

@Composable
internal fun Metric(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val colors = MaterialTheme.colorScheme
        Text(
            label,
            Modifier.weight(1f),
            style = PrismTypography.footnote,
            color = colors.onSurfaceVariant,
        )
        Text(value, style = PrismTypography.footnote, color = colors.onSurface)
    }
}
