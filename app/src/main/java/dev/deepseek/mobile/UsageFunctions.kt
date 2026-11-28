package dev.deepseek.mobile

/** Normalize display labels without rewriting historical measurements. */
internal fun usageFunctionName(kind: String): String =
    when (kind) {
        "语音合成",
        "声音生成" -> "语音生成"
        "语音转写",
        "语音识别" -> "语音理解"
        "消息预测",
        "消息补全" -> "预测消息"
        else -> kind
    }
