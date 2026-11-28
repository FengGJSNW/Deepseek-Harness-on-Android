package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TypographyPage(topInset: Dp) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = topInset + 10.dp,
                bottom = pageBottomInset + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshaCard(
            modifier = Modifier.fillMaxWidth().testTag("font-preview-card"),
            padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            spacing = 6.dp,
        ) {
            TypographyPreview()
        }
        TypographySettings()
    }
}

@Composable
private fun TypographySettings() {
    var otherExpanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var licenses by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf(emptyList<InstalledFont>()) }
    var shown by remember { mutableIntStateOf(30) }
    LaunchedEffect(otherExpanded) { if (otherExpanded) installed = SystemFontCatalog.load() }
    SectionLabel("字体选择")
    Text(
        "下列字族用于聊天正文和输入区；导航与设置使用 FlClash 同款 Android 排版，代码保留等宽字体。",
        color = WhaleMuted,
        fontSize = 12.sp,
    )
    FontPreset.entries
        .filter { it != FontPreset.OTHER }
        .forEach { preset ->
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("font-preset-${preset.key}"),
                shape = ContinuousShape(14.dp),
                color = if (FontSettings.preset == preset) settingsCardColor else Color.Transparent,
                onClick = {
                    FontSettings.preset = preset
                    FontSettings.changed()
                },
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(preset.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(preset.detail, fontSize = 11.sp, color = WhaleMuted)
                    }
                    if (FontSettings.preset == preset)
                        Icon(
                            AppIcons.Check,
                            "已选",
                            Modifier.size(17.dp),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                }
            }
        }
    val fontContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf("") }
    val picker =
        androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null)
                scope.launch {
                    importing = true
                    try {
                        ImportedReadingFont.importFile(fontContext, uri)
                        importError = ""
                    } catch (e: Exception) {
                        importError = e.localizedMessage ?: "无法读取该字体文件"
                    } finally {
                        importing = false
                    }
                }
        }
    SettingsGroup {
        if (ImportedReadingFont.face != null)
            SettingsLink(
                AppIcons.Description,
                ImportedReadingFont.label,
                if (
                    FontSettings.preset == FontPreset.OTHER &&
                        FontSettings.otherFamily == ImportedReadingFont.FAMILY
                )
                    "已选"
                else "本机字体",
            ) {
                ImportedReadingFont.select()
            }
        SettingsLink(AppIcons.Add, "导入自定义字体", if (importing) "正在读取" else "选择 TTF 或 OTF 文件") {
            if (!importing)
                picker.launch(
                    arrayOf(
                        "font/*",
                        "application/font-sfnt",
                        "application/x-font-ttf",
                        "application/octet-stream",
                    ),
                )
        }
    }
    if (importError.isNotBlank()) Text(importError, style = PrismTypography.footnote)
    DshaButton(style = DshaButtonStyle.Plain, onClick = { otherExpanded = !otherExpanded }) {
        DshaButtonLabel(if (otherExpanded) "收起其他字体" else "其他字体…")
    }
    DisclosureBody(otherExpanded) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DshaInputField("搜索系统字族", query, { query = it })
            DshaFonts.systemFamilies
                .filter { matchesTags(query, listOf(it, "系统字体")) }
                .forEach { family ->
                    DshaButton(
                        style = DshaButtonStyle.Plain,
                        onClick = {
                            FontSettings.preset = FontPreset.OTHER
                            FontSettings.otherFamily = family
                            FontSettings.changed()
                        },
                    ) {
                        Text(
                            family,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            softWrap = false,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            fontFamily =
                                androidx.compose.ui.text.font.FontFamily(
                                    android.graphics.Typeface.create(
                                        family,
                                        android.graphics.Typeface.NORMAL,
                                    ),
                                ),
                        )
                        if (
                            FontSettings.preset == FontPreset.OTHER &&
                                FontSettings.otherFamily == family
                        )
                            Icon(AppIcons.Check, null, Modifier.padding(start = 10.dp).size(16.dp))
                    }
                }
            installed
                .filter { matchesTags(query, listOf(it.title, it.id, "已安装字体")) }
                .take(shown)
                .forEach { face ->
                    DshaButton(
                        style = DshaButtonStyle.Plain,
                        onClick = {
                            FontSettings.preset = FontPreset.OTHER
                            FontSettings.otherFamily = face.id
                            FontSettings.changed()
                        },
                    ) {
                        DshaButtonLabel(
                            face.title,
                            Modifier.weight(1f, fill = false),
                            fontSize = 12.sp,
                        )
                        if (
                            FontSettings.preset == FontPreset.OTHER &&
                                FontSettings.otherFamily == face.id
                        )
                            Icon(AppIcons.Check, null, Modifier.padding(start = 8.dp).size(16.dp))
                    }
                }
            if (installed.count { matchesTags(query, listOf(it.title, it.id, "已安装字体")) } > shown)
                DshaButton(style = DshaButtonStyle.Plain, onClick = { shown += 30 }) {
                    DshaButtonLabel("显示更多")
                }
            Text("可用字形取决于系统；未公开的字体特性不提供模拟开关。", fontSize = 11.sp, color = WhaleMuted)
        }
    }
    HorizontalDivider(color = WhaleLine)
    SectionLabel("属性")
    Text("全局大小 · ${"%.0f".format(FontSettings.scale * 100)}%", fontSize = 13.sp)
    CleanSlider(
        FontSettings.scale,
        { FontSettings.scale = it },
        modifier = Modifier.testTag("typography-font-slider"),
        valueRange = .85f..1.35f,
        onValueChangeFinished = { FontSettings.changed() },
    )
    Text("阅读行距 · ${"%.1f".format(ExperienceSettings.lineSpacing)} 倍", fontSize = 13.sp)
    CleanSlider(
        ExperienceSettings.lineSpacing,
        { ExperienceSettings.lineSpacing = it },
        modifier = Modifier.testTag("typography-spacing-slider"),
        valueRange = 1.2f..1.9f,
        onValueChangeFinished = { ExperienceSettings.save() },
    )
    if (FontSettings.knownFeatures) {
        Text("字重 · ${FontSettings.weight}", fontSize = 13.sp)
        CleanSlider(
            FontSettings.weight.toFloat(),
            { FontSettings.weight = ((it / 100).toInt() * 100).coerceIn(300, 700) },
            valueRange = 300f..700f,
            steps = 3,
            onValueChangeFinished = { FontSettings.changed() },
        )
        ToggleSetting("斜体", "使用字库提供的真实斜体；中文保留原字形", FontSettings.italic) {
            FontSettings.italic = it
            FontSettings.changed()
        }
        ToggleSetting("连字", "启用字体原有的 liga / calt（代码如 !=、=>）", FontSettings.ligatures) {
            FontSettings.ligatures = it
            FontSettings.changed()
        }
    }
    if (DshaFonts.error.isNotBlank())
        Text(DshaFonts.error, color = Color(0xFFAF503E), fontSize = 12.sp)
    DshaActionRow {
        DshaButton(style = DshaButtonStyle.Tonal, onClick = { FontSettings.reset() }) {
            DshaButtonLabel("恢复默认")
        }
        DshaButton(style = DshaButtonStyle.Tonal, onClick = { licenses = true }) {
            DshaButtonLabel("字体许可")
        }
    }
    if (licenses) {
        val context = LocalContext.current
        val body by
            produceState("正在读取许可…") {
                value =
                    withContext(Dispatchers.IO) {
                        listOf(
                                "sourcesans3",
                                "sourceserif4",
                                "jetbrainsmono",
                                "notosanssc",
                                "notoserifsc",
                            )
                            .joinToString("\n\n────────\n\n") { name ->
                                context.assets.open("fonts/$name-OFL.txt").bufferedReader().use {
                                    it.readText()
                                }
                            }
                    }
            }
        WhaleSheet("开源字体 · SIL OFL 1.1", close = { licenses = false }) {
            Text(body, fontSize = 11.sp)
            DshaTonalButton(
                onClick = { licenses = false },
                modifier = Modifier.align(Alignment.End),
            ) {
                DshaButtonLabel("完成")
            }
        }
    }
}

@Composable
private fun TypographyPreview() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            "排版预览",
            Modifier.weight(1f).padding(end = 8.dp),
            style = PrismTypography.headline,
        )
        Text(
            (FontSettings.scale * 100).toInt().toString() + "% · " + FontSettings.weight,
            style = PrismTypography.footnote,
        )
    }
    Surface(
        Modifier.fillMaxWidth().heightIn(min = 136.dp, max = 176.dp).testTag("typography-preview"),
        color = Color(0xFFFAF9F6),
        contentColor = WhaleInk,
        shape = ContinuousShape(16.dp),
    ) {
        Box(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            MarkdownText(
                "### 让想法慢慢成形\n\n清晰的 **中文阅读**，搭配 *a little italic*。界面、正文与代码拥有各自的节奏。\n\n> 认真阅读，也轻松创造。\n\n```kotlin\nval answer = if (a != b) 42 else 0\nval result = { x: Int -> x * 2 }\n```\n\n- [x] 中文与 Emoji 字形回退",
            )
        }
    }
}
