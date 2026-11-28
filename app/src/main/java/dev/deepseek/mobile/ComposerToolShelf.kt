package dev.deepseek.mobile

import android.content.Context
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import dev.deepseek.mobile.terminal.TerminalLevel
import kotlin.math.roundToInt
import kotlin.math.sin

internal val ShelfClearance = 54.dp
internal val ToolIds = listOf("attach", "access", "terminal", "markdown")
internal val LocalWhaleStep = compositionLocalOf<MutableState<Rect>?> { null }

@Stable
internal class ToolShelf(
    initial: List<String>,
    initialOrder: List<String>,
    val onDragCompleted: () -> Unit = {},
    val save: (List<String>, List<String>) -> Unit,
) {
    private var toolOrder by mutableStateOf((initialOrder + ToolIds).distinct())
    var pins by mutableStateOf(initial)
        private set

    val openingPointer = PressMenuTracking()
    val clock = PrismPopupClock()
    var capacity by mutableIntStateOf(0)
    var open by mutableStateOf(false)
    var origin by mutableStateOf(Offset.Zero)
    var home by mutableStateOf(Rect.Zero)
    var modelLeft by mutableFloatStateOf(0f)
    var islandTop by mutableFloatStateOf(0f)
    var target by mutableStateOf(Rect.Zero)
    var measuredCard by mutableStateOf(Rect.Zero)
    var carrying by mutableStateOf<String?>(null)
    var finger by mutableStateOf(Offset.Zero)
    val toolCenters = mutableStateMapOf<String, Offset>()
    var floating by mutableStateOf<String?>(null)
    var pickup by mutableStateOf(Offset.Zero)

    private var dragStart = Offset.Zero
    private var dragSlop = 0f

    fun start(id: String, point: Offset, center: Offset, touchSlop: Float = 0f) {
        dragStart = point
        dragSlop = touchSlop
        pickup = center
        finger = point
        carrying = id
        floating = id
        open = true
    }

    fun finishDrag() {
        carrying = null
    }

    val remaining
        get() = toolOrder - pins.take(capacity).toSet()

    val settled
        get() = open && clock.opening >= PrismPopupMotion.OPEN_SECONDS && clock.returning == null

    val homeInSlot
        get() = !clock.retained || settled

    fun place(tool: String, index: Int?) {
        val list = (pins - tool).toMutableList()
        if (index != null) list.add(index.coerceIn(0, list.size), tool)
        pins = list
        save(list, toolOrder)
    }

    fun insertionIndex(point: Offset): Int? {
        val slot = home.width
        val card = target.takeUnless { it.isEmpty } ?: measuredCard
        if (slot <= 0 || card.isEmpty || !card.inflate(slot * .45f).contains(point)) return null
        return ((point.x - card.left - slot * 4f / 44f) / slot)
            .roundToInt()
            .coerceIn(0, remaining.count { it != carrying })
    }

    fun release() {
        val tool = carrying ?: return
        val slot = home.width
        val insertion = insertionIndex(finger)
        var accepted = false
        if (insertion != null) {
            val before = (remaining - tool).getOrNull(insertion)
            val reordered = (toolOrder - tool).toMutableList()
            reordered.add(before?.let { reordered.indexOf(it) } ?: reordered.size, tool)
            toolOrder = reordered
            place(tool, null)
            accepted = true
        } else if (
            slot > 0 &&
                finger.y in home.top..home.bottom &&
                finger.x >= home.left &&
                finger.x <= modelLeft
        ) {
            val index = ((finger.x - home.right) / slot).toInt().coerceAtLeast(0)
            place(tool, index.coerceAtMost((capacity - 1).coerceAtLeast(0)))
            accepted = true
        }
        carrying = null
        if (accepted && (finger - dragStart).getDistance() > dragSlop) onDragCompleted()
    }
}

@Composable
internal fun rememberToolShelf(session: String): ToolShelf {
    val context = LocalContext.current
    return remember(session, context) {
        val prefs = context.getSharedPreferences("composer-tools", Context.MODE_PRIVATE)
        ToolShelf(
            prefs
                .getString("pins", "attach,access,terminal")
                .orEmpty()
                .split(",")
                .filter { it in ToolIds }
                .distinct(),
            prefs.getString("shelf-order", "").orEmpty().split(",").filter { it in ToolIds },
            onDragCompleted = WorkToolbarHints::completeDrag,
        ) { pins, order ->
            prefs
                .edit()
                .putString("pins", pins.joinToString(","))
                .putString("shelf-order", order.joinToString(","))
                .apply()
        }
    }
}

