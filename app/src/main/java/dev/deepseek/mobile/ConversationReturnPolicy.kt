package dev.deepseek.mobile

/** Hysteresis in dp: small nudges and composer/pill height changes must not toggle the action. */
internal fun showConversationReturn(
    remaining: Float,
    viewport: Float,
    alreadyShown: Boolean,
    travel: Float,
): Boolean {
    if (!alreadyShown && travel < maxOf(160f, viewport * .28f)) return false
    val reveal = maxOf(280f, viewport * .55f)
    val hide = maxOf(100f, viewport * .18f)
    return remaining > if (alreadyShown) hide else reveal
}
