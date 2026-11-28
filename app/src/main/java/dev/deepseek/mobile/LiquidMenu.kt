package dev.deepseek.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlin.math.*

private data class MenuWindow(
    val root: android.view.View,
    val safeTop: Int,
    val keyboard: Int,
    val navigationBar: Int,
    val freezeInk: Boolean,
)

private val LocalMenuWindow = compositionLocalOf<MenuWindow?> { null }

private class GlassMenuScope {
    var children by mutableIntStateOf(0)
    var childClock by mutableStateOf<PrismPopupClock?>(null)
    var childAnchorTop by mutableFloatStateOf(0f)
    var afterReturn: (() -> Unit)? = null
    var cardBounds by mutableStateOf(Rect.Zero)
    val position = PopupPlacementState()
}

private val LocalGlassMenuScope = staticCompositionLocalOf<GlassMenuScope?> { null }

/** Defer navigation until the source button or row has landed. */
internal val LocalAfterMenuReturn = staticCompositionLocalOf<((() -> Unit) -> Unit)> { { it() } }

internal val LocalDismissMenuStack = staticCompositionLocalOf<() -> Unit> { {} }
internal val LocalMenuInIsland = staticCompositionLocalOf { false }
internal val LocalMenuOwnerScroll = compositionLocalOf<ScrollState?> { null }

internal enum class MenuPlacement {
    Above,
    Below,
    BelowControl,
    SelectedRow,
}