@Composable
internal fun ToolboxSlot(shelf: ToolShelf, press: GlassPressMotion, toggle: () -> Unit) {
    val currentToggle by rememberUpdatedState(toggle)
    var slot by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(
        Modifier.size(44.dp)
            .onGloballyPositioned {
                slot = it
                shelf.home = Rect(it.positionInRoot(), it.size.toSize())
            }
            .testTag("toolbox")
            .glassPress(press)
            .openMenuOnDown(shelf.openingPointer, { slot?.localToScreen(it) ?: it }) {
                val opening = !shelf.open
                currentToggle()
                opening
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = toggle,
            )
            .semantics {
                contentDescription = "工具箱"
                stateDescription = if (shelf.open) "已展开" else "已收起"
            },
        contentAlignment = Alignment.Center,
    ) {
        // Retain this source node even during the morph. Once open, its home face must still
        // follow the real toolbar in the same layout pass when the draft height changes.
        Box(
            Modifier.size(40.dp, 32.dp).graphicsLayer { alpha = if (shelf.homeInSlot) 1f else 0f },
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassPress provides press) {
                PrismGlassPane(
                    Modifier.size(40.dp, 32.dp),
                    Rect(0f, 0f, 40f, 32f),
                    16f,
                    null,
                    0f,
                    1f,
                    2.dp,
                    material = 0f,
                )
                Icon(
                    AppIcons.Toolbox,
                    null,
                    Modifier.size(22.dp).testTag("toolbox-home-icon"),
                    tint = if (shelf.settled) WhaleBlue else WhaleInk,
                )
            }
        }
    }
}

private fun toolIcon(id: String, c: Conversation) =
    when (id) {
        "attach" -> AppIcons.Paperclip
        "access" -> accessIcon(c.access)
        "terminal" -> terminalIcon(c.terminalLevel)
        else -> AppIcons.Markdown
    }

@Composable
internal fun ComposerTool(
    id: String,
    c: Conversation,
    shelf: ToolShelf,
    menu: String,
    setMenu: (String) -> Unit,
    preview: Boolean,
    setPreview: (Boolean) -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val haptics = rememberUiHaptics()
    val tracking = remember(id) { PressMenuTracking() }
    val showMenu by rememberUpdatedState(setMenu)
    val allowed by rememberUpdatedState(id != "markdown")
    val menuGroup = LocalMenuAnchorGroup.current
    val actionAnchor = remember { Any() }
    val ownerRoot = LocalView.current.rootView
    val menuRoot =
        LocalMenuOverlay.current?.root ?: MainActivity.current?.window?.decorView ?: ownerRoot
    val togglePreview by rememberUpdatedState {
        setMenu("")
        setPreview(!preview)
    }
    // Modal menus consume outside taps. Register the direct toggle alongside their anchors so
    // switching from an open pane still activates it with one tap, including from the tool shelf.
    DisposableEffect(menuGroup, id, ownerRoot, menuRoot) {
        if (id == "markdown")
            menuGroup?.register(
                actionAnchor,
                {
                    coordinates
                        ?.takeIf { it.isAttached }
                        ?.let {
                            menuAnchorBoundsInWindow(it, ownerRoot, menuRoot)
                        } ?: Rect.Zero
                },
            ) {
                togglePreview()
                true
            }
        onDispose { menuGroup?.remove(actionAnchor) }
    }
    val wobble =
        if (shelf.carrying != null && shelf.carrying != id) {
            val cycle = rememberInfiniteTransition(label = "organize-tools")
            cycle.animateFloat(
                0f,
                1f,
                infiniteRepeatable(tween(300, easing = LinearEasing)),
                label = id,
            )
        } else null
    CompositionLocalProvider(LocalCarriedMenu provides tracking) {
        Box(
            Modifier.size(44.dp)
                .onGloballyPositioned {
                    coordinates = it
                    shelf.toolCenters[id] =
                        it.localToRoot(Offset(it.size.width / 2f, it.size.height / 2f))
                }
                .semantics {
                    customActions =
                        listOf(
                            CustomAccessibilityAction(if (id in shelf.pins) "取消固定" else "固定到下栏") {
                                shelf.place(id, if (id in shelf.pins) null else 0)
                                true
                            },
                        )
                }
                .composerToolGesture(
                    id,
                    shelf,
                    tracking,
                    { coordinates },
                    { allowed },
                    { showMenu(if (it) id else "") },
                ) {
                    haptics.perform(UiHaptic.Selection)
                }
                .graphicsLayer {
                    alpha = if (shelf.floating == id) 0f else 1f
                    rotationZ =
                        wobble?.let {
                            3.3f * sin((it.value + ToolIds.indexOf(id) * .29f) * 6.283185f)
                        } ?: 0f
                },
        ) {
            if (id == "markdown")
                MarkdownPreviewToggle(preview) {
                    setMenu("")
                    setPreview(it)
                }
            else {
                val label =
                    when (id) {
                        "attach" -> "添加附件"
                        "access" -> "操作权限：" + accessTitle(c.access)
                        else ->
                            "终端：" +
                                if (c.sandboxEnabled) "Sandbox"
                                else if (c.terminalEnabled) TerminalLevel.of(c.terminalLevel).title
                                else "已关闭"
                    }
                ToolbarMenuAnchor(
                    menu == id,
                    { if (menu == id) setMenu("") },
                    when (id) {
                        "attach" -> 270.dp
                        "access" -> menuWidthForText(218.dp)
                        else -> menuWidthForText(212.dp)
                    },
                    onOpen = { setMenu(id) },
                    anchor = {
                        ToolbarButton(
                            toolIcon(id, c),
                            label,
                            when (id) {
                                "attach" -> "toolbar-Paperclip"
                                "access" -> "toolbar-Access"
                                else -> "toolbar-Terminal"
                            },
                            when (id) {
                                "access" -> accessColor(c.access)
                                "terminal" ->
                                    if (c.terminalEnabled) terminalColor(c.terminalLevel)
                                    else WhaleMuted
                                else -> WhaleInk
                            },
                        ) {
                            setMenu(if (menu == id) "" else id)
                        }
                    },
                ) {
                    ComposerOptions(id, c)
                }
            }
        }
    }
}

