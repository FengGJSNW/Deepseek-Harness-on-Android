package dev.deepseek.mobile

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick

/**
 * These modal selections intentionally survive Activity recreation; independent tests reset them.
 */
internal fun resetTransientUiForTest() {
    OfficialChatNavigation.cancelLogin()
    ReasoningState.close()
    WorkspaceState.reset()
    FilePreviewState.clear()
    ChangeState.show = false
    ChangeState.selected = null
    AssistantState.showAccessibilityInfo = false
}

/** Real Android IME animation is independent of Compose's virtual test animation clock. */
internal fun androidx.compose.ui.test.junit4.ComposeContentTestRule.awaitStableComposerTarget(
    tag: String,
) {
    var before: androidx.compose.ui.geometry.Rect? = null
    var stableSince = android.os.SystemClock.uptimeMillis()
    waitUntil(5000) {
        val activity = MainActivity.current
        val ime =
            activity
                ?.window
                ?.decorView
                ?.rootWindowInsets
                ?.isVisible(android.view.WindowInsets.Type.ime()) == true
        val rect = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val now = android.os.SystemClock.uptimeMillis()
        if (rect != before || !ime) {
            before = rect
            stableSince = now
            false
        } else now - stableSince >= 140
    }
}


internal fun androidx.compose.ui.test.junit4.ComposeContentTestRule.revealComposerTool(tag: String) {
    if (onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        onNodeWithTag("toolbox").performClick()
    onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
}
