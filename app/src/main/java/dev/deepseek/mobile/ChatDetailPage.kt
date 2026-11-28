package dev.deepseek.mobile

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.widget.ImageView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ChatDetailPage(
    title: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        close,
        DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = androidx.compose.ui.platform.LocalView.current
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        val background = MaterialTheme.colorScheme.background
        val light = background.luminance() > .5f
        SideEffect {
            window?.let {
                it.setLayout(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                )
                it.addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
                )
                it.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                        android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
                )
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, false)
                it.setDimAmount(0f)
                it.statusBarColor = android.graphics.Color.TRANSPARENT
                it.navigationBarColor = android.graphics.Color.TRANSPARENT
                it.isStatusBarContrastEnforced = false
                it.isNavigationBarContrastEnforced = false
                androidx.core.view.WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
        GlassWindowContent { ChatDetailContent(title, close, content) }
    }
}

@Composable
internal fun RoleProfilePage(
    title: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        ChatDetailContent(title, close, content)
    }
}

@Composable
private fun ChatDetailContent(
    title: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    FadingHeaderLayout(
        footerHeight = pageBottomInset + 16.dp,
        modifier =
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .imePadding()
                .testTag("chat-detail-page"),
        color = MaterialTheme.colorScheme.background,
        height =
            pageHeaderInsets.asPaddingValues().calculateTopPadding() + ConversationTitleBarHeight,
        header = {
            PageTitleRow(
                title = title,
                modifier =
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(pageHeaderInsets)
                        .height(ConversationTitleBarHeight),
                leading = { ChatHeaderIcon("返回", AppIcons.ArrowBack, close) },
            )
        },
    ) { top ->
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 18.dp,
                    end = 18.dp,
                    top = top + 12.dp,
                    bottom = pageBottomInset + 18.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
internal fun ForwardSelection(c: RoleChatClient, first: String, close: () -> Unit) {
    var selected by remember { mutableStateOf(setOf(first)) }
    var destination by remember { mutableStateOf(false) }
    val requestId = remember { UUID.randomUUID().toString() }
    ChatDetailPage(if (destination) "转发到聊天" else "选择聊天记录", close) {
        if (destination)
            c.state.items("rooms").forEach { r ->
                SettingsLink(AppIcons.Chat, r.getString("name"), r.optString("summary")) {
                    c.act(
                        "forward",
                        chatJson(
                            "source" to c.room,
                            "room" to r.getString("id"),
                            "ids" to JSONArray(selected.toList()),
                            "id" to requestId,
                        ),
                    ) {
                        close()
                    }
                }
            }
        else {
            c.messages
                .filter { it.optString("status") == "sent" }
                .forEach { m ->
                    val id = m.getString("id")
                    val toggle = {
                        selected =
                            if (id in selected) selected - id
                            else if (selected.size < 64) selected + id else selected
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("forward-source-" + id)
                            .toggleable(id in selected, role = Role.Checkbox) { toggle() },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DshaSelectionMark(id in selected, Modifier.padding(end = 12.dp))
                        Text(
                            c.identity(m.getString("author")) +
                                "  " +
                                m.items("parts")
                                    .joinToString(" ") {
                                        it.optString(
                                            "text",
                                            it.optString("name", it.optString("type")),
                                        )
                                    }
                                    .take(80),
                        )
                    }
                }
            DshaButton({ destination = true }, enabled = selected.isNotEmpty()) {
                DshaButtonLabel("转发已选 " + selected.size + " 条")
            }
        }
    }
}

@Composable
internal fun ForwardCard(part: JSONObject) {
    var show by remember { mutableStateOf(false) }
    val nodes = part.items("nodes")
    Column(
        Modifier.widthIn(min = 155.dp, max = 240.dp).clickable { show = true }.padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("合并的聊天记录", style = PrismTypography.body)
        nodes.take(3).forEach { n ->
            Text(
                n.optString("name") +
                    "：" +
                    n.items("parts")
                        .joinToString(" ") {
                            it.optString("text", "[" + it.optString("type") + "]")
                        }
                        .take(28),
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        HorizontalDivider()
        Text("聊天记录 · " + nodes.size + " 条", style = MaterialTheme.typography.labelSmall)
    }
    if (show)
        ChatDetailPage("聊天记录", { show = false }) {
            nodes.forEach { n ->
                Text(n.optString("name"), style = PrismTypography.callout)
                n.items("parts").forEach { ChatPart(false, it, "") }
                HorizontalDivider()
            }
        }
}

@Composable
internal fun ChatSticker(file: File) {
    val ctx = LocalContext.current
    val decoded by
        produceState<Pair<android.graphics.drawable.Drawable, Int>?>(null, file) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        var sourcePixels = 0
                        val drawable =
                            ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) {
                                decoder,
                                info,
                                _ ->
                                val size = info.size
                                sourcePixels = maxOf(size.width, size.height)
                                val scale = (420f / sourcePixels).coerceAtMost(1f)
                                decoder.setTargetSize(
                                    (size.width * scale).toInt().coerceAtLeast(1),
                                    (size.height * scale).toInt().coerceAtLeast(1),
                                )
                            }
                        drawable to sourcePixels
                    }
                        .getOrNull()
                }
        }
    val d = decoded?.first
    val sourcePixels = decoded?.second ?: 0
    if (d != null) {
        val ratio = d.intrinsicWidth.toFloat() / d.intrinsicHeight.coerceAtLeast(1)
        val longest =
            with(androidx.compose.ui.platform.LocalDensity.current) {
                sourcePixels.toDp().coerceIn(80.dp, 160.dp)
            }
        AndroidView(
            factory = {
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "表情包"
                }
            },
            modifier =
                Modifier.testTag("chat-sticker")
                    .size(
                        if (ratio >= 1) longest else longest * ratio,
                        if (ratio <= 1) longest else longest / ratio,
                    ),
            update = {
                it.setImageDrawable(d)
                (d as? AnimatedImageDrawable)?.start()
            },
        )
        DisposableEffect(d) { onDispose { (d as? AnimatedImageDrawable)?.stop() } }
    } else Text("表情包")
}

@Composable
internal fun ChatFact(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Text(
            value,
            style = PrismTypography.callout,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ChatRoomSwitches(c: RoleChatClient, room: JSONObject) {
    for ((field, label) in listOf("pinned" to "置顶聊天", "muted" to "消息免打扰")) {
        val enabled = room.optInt(field) == 1
        ToggleSetting(label, "", enabled) { value ->
            c.act(
                "settings",
                chatJson("room" to room.getString("id"), field to if (value) 1 else 0),
            )
        }
    }
}
