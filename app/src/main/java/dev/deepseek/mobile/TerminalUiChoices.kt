package dev.deepseek.mobile

import dev.deepseek.mobile.terminal.TerminalConnectionState
import dev.deepseek.mobile.terminal.TerminalLevel

/** One ROOT entry; the remembered execution policy survives APP/Shell round trips. */
internal fun phoneTerminalChoices(
    selectedKey: String,
    rememberedRoot: String? = null,
): List<TerminalLevel> =
    listOf(TerminalLevel.APP, TerminalLevel.SHELL, phoneRootPolicy(selectedKey, rememberedRoot))

private fun phoneRootPolicy(selectedKey: String, rememberedRoot: String?): TerminalLevel =
    when (selectedKey) {
        TerminalLevel.ROOT_GUARDED.key -> TerminalLevel.ROOT_GUARDED
        TerminalLevel.ROOT.key -> TerminalLevel.ROOT
        else ->
            if (rememberedRoot == null || rememberedRoot == TerminalLevel.ROOT.key)
                TerminalLevel.ROOT
            else TerminalLevel.ROOT_GUARDED
    }

/** No execution or authorization lives here. Save before changing the conversation's selection. */
internal class PhoneTerminalPolicy(private val preferences: android.content.SharedPreferences) {
    constructor(
        context: android.content.Context,
    ) : this(
        context.applicationContext.getSharedPreferences("phone-terminal-root-policy", 0),
    )

    fun choices(id: String, current: String): List<TerminalLevel> =
        phoneTerminalChoices(current, preferences.getString(id, null))

    fun select(id: String, current: String, requested: TerminalLevel): TerminalLevel {
        val remembered = preferences.getString(id, null)
        val root = phoneRootPolicy(current, remembered)
        val choosingRoot = requested in setOf(TerminalLevel.ROOT, TerminalLevel.ROOT_GUARDED)
        val selected =
            if (choosingRoot) {
                if (requested == TerminalLevel.ROOT_GUARDED) requested else root
            } else requested
        val preserve =
            when {
                choosingRoot -> selected.key
                current in setOf(TerminalLevel.ROOT.key, TerminalLevel.ROOT_GUARDED.key) -> root.key
                else -> remembered
            }
        // commit(false) can still update SharedPreferences' memory. Equality is not proof of
        // durability: every selection carrying a ROOT policy must confirm a successful write.
        if (preserve != null) {
            check(preferences.edit().putString(id, preserve).commit()) {
                "ROOT 策略保存失败，未切换终端，请重试"
            }
        }
        return selected
    }
}

@androidx.compose.runtime.Composable
internal fun phoneTerminalChoices(conversation: Conversation): List<TerminalLevel> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val policy = androidx.compose.runtime.remember(context) { PhoneTerminalPolicy(context) }
    return policy.choices(conversation.id, conversation.terminalLevel)
}

internal fun terminalPolicyDetail(level: TerminalLevel): String =
    if (level == TerminalLevel.ROOT_GUARDED) "历史隔离策略 · 工作区外只读" else level.detail

internal data class TerminalOptionTitle(val text: String, val status: String = "") {
    val unauthorized
        get() = status == "未授权"
}

internal fun terminalOptionTitle(
    level: TerminalLevel,
    state: TerminalConnectionState?,
): TerminalOptionTitle {
    val expectedUid =
        when (level) {
            TerminalLevel.SHELL -> 2000
            TerminalLevel.ROOT,
            TerminalLevel.ROOT_GUARDED -> 0
            else ->
                return TerminalOptionTitle(if (level == TerminalLevel.APP) "APP" else level.title)
        }
    val status =
        when {
            state?.ready == true && state.uid == expectedUid ->
                if (level == TerminalLevel.ROOT_GUARDED && !state.guardAvailable) "隔离不可用" else ""
            state?.ready == true || state?.phase == "wrong_identity" -> "未授权"
            state?.pending == true -> "连接中"
            state?.phase == "available" -> "待连接"
            state?.phase in setOf("disconnected", "failed") -> "未连接"
            else -> "未授权"
        }
    return TerminalOptionTitle(level.title, status)
}
