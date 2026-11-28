package dev.deepseek.mobile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.node.Ref
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONTokener

/** Only messages containing TeX use a WebView; ordinary reading stays native and lightweight. */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MathMessage(
    raw: String,
    modifier: Modifier = Modifier,
    documents: List<String> = listOf(raw),
) {
    val context = LocalContext.current
    val selectionMessage =
        LocalSelectionMessage.current
            ?: remember { SelectionMessage(java.util.UUID.randomUUID().toString(), "assistant") }
    val continuousSelection = LocalContinuousSelection.current
    val uri = LocalUriHandler.current
    val density = LocalDensity.current
    val jobs = rememberCoroutineScope()
    val viewportRef = remember { Ref<MathDocumentViewport>() }
    val observeTouch = remember {
        { event: MotionEvent ->
            viewportRef.value?.observeGesture(event)
            Unit
        }
    }
    var ready by remember { mutableStateOf(false) }
    // Lazy lists retain this measurement when a message leaves/re-enters the viewport.
    // Recreating the WebView must not shrink a long reply back to an 80 dp placeholder.
    var height by
        rememberSaveable(raw, density.fontScale, FontSettings.revision) { mutableIntStateOf(80) }
    val html by
        produceState("", documents) {
            value = withContext(Dispatchers.Default) { workReplyMathHtml(documents) }
        }
    val revision = FontSettings.revision
    val family =
        when (FontSettings.preset) {
            FontPreset.SYSTEM,
            FontPreset.OTHER -> "system-ui, sans-serif"
            FontPreset.DEFAULT,
            FontPreset.ANTHROPIC -> "DSHASerif, DSHACjkSerif, serif"
            FontPreset.MONO -> "DSHAMono, DSHACjk, monospace"
            else -> "DSHASans, DSHACjk, sans-serif"
        }
    val fontScale = density.fontScale
    val lineSpacing = ExperienceSettings.lineSpacing
    val weight = FontSettings.weight
    val italic = FontSettings.italic
    val ligatures = FontSettings.ligatures
    // Height callbacks and viewport changes must not re-escape the full HTML on Main.
    val payload =
        remember(html, fontScale, lineSpacing, family, weight, italic, ligatures, revision) {
            if (html.isBlank()) null
            else
                JSONObject()
                    .put("html", html)
                    .put("size", 15f * fontScale)
                    .put("line", lineSpacing)
                    .put("family", family)
                    .put("weight", weight)
                    .put("italic", italic)
                    .put("ligatures", ligatures)
                    .put("revision", revision)
                    .toString()
        }
    AndroidView(
        factory = { c ->
            val browser =
                MathDocumentView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    // FontEnvironment already applies system/app font scaling to CSS size.
                    settings.textZoom = 100
                    settings.offscreenPreRaster = false
                    isVerticalScrollBarEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    isSaveEnabled = false
                    webViewClient =
                        LocalDocumentClient(
                            c,
                            "math",
                            c.assets.list("math").orEmpty().toSet(),
                            setOf(
                                "source_sans.ttf",
                                "source_sans_italic.ttf",
                                "source_serif.ttf",
                                "source_serif_italic.ttf",
                                "jetbrains_mono.ttf",
                                "jetbrains_mono_italic.ttf",
                                "noto_sans_sc.ttf",
                                "noto_serif_sc.ttf",
                            ),
                        )
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun ready() {
                                jobs.launch(Dispatchers.Main.immediate) { ready = true }
                            }

                            @JavascriptInterface
                            fun height(value: Int) {
                                if (value in 1..50000)
                                    jobs.launch(Dispatchers.Main.immediate) { height = value }
                            }

                            @JavascriptInterface
                            fun copy(text: String) {
                                if (text.length <= 65536)
                                    jobs.launch(Dispatchers.Main.immediate) {
                                        (c.getSystemService(
                                                android.content.Context.CLIPBOARD_SERVICE,
                                            ) as android.content.ClipboardManager)
                                            .setPrimaryClip(
                                                android.content.ClipData.newPlainText("代码", text),
                                            )
                                    }
                            }

                            @JavascriptInterface
                            fun open(url: String) {
                                if (MarkdownDocument.safeLink(url))
                                    jobs.launch(Dispatchers.Main.immediate) {
                                        if (url.startsWith("dsha://file/"))
                                            FilePreviewState.open(url.substringAfterLast('/'))
                                        else runCatching { uri.openUri(url) }
                                    }
                            }
                        },
                        "MathNative",
                    )
                    loadUrl("https://document.dsha.invalid/assets/math.html")
                }
            MathDocumentViewport(c, browser).also { viewportRef.value = it }
        },
        update = { viewport ->
            viewport.documentHeightPx = with(density) { height.dp.roundToPx() }
            val view = viewport.browser
            view.selectionMessage = selectionMessage
            view.continuousSelection = continuousSelection
            // Height/layout recomposition must not rebuild DOM and reset code/table scroll.
            if (ready && payload != null && view.renderedPayload != payload) {
                view.renderedPayload = payload
                view.evaluateJavascript("window.renderDocument($payload)", null)
            }
        },
        onRelease = {
            if (viewportRef.value === it) viewportRef.value = null
            it.browser.removeJavascriptInterface("MathNative")
            it.removeAllViews()
            it.browser.destroy()
        },
        modifier =
            modifier
                .fillMaxWidth()
                .height(height.dp)
                .motionEventSpy(observeTouch)
                .testTag("math-message"),
    )
}

