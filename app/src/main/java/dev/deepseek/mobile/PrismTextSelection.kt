package dev.deepseek.mobile

import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.Window
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlin.math.*

/** The platform retains selection/clipboard behavior; prism_ui/edit_menu.dart draws its menu. */
internal data class PrismEditAction(val label: String, val run: () -> Unit)

internal class SelectionSession(
    val owner: View,
    val selecting: Boolean = false,
    val finish: () -> Unit,
) {
    var anchor by mutableStateOf(Rect.Zero)
    var items by mutableStateOf(emptyList<PrismEditAction>())
    var visible by mutableStateOf(true)
    var active = true
}

/** One owner also covers message menus; selection handles keep priority while being dragged. */
internal object TextSelectionSession {
    var current by mutableStateOf<SelectionSession?>(null)
        private set

    fun show(session: SelectionSession) {
        val previous = current
        if (previous === session) return
        if (
            !session.selecting &&
                previous?.selecting == true &&
                previous.active &&
                previous.owner.rootView === session.owner.rootView
        ) {
            session.finish()
            return
        }
        current = session
        previous?.finish?.invoke()
    }

    fun release(session: SelectionSession) {
        if (current === session) current = null
    }
}

private class SelectionRegion(val root: View) {
    var bounds = Rect.Zero
    var actions: () -> List<PrismEditAction> = { emptyList() }
}

private val selectionRegions = mutableSetOf<SelectionRegion>()

@Composable
internal fun Modifier.prismSelectionActions(actions: () -> List<PrismEditAction>): Modifier {
    val view = LocalView.current
    val region = remember(view) { SelectionRegion(view.rootView) }
    region.actions = actions
    DisposableEffect(region) {
        selectionRegions.add(region)
        onDispose { selectionRegions.remove(region) }
    }
    return onGloballyPositioned {
        region.bounds =
            Rect(
                it.localToScreen(androidx.compose.ui.geometry.Offset.Zero),
                it.localToScreen(
                    androidx.compose.ui.geometry.Offset(
                        it.size.width.toFloat(),
                        it.size.height.toFloat(),
                    ),
                ),
            )
    }
}

/** Message actions use the same compact edit-menu surface as native text selections. */
@Composable
internal fun PrismContextMenuAnchor(
    expanded: Boolean,
    close: () -> Unit,
    actions: List<PrismEditAction>,
    anchor: @Composable () -> Unit,
) {
    val view = LocalView.current
    val currentClose by rememberUpdatedState(close)
    val session = remember(view) { SelectionSession(view) { currentClose() } }
    DisposableEffect(session) {
        onDispose { TextSelectionSession.release(session) }
    }
    LaunchedEffect(expanded) {
        session.active = expanded
        session.visible = expanded
        if (expanded) TextSelectionSession.show(session)
        else {
            kotlinx.coroutines.delay(160)
            TextSelectionSession.release(session)
        }
    }
    SideEffect {
        session.items = actions.map { action ->
            PrismEditAction(action.label) {
                action.run()
                currentClose()
            }
        }
    }
    Box(
        Modifier.prismSelectionActions { actions.filter { it.label != "复制文字" } }
            .onGloballyPositioned {
                session.anchor =
                    Rect(
                        it.localToScreen(androidx.compose.ui.geometry.Offset.Zero),
                        it.localToScreen(
                            androidx.compose.ui.geometry.Offset(
                                it.size.width.toFloat(),
                                it.size.height.toFloat(),
                            ),
                        ),
                    )
            },
    ) {
        anchor()
    }
}

/** Install once per real Android window, including centered sheets and document dialogs. */
@Composable
internal fun PrismTextSelectionHost() {
    val view = LocalView.current
    val context = LocalContext.current
    val window =
        remember(view) {
            generateSequence(view as? android.view.ViewParent) { it.parent }
                .filterIsInstance<DialogWindowProvider>()
                .firstOrNull()
                ?.window
                ?: generateSequence(context) {
                        (it as? android.content.ContextWrapper)?.baseContext
                    }
                    .filterIsInstance<android.app.Activity>()
                    .firstOrNull()
                    ?.window
        }
    DisposableEffect(view, window) {
        val previous = window?.callback
        val replacement =
            if (previous != null && view.rootView === window.decorView) {
                object : Window.Callback by previous {
                        override fun onWindowStartingActionMode(
                            callback: ActionMode.Callback,
                            type: Int,
                        ): ActionMode? {
                            if (type != ActionMode.TYPE_FLOATING)
                                return previous.onWindowStartingActionMode(callback, type)
                            val owner = window.decorView.findFocus() ?: view
                            return PrismSelectionMode(owner, callback).takeIf { it.start() }
                        }
                    }
                    .also { window.callback = it }
            } else null
        onDispose {
            if (replacement != null && window?.callback === replacement) window.callback = previous
            TextSelectionSession.current
                ?.takeIf { it.owner.rootView === view.rootView }
                ?.finish
                ?.invoke()
        }
    }
    val current = TextSelectionSession.current
    if (current != null && current.owner.rootView === view.rootView) {
        key(current) { PrismEditMenu(current) }
    }
}