@Composable
internal fun ToolShelfOverlay(
    shelf: ToolShelf,
    c: Conversation,
    press: GlassPressMotion,
    tool: @Composable (String) -> Unit,
) {
    val home = shelf.home
    val platform = LocalWhaleStep.current
    if (home.isEmpty) return
    val density = LocalDensity.current.density
    val clock = shelf.clock
    val slots = shelf.remaining
    val width by
        animateDpAsState(
            (44 *
                    (slots.size + if (shelf.carrying != null && shelf.carrying !in slots) 1 else 0)
                        .coerceAtLeast(1) + 8)
                .dp,
            spring(.9f, 650f),
            label = "shelf-width",
        )
    val left = home.left + 2f * density
    val bottom = shelf.islandTop - 4f * density
    val destination = Rect(left, bottom - 48f * density, left + width.value * density, bottom)
    SideEffect {
        clock.ready = true
        shelf.target = destination
    }
    LaunchedEffect(shelf.open) {
        clock.ready = true
        clock.move(shelf.open)
    }
    // The attachment menu's two lobes and shared contour are measured in dp.
    fun dpRect(rect: Rect) = Rect((rect.topLeft - shelf.origin) / density, rect.size / density)
    val anchor =
        dpRect(
            Rect(
                home.left + 2 * density,
                home.top + 6 * density,
                home.right - 2 * density,
                home.bottom - 6 * density,
            ),
        )
    val card = dpRect(destination)
    val frame = clock.buttonFrame(anchor, card, false)
    val resting = !clock.retained
    DisposableEffect(platform) { onDispose { platform?.value = Rect.Zero } }
    if (resting) {
        SideEffect { platform?.value = Rect.Zero }
        return
    }
    val plate = if (resting) anchor else frame.platter
    val drop = if (resting) null else frame.droplet
    val bounds =
        if (drop == null) plate
        else
            Rect(
                minOf(plate.left, drop.left),
                minOf(plate.top, drop.top),
                maxOf(plate.right, drop.right),
                maxOf(plate.bottom, drop.bottom),
            )
    val settled = shelf.settled
    val carry =
        carriedCardPress(shelf.openingPointer, destination.size, settled && shelf.carrying == null)
    val ledge =
        if (settled && platform != null) destination.translate(carry.transform().offset)
        else Rect.Zero
    SideEffect { platform?.value = ledge }
    val content = if (resting) 0f else frame.content
    val sourceAlpha = if (resting) 1f else frame.glyph
    val radius =
        if (resting) anchor.height / 2 else (frame.radius - 7f * frame.shadow).coerceAtLeast(1f)
    Box(
        Modifier.absoluteOffset(bounds.left.dp, bounds.top.dp)
            .requiredSize(bounds.width.dp, bounds.height.dp)
            .onGloballyPositioned {
                shelf.measuredCard =
                    if (settled) Rect(it.positionInRoot(), it.size.toSize()) else Rect.Zero
            }
            .graphicsLayer {
                val pose = carry.transform()
                translationX = pose.offset.x
                translationY = pose.offset.y
                scaleX = pose.scaleX
                scaleY = pose.scaleY
            }
            .testTag("toolbox-glass"),
    ) {
        CompositionLocalProvider(LocalGlassPress provides if (settled) null else press) {
            PrismGlassPane(
                Modifier.matchParentSize(),
                plate.translate(-bounds.topLeft),
                radius,
                drop?.translate(-bounds.topLeft),
                frame.blend,
                1f,
                (2f + 4f * frame.shadow).dp,
                material = if (resting) 0f else frame.shadow,
            )
        }
        if (sourceAlpha > 0f) {
            val center = (drop?.center ?: anchor.center) - bounds.topLeft
            Icon(
                AppIcons.Toolbox,
                null,
                Modifier.absoluteOffset((center.x - 11f).dp, (center.y - 11f).dp)
                    .size(22.dp)
                    .graphicsLayer { alpha = sourceAlpha },
                tint = WhaleInk,
            )
        }
        if (content > .35f) {
            Box(
                Modifier.absoluteOffset((plate.left - bounds.left).dp, (plate.top - bounds.top).dp)
                    .size(plate.width.dp, plate.height.dp)
                    .clipToBounds(),
                contentAlignment = androidx.compose.ui.AbsoluteAlignment.CenterLeft,
            ) {
                val held = shelf.carrying
                val gap = held?.let { shelf.insertionIndex(shelf.finger) }
                val compact = slots.filterNot { it == held }
                slots.forEachIndexed { original, id ->
                    key(id) {
                        val index = compact.indexOf(id)
                        val place =
                            if (gap == null || index < 0) original
                            else index + if (index >= gap) 1 else 0
                        val x by
                            animateDpAsState(
                                (4 + place * 44).dp,
                                spring(dampingRatio = .78f, stiffness = 560f),
                                label = "tool-position",
                            )
                        Box(
                            Modifier.absoluteOffset { IntOffset(x.roundToPx(), 0) }
                                .requiredSize(44.dp)
                                .graphicsLayer {
                                    alpha = ((content - .35f) / .65f).coerceIn(0f, 1f)
                                },
                        ) {
                            tool(id)
                        }
                    }
                }
            }
        }
    }
    val (copy, opacity) = PrismPopupMotion.homeLobe(frame, anchor)
    // The travelling lobe is needed only while opening/closing; a settled duplicate would
    // lag the actual slot by one root-coordinate callback after a Markdown label is inserted.
    if (!shelf.homeInSlot && opacity > 0f) {
        Box(
            Modifier.absoluteOffset(copy.left.dp, copy.top.dp).size(copy.width.dp, copy.height.dp),
        ) {
            val rect = Rect(0f, 0f, copy.width, copy.height)
            PrismGlassPane(
                Modifier.matchParentSize(),
                rect,
                copy.height / 2f,
                null,
                0f,
                opacity,
                2.dp,
                material = 0f,
            )
            Icon(
                AppIcons.Toolbox,
                null,
                Modifier.align(Alignment.Center)
                    .size((22f * copy.height / anchor.height).dp)
                    .graphicsLayer { alpha = opacity },
                tint =
                    if (settled) WhaleBlue
                    else androidx.compose.ui.graphics.lerp(WhaleInk, WhaleBlue, opacity),
            )
        }
    }
    shelf.floating?.let { id -> key(id) { FloatingTool(id, c, shelf) } }
}