internal class MathDocumentView(context: Context) : WebView(context) {
    init {
        // The conversation and floating glass replay the same display list with different
        // clips. Rasterize this screen-sized WebView once so Chromium's draw functor is not
        // asked to replace its visible tiles for each glass sample in the same frame.
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    var selecting = false
        private set

    var renderedPayload: String? = null
    var selectionMessage = SelectionMessage("formula", "assistant")
    var continuousSelection: (() -> Unit)? = null

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? =
        startActionMode(callback, ActionMode.TYPE_PRIMARY)

    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? {
        val copyMarkdown = 0x44534841
        val copyPlain = copyMarkdown + 1
        val copyJson = copyMarkdown + 2
        val continuous = copyMarkdown + 3
        return super.startActionMode(
            object : ActionMode.Callback2() {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    if (!callback.onCreateActionMode(mode, menu)) return false
                    selecting = true
                    augment(menu)
                    return true
                }

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    val changed = callback.onPrepareActionMode(mode, menu)
                    return augment(menu) || changed
                }

                private fun augment(menu: Menu): Boolean {
                    val copy =
                        menu.findItem(android.R.id.copy)
                            ?: (0 until menu.size()).asSequence().map(menu::getItem).firstOrNull {
                                it.title == context.getText(android.R.string.copy) ||
                                    it.title == "复制文本"
                            }
                    if (copy != null) copy.title = "复制文本"
                    else if (menu.findItem(copyPlain) == null)
                        menu
                            .add(0, copyPlain, 0, "复制文本")
                            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    if (menu.findItem(copyJson) == null)
                        menu
                            .add(0, copyJson, 2, "复制 JSON")
                            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    if (continuousSelection != null && menu.findItem(continuous) == null)
                        menu.add(0, continuous, 3, "连续选择")
                    if (menu.findItem(copyMarkdown) == null) {
                        menu
                            .add(0, copyMarkdown, (copy?.order ?: 0) + 1, "复制 Markdown")
                            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                        return true
                    }
                    return false
                }

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    if (item.itemId == continuous) {
                        mode.finish()
                        continuousSelection?.invoke()
                        return true
                    }
                    if (item.itemId !in setOf(copyMarkdown, copyPlain, copyJson))
                        return callback.onActionItemClicked(mode, item)
                    val markdown = item.itemId == copyMarkdown
                    val identity = selectionMessage
                    evaluateJavascript(
                        if (markdown) "window.selectedMarkdown()"
                        else "String(window.getSelection())",
                    ) { result ->
                        val text = runCatching {
                            JSONTokener(result).nextValue() as? String
                        }
                            .getOrNull()
                        if (!text.isNullOrBlank() && text.length <= 65536) {
                            context
                                .getSystemService(android.content.ClipboardManager::class.java)
                                ?.setPrimaryClip(
                                    android.content.ClipData.newPlainText(
                                        if (item.itemId == copyJson) "JSON"
                                        else if (markdown) "Markdown" else "文本",
                                        if (item.itemId == copyJson)
                                            ConversationSelection.copy(
                                                ConversationSelection.annotate(
                                                    androidx.compose.ui.text.AnnotatedString(text),
                                                    identity,
                                                ),
                                                SelectionCopyFormat.JSON,
                                            )
                                        else text,
                                    ),
                                )
                        }
                        mode.finish()
                    }
                    return true
                }

                override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                    if (callback is ActionMode.Callback2)
                        callback.onGetContentRect(mode, view, outRect)
                    else super.onGetContentRect(mode, view, outRect)
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    selecting = false
                    callback.onDestroyActionMode(mode)
                }
            },
            type,
        )
    }
}
