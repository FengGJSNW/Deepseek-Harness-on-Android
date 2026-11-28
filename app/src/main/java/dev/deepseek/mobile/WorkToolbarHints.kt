package dev.deepseek.mobile

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.random.Random

/** Local learning state; an unseen or cancelled gesture must not suppress the introduction. */
internal class ToolShelfGuide(private val prefs: SharedPreferences) {
    val needsIntroduction: Boolean
        get() =
            !prefs.getBoolean("drag-hint-seen", false) &&
                !prefs.getBoolean("tool-drag-learned", false)

    fun markShown() {
        prefs.edit().putBoolean("drag-hint-seen", true).apply()
    }

    fun completeDrag() {
        prefs.edit().putBoolean("tool-drag-learned", true).apply()
    }

    fun shouldRemind(roll: Int): Boolean =
        roll == 0 &&
            prefs.getBoolean("drag-hint-seen", false) &&
            !prefs.getBoolean("tool-drag-learned", false)
}

internal object WorkToolbarHints {
    const val message = "长按工具可拖动哦，鲸~"
    private var guide: ToolShelfGuide? = null
    var pending by mutableStateOf(false)
        private set

    fun initialize(context: Context) {
        guide = ToolShelfGuide(context.getSharedPreferences("composer-tools", Context.MODE_PRIVATE))
        pending = false
    }

    fun requestIntroduction() {
        if (guide?.needsIntroduction == true) pending = true
    }

    // The dock calls this only when it has room to actually display the bubble, including with IME.
    fun showIntroduction() {
        if (!pending) return
        pending = false
        if (guide?.needsIntroduction != true) return
        WhaleCompanion.resting = false
        WhaleCompanion.react("wave", message)
        guide?.markShown()
    }

    fun completeDrag() {
        guide?.completeDrag()
        pending = false
        if (WhaleCompanion.text == message) WhaleCompanion.dismissBubble(WhaleCompanion.revision)
    }

    fun shouldRemind(): Boolean = guide?.shouldRemind(Random.nextInt(5)) == true
}