private class PrismSelectionMode(
    private val owner: View,
    private val callback: ActionMode.Callback,
) : ActionMode() {
    private val commands = android.widget.PopupMenu(owner.context, owner).menu
    private var menuItems = emptyList<PrismEditAction>()
    private var finished = false
    private var created = false
    private val session = SelectionSession(owner, selecting = true, finish = ::finish)
    private var titleText: CharSequence? = null
    private var subtitleText: CharSequence? = null
    private var custom: View? = null

    fun start(): Boolean {
        if (!callback.onCreateActionMode(this, commands)) return false
        created = true
        TextSelectionSession.show(session)
        invalidate()
        return true
    }

    override fun invalidate() {
        if (finished || !created) return
        callback.onPrepareActionMode(this, commands)
        menuItems =
            (0 until commands.size())
                .map(commands::getItem)
                .filter {
                    it.isVisible &&
                        it.isEnabled &&
                        it.intent == null &&
                        canonicalEditLabel(it) != null
                }
                .map { item ->
                    PrismEditAction(checkNotNull(canonicalEditLabel(item))) {
                        // Compose 1.9 assigns sequential IDs and listeners to MenuItems.
                        // WebView and older fields still dispatch through ActionMode.
                        if (!finished && !commands.performIdentifierAction(item.itemId, 0))
                            callback.onActionItemClicked(this, item)
                        // A context-menu provider may close asynchronously without releasing its
                        // ActionMode. Complete one-shot actions here so the stale toolbar cannot
                        // intercept the next selection; Select All keeps its selection controls.
                        if (canonicalEditLabel(item) != "全选") finish()
                    }
                }
        invalidateContentRect()
    }

    private fun canonicalEditLabel(item: android.view.MenuItem): String? {
        val title = item.title?.toString().orEmpty()
        if (title in setOf("复制文本", "复制 Markdown", "复制 JSON", "连续选择")) return title
        val standard =
            listOf(
                Triple(android.R.id.copy, android.R.string.copy, "复制"),
                Triple(android.R.id.cut, android.R.string.cut, "剪切"),
                Triple(android.R.id.paste, android.R.string.paste, "粘贴"),
                Triple(android.R.id.selectAll, android.R.string.selectAll, "全选"),
            )
        return standard
            .firstOrNull { (id, label, chinese) ->
                item.itemId == id || title == owner.context.getString(label) || title == chinese
            }
            ?.third
    }

    override fun invalidateContentRect() {
        if (finished) return
        val rect = android.graphics.Rect()
        if (callback is ActionMode.Callback2) callback.onGetContentRect(this, owner, rect)
        else rect.set(0, 0, owner.width, owner.height)
        val origin = IntArray(2)
        owner.getLocationOnScreen(origin)
        session.anchor =
            Rect(
                (rect.left + origin[0]).toFloat(),
                (rect.top + origin[1]).toFloat(),
                (rect.right + origin[0]).toFloat(),
                (rect.bottom + origin[1]).toFloat(),
            )
        val extra =
            selectionRegions
                .lastOrNull {
                    it.root === owner.rootView && it.bounds.contains(session.anchor.center)
                }
                ?.actions
                ?.invoke()
                .orEmpty()
        session.items =
            menuItems +
                extra.map { action ->
                    PrismEditAction(action.label) {
                        action.run()
                        finish()
                    }
                }
        session.visible = true
    }

    override fun hide(duration: Long) {
        if (finished) return
        session.visible = false
        owner.postDelayed(
            { if (!finished) invalidateContentRect() },
            if (duration < 0) 200L else duration,
        )
    }

    override fun finish() {
        if (finished) return
        finished = true
        session.active = false
        session.visible = false
        if (created) callback.onDestroyActionMode(this)
        owner.postDelayed(
            { TextSelectionSession.release(session) },
            160,
        )
    }

    override fun getType() = TYPE_FLOATING

    override fun getMenu(): Menu = commands

    override fun getMenuInflater() = MenuInflater(owner.context)

    override fun setTitle(title: CharSequence?) {
        titleText = title
    }

    override fun setTitle(resId: Int) {
        titleText = owner.context.getString(resId)
    }

    override fun getTitle(): CharSequence? = titleText

    override fun setSubtitle(subtitle: CharSequence?) {
        subtitleText = subtitle
    }

    override fun setSubtitle(resId: Int) {
        subtitleText = owner.context.getString(resId)
    }

    override fun getSubtitle(): CharSequence? = subtitleText

    override fun setCustomView(view: View?) {
        custom = view
    }

    override fun getCustomView(): View? = custom
}

