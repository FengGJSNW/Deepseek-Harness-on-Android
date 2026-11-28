package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val settingsPageColor: Color
    @Composable
    get() =
        if (MaterialTheme.colorScheme.surface.luminance() < .5f)
            MaterialTheme.colorScheme.background
        else DshaSurface.page

internal val settingsInsetColor: Color
    @Composable
    get() =
        if (MaterialTheme.colorScheme.surface.luminance() < .5f)
            MaterialTheme.colorScheme.surfaceContainerLow
        else DshaSurface.inset

internal val settingsCardColor: Color
    @Composable
    get() =
        if (MaterialTheme.colorScheme.surface.luminance() < .5f)
            MaterialTheme.colorScheme.surfaceContainerHigh
        else DshaSurface.card

internal val pageBottomInset: Dp
    @Composable
    get() =
        WindowInsets.navigationBars
            .union(WindowInsets.displayCutout)
            .exclude(WindowInsets.ime)
            .asPaddingValues()
            .calculateBottomPadding()

/** The backdrop includes both the page's actual background and its scrolling settings. */
@Composable
internal fun SettingsPageLayout(
    title: String,
    back: () -> Unit,
    icon: ImageVector = AppIcons.ArrowBack,
    label: String = "返回",
    fluid: Boolean = false,
    scroll: () -> Int = { 0 },
    content: @Composable (Dp) -> Unit,
) {
    val pageColor = settingsPageColor
    val headerHeight =
        maxOf(ConversationTitleBarHeight, with(LocalDensity.current) { 22.sp.toDp() + 20.dp })
    val headerPx = with(LocalDensity.current) { headerHeight.toPx() }
    FadingHeaderLayout(
        height = pageHeaderInsets.asPaddingValues().calculateTopPadding() + headerHeight,
        color = pageColor,
        headerOpacity = { if (fluid) settingsHeaderOpacity(scroll().toFloat(), headerPx) else 1f },
        footerHeight = pageBottomInset + 16.dp,
        footerColor = pageColor.copy(alpha = .56f),
        header = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                PageTitleRow(
                    title = title,
                    modifier =
                        Modifier.widthIn(max = 720.dp)
                            .fillMaxWidth()
                            .windowInsetsPadding(pageHeaderInsets)
                            .height(headerHeight),
                    titleModifier = Modifier.semantics { heading() },
                    leading = { ChatHeaderIcon(label, icon, back) },
                )
            }
        },
    ) { inset ->
        Box(Modifier.fillMaxSize().background(pageColor), contentAlignment = Alignment.TopCenter) {
            if (fluid)
                FluidSettingsBackground(
                    Modifier.fillMaxSize(),
                    effectHeight = headerHeight + 280.dp,
                    scroll = scroll,
                )
            Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) { content(inset) }
        }
    }
}
