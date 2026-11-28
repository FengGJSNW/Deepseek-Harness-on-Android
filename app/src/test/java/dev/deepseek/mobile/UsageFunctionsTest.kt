package dev.deepseek.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class UsageFunctionsTest {
    @Test
    fun historicalAliasesUseTheSameDisplayCategory() {
        assertEquals("语音生成", usageFunctionName("语音合成"))
        assertEquals("语音理解", usageFunctionName("语音转写"))
        assertEquals("预测消息", usageFunctionName("消息预测"))
    }

    @Test
    fun otherCapabilitiesKeepTheirDistinctNames() {
        for (kind in listOf("图片生成", "图片理解", "图片识别", "会话标题", "新能力")) assertEquals(
            kind,
            usageFunctionName(kind),
        )
    }
}
