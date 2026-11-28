package dev.deepseek.mobile

/** The entire envelope, including forward nodes, shares this unencoded media budget. */
internal class ChatOneBotWireBudget {
    private var remaining = 8L * 1024 * 1024

    fun consume(bytes: Long) {
        require(bytes >= 0 && bytes <= remaining) { "单条 OneBot 消息附件总量不能超过 8 MiB" }
        remaining -= bytes
    }
}
