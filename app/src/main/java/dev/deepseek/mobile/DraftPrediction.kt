package dev.deepseek.mobile

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow

/** A local completion drawn only from the user's messages in this context. */
@Composable
internal fun DraftPrediction(
    draft: String,
    candidates: () -> Sequence<String>,
    apply: (String) -> Unit,
) {
    if (!SettingsPreferences.predictions || draft.trim().length !in 2..100) return
    val candidate =
        candidates().take(100).firstOrNull {
            it.length in (draft.length + 1)..240 && it.startsWith(draft, ignoreCase = true)
        } ?: return
    DshaTextButton(onClick = { apply(candidate) }) {
        Text(
            candidate,
            style = PrismTypography.footnote,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
