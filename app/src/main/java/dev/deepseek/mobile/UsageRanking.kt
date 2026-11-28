package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class UsageRankEntry(
    val title: String,
    val source: String,
    val tokens: Long,
    val open: () -> Unit,
)

/** The supplied usage HTML: rank, title, source/count and a thin relative track in one card. */
@Composable
internal fun UsageRanking(entries: List<UsageRankEntry>, period: String) {
    val ranked = entries.filter { it.tokens > 0 }.sortedByDescending { it.tokens }.take(8)
    val colors = MaterialTheme.colorScheme
    DshaCard(spacing = 0.dp, modifier = Modifier.testTag("usage-ranking")) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("会话用量排行", Modifier.weight(1f), style = PrismTypography.headline)
            Text(period, style = PrismTypography.footnote, color = colors.onSurfaceVariant)
        }
        if (ranked.isEmpty()) {
            Text("此周期暂无会话", Modifier.padding(vertical = 22.dp), color = colors.onSurfaceVariant)
        }
        ranked.forEachIndexed { index, entry ->
            val color = if (entry.source == "Work") Color(0xFF568DE1) else Color(0xFF64AB88)
            val interaction = remember { MutableInteractionSource() }
            Row(
                Modifier.fillMaxWidth()
                    .testTag("usage-rank-$index")
                    .dshaPressFeedback(interaction)
                    .clickable(
                        interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = entry.open,
                    )
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    (index + 1).toString().padStart(2, '0'),
                    Modifier.width(22.dp),
                    style = PrismTypography.footnote,
                    color = colors.onSurfaceVariant,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        entry.title,
                        style = PrismTypography.callout,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(7.dp).background(color, ContinuousShape(4.dp)))
                        Text(
                            "${entry.source} · ${usageCount(entry.tokens)} tokens",
                            style = PrismTypography.caption,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Box(
                        Modifier.padding(top = 7.dp)
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(ContinuousShape(3.dp))
                            .background(settingsInsetColor)
                            .clearAndSetSemantics {},
                    ) {
                        Box(
                            Modifier.fillMaxHeight()
                                .fillMaxWidth(
                                    (entry.tokens.toDouble() / ranked.first().tokens).toFloat(),
                                )
                                .background(color, ContinuousShape(3.dp)),
                        )
                    }
                }
                Icon(
                    AppIcons.ChevronRight,
                    null,
                    Modifier.size(14.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
            if (index < ranked.lastIndex)
                HorizontalDivider(color = colors.outlineVariant, thickness = .5.dp)
        }
    }
}