@Composable
internal fun LiquidMenuAnchor(
    expanded: Boolean,
    close: () -> Unit,
    width: Dp = 272.dp,
    modifier: Modifier = Modifier,
    placement: MenuPlacement = MenuPlacement.Above,
    framed: Boolean = true,
    tag: String = "toolbar-popover",
    toggleAnchor: Boolean = false,
    bare: Boolean = true,
    sharedGlass: Boolean = false,
    restoreIcon: Boolean = false,
    menuTop: Float? = null,
    menuTitle: String? = null,
    openOnPress: (() -> Unit)? = null,
    onOpen: (() -> Unit)? = openOnPress,
    openSubmenu: (() -> Unit)? = null,
    anchor: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    var anchorCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val parentMenu = LocalGlassMenuScope.current
    val hideParent = LocalDismissMenuStack.current
    val inIsland = LocalMenuInIsland.current
    val menuScope = remember { GlassMenuScope() }
    val menuPlacement = if (parentMenu != null) MenuPlacement.SelectedRow else placement
    val followsRow = menuPlacement == MenuPlacement.SelectedRow
    val clock = remember(followsRow) { PrismPopupClock(followsRow) }
    val active = expanded || clock.retained
    val ownerScroll = LocalMenuOwnerScroll.current
    val openingOffset = remember(active, ownerScroll) { if (active) ownerScroll?.value else null }
    val rowScrolled = openingOffset != null && ownerScroll?.value != openingOffset
    val showPopup = active && !rowScrolled
    DisposableEffect(parentMenu, active) {
        if (active)
            parentMenu?.let {
                it.children++
                it.childClock = clock
            }
        onDispose {
            if (active)
                parentMenu?.let {
                    it.children--
                    if (it.childClock === clock) it.childClock = null
                }
        }
    }
    val position = menuScope.position
    val ink = rememberGraphicsLayer()
    val capture = remember(active) { GlassInkCapture() }
    val density = LocalDensity.current
    val ownerRoot = LocalView.current.rootView
    val sharedScene = LocalMenuOverlay.current?.root === ownerRoot
    val freezeInk =
        LocalMenuWindow.current?.freezeInk
            ?: (ownerRoot.isHardwareAccelerated &&
                ownerRoot.layerType != android.view.View.LAYER_TYPE_SOFTWARE)
    LaunchedEffect(capture, capture.recorded) {
        if (freezeInk && capture.recorded) capture.image = ink.toImageBitmap()
    }
    val windows = LocalGlassWindows.current
    val source = windows.firstOrNull() ?: LocalGlassBackdrop.current
    // Nested Popup views are only as tall as the parent menu. All levels position in the
    // original activity or dialog window, including its system bars and keyboard.
    val menuWindow =
        LocalMenuWindow.current
            ?: MenuWindow(
                if (inIsland) ownerRoot
                else
                    source?.hostView?.rootView
                        ?: MainActivity.current?.window?.decorView
                        ?: ownerRoot,
                if (inIsland) 0 else WindowInsets.statusBars.getTop(density),
                WindowInsets.ime.getBottom(density),
                if (inIsland) 0 else WindowInsets.navigationBars.getBottom(density),
                freezeInk,
            )
    val root = menuWindow.root
    val overlays = windows.drop(1)
    val bottomInset = max(menuWindow.keyboard, menuWindow.navigationBar)
    val currentClose by rememberUpdatedState(close)
    val openAction by rememberUpdatedState(openOnPress)
    val isExpanded by rememberUpdatedState(expanded)
    val groupAction by rememberUpdatedState(onOpen)
    val menuGroup = LocalMenuAnchorGroup.current
    DisposableEffect(menuGroup, menuScope, toggleAnchor, onOpen != null) {
        if (toggleAnchor && onOpen != null)
            menuGroup?.register(menuScope, { anchorBounds }) {
                if (menuScope.afterReturn == null && groupAction != null) {
                    groupAction?.invoke()
                    true
                } else false
            }
        onDispose { menuGroup?.remove(menuScope) }
    }
    val inheritedTracking = LocalCarriedMenu.current
    val tracking = remember { PressMenuTracking() }
    val carry = inheritedTracking ?: tracking
    val depth = LocalMenuDepth.current + 1
    DisposableEffect(carry, menuScope, showPopup, expanded) {
        if (showPopup && expanded) carry.layer(menuScope, depth)
        onDispose { carry.layer(menuScope, null) }
    }
    val submenuTarget =
        if (parentMenu != null && !expanded && openSubmenu != null)
            Modifier.menuPickTarget(
                inheritedTracking,
                menuScope,
                dwell = true,
                onPick = openSubmenu,
            )
        else Modifier
    val haptics = rememberUiHaptics()
    val openGesture =
        if (openOnPress == null) Modifier
        else
            Modifier.openMenuOnDown(
                carry,
                { offset ->
                    anchorCoordinates?.takeIf { it.isAttached }?.localToScreen(offset) ?: offset
                },
            ) {
                when {
                    isExpanded -> {
                        currentClose()
                        false
                    }
                    menuScope.afterReturn != null -> false
                    else -> {
                        haptics.perform(UiHaptic.Selection)
                        openAction?.invoke()
                        true
                    }
                }
            }
    BackHandler(expanded) { currentClose() }
    LaunchedEffect(expanded, rowScrolled) {
        if (rowScrolled) {
            clock.hide()
            if (expanded) currentClose()
        } else if (expanded && menuScope.afterReturn != null) {
            currentClose()
        } else {
            capture.homeDrawn = false
            clock.move(expanded) {
                // Let the owner paint while the landed glyph still covers it. Bound this by
                // frames, not a timer: an unplaced owner cannot acknowledge a draw.
                if (!sharedScene) {
                    for (frame in 0..1) {
                        withFrameNanos {}
                        if (capture.homeDrawn) break
                    }
                    withFrameNanos {}
                }
            }
            if (!expanded) {
                val action = menuScope.afterReturn
                menuScope.afterReturn = null
                action?.invoke()
            }
        }
    }
    fun measuredAnchor(coordinates: LayoutCoordinates) =
        menuAnchorBoundsInWindow(coordinates, ownerRoot, root)
    // Capture the live row pose when its menu activates, then keep it while its parent recedes.
    val pinnedAnchor =
        remember(active) {
            anchorCoordinates?.takeIf { it.isAttached }?.let(::measuredAnchor) ?: anchorBounds
        }
    SideEffect {
        if (active && parentMenu?.childClock === clock) parentMenu.childAnchorTop = pinnedAnchor.top
    }
    val pinnedParent = remember(active) { parentMenu?.cardBounds?.takeUnless { it.isEmpty } }
    Box(
        modifier
            .then(openGesture)
            .then(submenuTarget)
            .inactiveIf(followsRow && clock.retained && !expanded)
            .onGloballyPositioned {
                anchorCoordinates = it
                anchorBounds = measuredAnchor(it)
            },
    ) {
        val paneReady = showPopup && clock.retained && clock.ready
        val sourceAtHome =
            clock.sourceAtRest ||
                (restoreIcon &&
                    clock.opening >= PrismPopupMotion.OPEN_SECONDS &&
                    clock.returning == null)
        val paintInPopup = paneReady && !sourceAtHome
        CompositionLocalProvider(
            LocalGlassInkCapture provides (if (showPopup) capture else null),
            LocalHideGlassPane provides
                (paintInPopup && capture.recorded && (!freezeInk || capture.image != null)),
        ) {
            // Keep the source's draw node attached when the popup returns to its anchor.
            val sourceInk =
                Modifier.popupSourceInk(
                    ink,
                    capture,
                    paintInPopup,
                    enabled = showPopup,
                    returningHome = clock.sourceAtRest,
                )
            Box(sourceInk) {
                if (parentMenu != null && openSubmenu != null)
                    CompositionLocalProvider(LocalCarriedMenu provides null) { anchor() }
                else anchor()
            }
        }
        if (showPopup) {
            MenuPopup(
                popupPositionProvider =
                    remember(position) {
                        object : PopupPositionProvider {
                            override fun calculatePosition(
                                anchorBounds: IntRect,
                                windowSize: IntSize,
                                layoutDirection: LayoutDirection,
                                popupContentSize: IntSize,
                            ) = IntOffset.Zero
                        }
                    },
                onDismissRequest = { if (expanded && menuScope.children == 0) currentClose() },
                properties =
                    PopupProperties(
                        focusable = false,
                        clippingEnabled = false,
                        securePolicy = SecureFlagPolicy.Inherit,
                    ),
            ) {
                GlassWindowContent {
                    val menuScroll = if (framed) rememberScrollState() else null
                    CompositionLocalProvider(
                        LocalGlassMenuScope provides menuScope,
                        LocalMenuWindow provides menuWindow,
                        LocalMenuOwnerScroll provides menuScroll,
                        LocalDismissMenuStack provides
                            {
                                menuScope.afterReturn = null
                                clock.hide()
                                currentClose()
                                hideParent()
                            },
                        LocalMenuDepth provides depth,
                        LocalCarriedMenu provides carry,
                        LocalAfterMenuReturn provides
                            { action ->
                                if (expanded && menuScope.afterReturn == null) {
                                    menuScope.afterReturn = action
                                    currentClose()
                                }
                            },
                        LocalGlassBackdrop provides source,
                        LocalGlassBackdropOverlays provides overlays,
                        LocalGlassBackdropMotion provides clock.motion,
                        LocalGlassPress provides null,
                    ) {
                        MenuDismissSurface(
                            IntSize(root.width, root.height),
                            expanded,
                            { menuScope.cardBounds },
                            { menuScope.children == 0 },
                            { currentClose() },
                            onAnchorPress = { point ->
                                // Invoke explicit actions only; never forward a touch under the
                                // modal.
                                if (menuScope.children != 0 || menuScope.afterReturn != null) false
                                else if (
                                    toggleAnchor &&
                                        anchorBounds.contains(point) &&
                                        (restoreIcon ||
                                            !expanded ||
                                            !menuScope.cardBounds.contains(point)) &&
                                        (expanded || groupAction != null)
                                ) {
                                    haptics.perform(UiHaptic.Selection)
                                    if (expanded) currentClose() else groupAction?.invoke()
                                    true
                                } else
                                    parentMenu == null &&
                                        menuGroup?.activateAt(point, menuScope) == true
                            },
                        ) {
                            PrismPopupSurface(
                                clock,
                                (if (parentMenu == null) anchorBounds
                                else pinnedAnchor.takeUnless { it.isEmpty } ?: anchorBounds),
                                IntSize(root.width, root.height),
                                menuWindow.safeTop,
                                bottomInset,
                                if (framed) (width * .86f).coerceAtLeast(160.dp) else width,
                                menuPlacement,
                                position,
                                ink,
                                capture.image,
                                freezeInk,
                                bare && !followsRow,
                                sharedGlass,
                                expanded,
                                alignedTop = if (parentMenu == null) menuTop else null,
                                restoreIcon = restoreIcon && !followsRow,
                                receding = menuScope.childClock?.unfold?.coerceIn(0f, 1f) ?: 0f,
                                recedeAnchorTop = menuScope.childAnchorTop,
                                parentCard = pinnedParent,
                                onCard = {
                                    if (menuScope.cardBounds != it) menuScope.cardBounds = it
                                },
                                canClose = { menuScope.children == 0 },
                                close = { currentClose() },
                            ) {
                                Column(
                                    Modifier.then(
                                            if (menuScroll != null)
                                                Modifier.verticalScroll(menuScroll).padding(6.dp)
                                            else Modifier,
                                        )
                                        .inactiveIf(!expanded || menuScope.children > 0)
                                        .testTag(tag),
                                ) {
                                    if (menuTitle != null) {
                                        GlassMenuRow(AppIcons.ArrowBack, menuTitle) {
                                            currentClose()
                                        }
                                        GlassMenuGap()
                                    } else if (parentMenu != null) {
                                        GlassMenuRow(AppIcons.ArrowBack, "返回") { currentClose() }
                                        GlassMenuGap()
                                    }
                                    content()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun menuAnchorBoundsInWindow(
    coordinates: LayoutCoordinates,
    ownerRoot: android.view.View,
    root: android.view.View,
): Rect {
    if (ownerRoot === root) return coordinates.boundsInWindow()
    val ownerScreen = IntArray(2)
    val ownerWindow = IntArray(2)
    val rootScreen = IntArray(2)
    val rootWindow = IntArray(2)
    ownerRoot.getLocationOnScreen(ownerScreen)
    ownerRoot.getLocationInWindow(ownerWindow)
    root.getLocationOnScreen(rootScreen)
    root.getLocationInWindow(rootWindow)
    return coordinates
        .boundsInWindow()
        .translate(
            Offset(
                (ownerScreen[0] - ownerWindow[0] - rootScreen[0] + rootWindow[0]).toFloat(),
                (ownerScreen[1] - ownerWindow[1] - rootScreen[1] + rootWindow[1]).toFloat(),
            ),
        )
}

@Composable
internal fun menuWidthForText(width: Dp) =
    width * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)

@Composable
internal fun SelectedMenuMark(size: Dp = 20.dp) {
    val dark = isSystemInDarkTheme()
    Box(
        Modifier.size(size)
            .background(if (dark) Color(0xff365982) else Color(0xffbdd4f5), ContinuousShape(7.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            AppIcons.Check,
            null,
            Modifier.size(size * .77f),
            tint = if (dark) Color.White else Color(0xff163967),
        )
    }
}

@Composable
internal fun GlassMenuRow(
    icon: ImageVector,
    title: String,
    detail: String = "",
    selected: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    strikeTitle: Boolean = false,
    singleLineTitle: Boolean = false,
    compact: Boolean = false,
    iconBeforeText: Boolean = false,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val haptics = rememberUiHaptics()
    Row(
        Modifier.fillMaxWidth()
            .menuPickTarget(LocalCarriedMenu.current, remember { Any() }, onPick = onClick)
            .dshaPressFeedback(interactions, shape = ContinuousShape(16.dp))
            .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                haptics.perform(UiHaptic.Selection)
                onClick()
            }
            .semantics { this.selected = selected }
            .heightIn(min = if (compact) 42.dp else 48.dp)
            .padding(
                horizontal = if (compact) 8.dp else 10.dp,
                vertical = if (compact) 3.dp else 7.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val leading = compact || iconBeforeText
        val optionIcon: @Composable () -> Unit = {
            val showCheck = selected && !leading
            if (showCheck) SelectedMenuMark()
            else
                Icon(
                    icon,
                    null,
                    Modifier.size(if (compact) 17.dp else 20.dp),
                    tint = tint,
                )
        }
        if (leading) {
            optionIcon()
            Spacer(Modifier.width(8.dp))
        }
        val endPadding =
            when {
                compact -> 4.dp
                leading -> 0.dp
                else -> 10.dp
            }
        Column(Modifier.weight(1f).padding(end = endPadding)) {
            Text(
                title,
                style = PrismTypography.callout,
                color = tint,
                textDecoration =
                    if (strikeTitle) androidx.compose.ui.text.style.TextDecoration.LineThrough
                    else null,
                maxLines = if (singleLineTitle) 1 else Int.MAX_VALUE,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            if (detail.isNotEmpty())
                Text(
                    detail,
                    style =
                        if (compact)
                            PrismTypography.caption.copy(fontSize = 11.sp, lineHeight = 14.sp)
                        else PrismTypography.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        if (!leading) optionIcon()
        if (leading && selected) SelectedMenuMark()
    }
}

@Composable
internal fun GlassMenuGap() {
    Spacer(Modifier.height(4.dp))
}

@Composable
internal fun GlassCard(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier) {
        LiquidGlass(
            Modifier.matchParentSize(),
            corner = 18f,
            tint = MaterialTheme.colorScheme.surface.copy(alpha = .55f),
            finish = GlassFinish.Menu,
        )
        Box(Modifier.clip(ContinuousShape(18.dp)), content = content)
    }
}
