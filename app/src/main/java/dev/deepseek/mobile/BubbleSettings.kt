package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID

@Composable
internal fun BubbleSettings() {
    var editing by remember { mutableStateOf<BubblePhrase?>(null) }
    ExperienceSettings.phrases.forEachIndexed { index, phrase ->
        DshaCard(padding = PaddingValues(0.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { editing = phrase }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("文案${index + 1}", style = PrismTypography.footnote, color = WhaleMuted)
                    Text(
                        phrase.text.ifBlank { "添加气泡文案" },
                        style = PrismTypography.body,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = WhaleMuted)
            }
        }
    }
    DshaTonalButton(onClick = { editing = BubblePhrase(UUID.randomUUID().toString(), "") }) {
        DshaButtonLabel("添加文案")
    }
    val phrase = editing
    if (phrase != null) {
        var text by remember(phrase.id) { mutableStateOf(phrase.text) }
        var condition by remember(phrase.id) { mutableStateOf(phrase.condition) }
        var sticker by remember(phrase.id) { mutableStateOf(phrase.sticker) }
        WhaleSheet("气泡文案", close = { editing = null }) {
            SectionLabel("表情包")
            Box(Modifier.size(76.dp)) {
                Box(
                    Modifier.size(68.dp)
                        .clip(ContinuousShape(12.dp))
                        .background(Color(0xFFF0F0F0))
                        .clickable { MainActivity.current?.pickBubbleSticker { sticker = it } },
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        sticker.isBlank() ->
                            Icon(AppIcons.Add, "导入表情包", Modifier.size(22.dp), tint = WhaleMuted)
                        ExperienceSettings.sticker(sticker) != 0 ->
                            Image(
                                painterResource(ExperienceSettings.sticker(sticker)),
                                "表情包预览",
                                Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        else -> CustomBubbleSticker(sticker, Modifier.fillMaxSize(), crop = true)
                    }
                }
                if (sticker.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .size(24.dp)
                            .background(Color.White, CircleShape)
                            .clip(CircleShape)
                            .clickable { sticker = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "−",
                            color = WhaleInk,
                            fontSize = 17.sp,
                            modifier = Modifier.semantics { contentDescription = "移除表情包" },
                        )
                    }
                }
            }
            DshaInputField("文案", text, { text = it.take(2000) }, lines = 3, maxLines = 6)
            DshaInputField(
                "触发条件（留空表示始终可用）",
                condition,
                { condition = it.take(300) },
                placeholder = "{cost}>=30",
                isError = !ExperienceSettings.validCondition(condition),
                code = true,
            )
            Text(
                "可用变量：{limit} {cost} {tokens} {sessions}。每日花费为已观测 CNY 余额降幅估计；跨日首次查询前的消耗无法计入。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = WhaleMuted,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            Text(
                "支持 >= <= > < == !=，用 && 组合。还可用 {busy} {waiting} {heavy} {draft} {ultra}，值为 0 或 1。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = WhaleMuted,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "预览：${ExperienceSettings.render(text)}",
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 12.dp),
            )
            DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshaTonalButton(
                    onClick = {
                        ExperienceSettings.phrases.removeAll { it.id == phrase.id }
                        ExperienceSettings.save()
                        editing = null
                    },
                ) {
                    DshaButtonLabel("删除")
                }
                DshaButton(
                    enabled = text.isNotBlank() && ExperienceSettings.validCondition(condition),
                    onClick = {
                        val value =
                            phrase.copy(text = text, condition = condition, sticker = sticker)
                        val i = ExperienceSettings.phrases.indexOfFirst { it.id == phrase.id }
                        if (i < 0) ExperienceSettings.phrases.add(value)
                        else ExperienceSettings.phrases[i] = value
                        ExperienceSettings.save()
                        editing = null
                    },
                ) {
                    DshaButtonLabel("保存")
                }
            }
        }
    }
}