@Composable
private fun FloatingTool(id: String, c: Conversation, shelf: ToolShelf) {
    val held = shelf.carrying == id
    val landing = shelf.toolCenters[id] ?: shelf.pickup
    val releasedAt = remember(held) { shelf.finger }
    val returnProgress = remember(held) { Animatable(0f) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(held) { scale.animateTo(if (held) 1.2f else 1f, spring(.72f, 720f)) }
    LaunchedEffect(held) {
        if (!held) {
            returnProgress.animateTo(1f, spring(.86f, 520f))
            shelf.floating = null
        }
    }
    val density = LocalDensity.current.density
    Box(
        Modifier.absoluteOffset {
                val point =
                    (if (held) shelf.finger
                    else
                        androidx.compose.ui.geometry.lerp(
                            releasedAt,
                            landing,
                            returnProgress.value,
                        )) - shelf.origin
                IntOffset(
                    (point.x - 17f * density).roundToInt(),
                    (point.y - 17f * density).roundToInt(),
                )
            }
            .size(34.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .shadow(5.dp, ContinuousShape(12.dp))
            .background(Color.White, ContinuousShape(12.dp))
            .testTag("floating-tool")
            .semantics { stateDescription = if (held) "正在拖动" else "正在归位" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            toolIcon(id, c),
            null,
            Modifier.size(22.dp),
            tint =
                when (id) {
                    "access" -> accessColor(c.access)
                    "terminal" ->
                        if (c.terminalEnabled) terminalColor(c.terminalLevel) else WhaleMuted
                    else -> WhaleInk
                },
        )
    }
}