/** FlClash's touch edit menu: 44 dp capsule, 15 dp line gap, overflow to a 250 dp card. */
@Composable
private fun PrismEditMenu(session: SelectionSession) {
    val items = session.items
    if (items.isEmpty()) return
    val density = LocalDensity.current
    val view = LocalView.current
    val windows = LocalGlassWindows.current
    val measurer = rememberTextMeasurer()
    val style = PrismTypography.subheadline
    val span = (appWindowSize().width - 32.dp).coerceAtLeast(48.dp)
    val widths = items.map {
        with(density) { measurer.measure(it.label, style).size.width.toDp() } + 32.dp
    }
    val fits = widths.fold(8.dp) { total, width -> total + width } <= span
    var count = widths.size
    if (!fits) {
        count = 0
        var used = 44.dp
        for (width in widths) {
            if (used + width > span) break
            used += width
            count++
        }
        count = max(1, count)
    }
    var expanded by remember(session, items.map { it.label }) { mutableStateOf(false) }
    val unfold by
        animateFloatAsState(
            if (expanded) 1f else 0f,
            spring(.8660254f, 300f),
            label = "edit-unfold",
        )
    val opened = remember(session) { Animatable(0f) }
    LaunchedEffect(session.visible) {
        opened.animateTo(
            if (session.visible) 1f else 0f,
            if (session.visible) spring(.8499f, 522.9f, visibilityThreshold = .001f)
            else tween(150, easing = FastOutLinearInEasing),
        )
    }
    val baseHeight = maxOf(44.dp, with(density) { 20.sp.toDp() } + 16.dp)
    val barWidth =
        (widths.take(count).fold(8.dp) { a, b -> a + b } + if (fits) 0.dp else 36.dp).coerceAtMost(
            span,
        )
    val cardWidth = minOf(250.dp, span)
    val cardHeight = baseHeight * items.size + 16.dp
    val width = androidx.compose.ui.unit.lerp(barWidth, cardWidth, unfold)
    val height = androidx.compose.ui.unit.lerp(baseHeight, cardHeight, unfold)
    val corner = androidx.compose.ui.unit.lerp(baseHeight / 2, 24.dp, unfold)
    val topInset = WindowInsets.statusBars.getTop(density)
    val bottomInset =
        max(WindowInsets.navigationBars.getBottom(density), WindowInsets.ime.getBottom(density))
    val anchor = session.anchor
    var below by remember { mutableStateOf(true) }
    val position =
        remember(anchor, topInset, bottomInset, density) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val root = IntArray(2)
                    view.rootView.getLocationOnScreen(root)
                    val selection = anchor.translate(-root[0].toFloat(), -root[1].toFloat())
                    val gap = with(density) { 15.dp.roundToPx() }
                    val margin = with(density) { 16.dp.roundToPx() }
                    val bottom =
                        menuViewportBottom(windowSize.height, view.rootView.height, bottomInset)
                    val result =
                        editMenuPosition(
                            selection,
                            popupContentSize,
                            windowSize.width,
                            topInset,
                            bottom,
                            margin,
                            gap,
                        )
                    below = result.y >= selection.bottom
                    return result
                }
            }
        }
    Popup(
        position,
        onDismissRequest = session.finish,
        properties =
            PopupProperties(
                focusable = false,
                clippingEnabled = false,
                // ACTION_OUTSIDE is a down event, including handle drags. The host observes
                // completed taps instead and clears the selection as well as the toolbar.
                dismissOnClickOutside = !session.selecting,
            ),
    ) {
        GlassWindowContent {
            CompositionLocalProvider(
                LocalGlassBackdrop provides windows.firstOrNull(),
                LocalGlassBackdropOverlays provides windows.drop(1),
            ) {
                Box(
                    Modifier.width(width)
                        .height(height)
                        .graphicsLayer {
                            alpha = opened.value.coerceIn(0f, 1f)
                            scaleX = .2f + .8f * opened.value
                            scaleY = scaleX
                            transformOrigin =
                                androidx.compose.ui.graphics.TransformOrigin(
                                    .5f,
                                    if (below) 0f else 1f,
                                )
                        }
                        .testTag("text-selection-toolbar"),
                ) {
                    LiquidGlass(
                        Modifier.matchParentSize(),
                        corner = corner.value,
                        finish = GlassFinish.Menu,
                    )
                    if (expanded) {
                        Column(
                            Modifier.fillMaxSize()
                                .clip(ContinuousShape(corner))
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp),
                        ) {
                            items.forEach { item ->
                                DshaTextButton(
                                    item.run,
                                    Modifier.fillMaxWidth().height(baseHeight),
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                ) {
                                    DshaButtonLabel(
                                        item.label,
                                        style = style,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxSize()
                                .clip(ContinuousShape(corner))
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items.take(count).forEachIndexed { index, item ->
                                Box(
                                    Modifier.width(widths[index])
                                        .fillMaxHeight()
                                        .clip(ContinuousShape(12.dp))
                                        .clickable(
                                            interactionSource =
                                                remember { MutableInteractionSource() },
                                            indication = null,
                                            role = Role.Button,
                                            onClick = item.run,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        item.label,
                                        style = style,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            if (!fits)
                                DshaIconButton(
                                    "更多文字操作",
                                    { expanded = true },
                                    size = 36.dp,
                                    glass = false,
                                ) {
                                    androidx.compose.material3.Icon(
                                        AppIcons.ArrowOut,
                                        null,
                                        Modifier.size(18.dp),
                                    )
                                }
                        }
                    }
                }
            }
        }
    }
}
