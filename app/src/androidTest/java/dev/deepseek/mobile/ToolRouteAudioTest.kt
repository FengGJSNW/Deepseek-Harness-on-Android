package dev.deepseek.mobile

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ToolRouteAudioTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun switchAndDragSetExecutionOrder() {
        val keys =
            listOf("a", "b", "c").map {
                CredentialInfo(it, it, "", false, ApiProvider.OPENAI, setOf(ApiCapability.IMAGE))
            }
        val op = Operation.IMAGE
        val ctx = ui.activity
        val store = ModelConnections(ctx)
        val prefs = ctx.getSharedPreferences("credentials", 0)
        val old = prefs.getString("model-policy", null)
        val refs = keys.map { it.id + "::gpt-image-2.6-flare" }
        try {
            prefs
                .edit()
                .putString("model-policy", JSONObject().put("version", 2).toString())
                .commit()
            ui.runOnUiThread {
                ui.activity.setContent {
                    var policy by remember { mutableStateOf(store.load(keys)) }
                    MaterialTheme {
                        ToolRouteList(
                            policy,
                            op,
                            { action, ref, enabled, before ->
                                store.change(keys, action, ref, op.field, enabled, before)
                                policy = store.load(keys)
                            },
                        ) {}
                    }
                }
            }
            fun switch(i: Int) = ui.onNodeWithTag("enable-" + refs[i], true)
            switch(0).performClick()
            switch(1).performClick()
            switch(2).assertIsOff()
            val handles = ui.onAllNodesWithContentDescription("拖动调整顺序", true)
            val a = handles[0].fetchSemanticsNode().boundsInRoot
            val b = handles[1].fetchSemanticsNode().boundsInRoot
            ui.onRoot().performTouchInput { swipe(b.center, Offset(a.center.x, a.top + 2), 350) }
            assertEquals(listOf(refs[1], refs[0]), store.load(keys).targets(op).map { it.ref })
            switch(1).performClick()
            assertEquals(refs[0], store.load(keys).requireTarget(op).ref)
        } finally {
            prefs.edit().putString("model-policy", old).commit()
        }
    }

    @Test
    fun audioCardPlaysSeeksAndStops() {
        val session = java.util.UUID.randomUUID().toString()
        val store = AttachmentStore(ui.activity)
        val samples = 8000 * 12
        val wav =
            ByteBuffer.allocate(44 + samples * 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put("RIFF".toByteArray())
                    putInt(36 + samples * 2)
                    put("WAVEfmt ".toByteArray())
                    putInt(16)
                    putShort(1)
                    putShort(1)
                    putInt(8000)
                    putInt(16000)
                    putShort(2)
                    putShort(16)
                    put("data".toByteArray())
                    putInt(samples * 2)
                }
                .array()
        val file = store.save(wav.inputStream(), session, "生成语音.wav", "audio/wav")
        try {
            ui.runOnUiThread {
                ui.activity.setContent { MaterialTheme { AttachmentCard(file.id) } }
            }
            ui.waitUntil(10000) {
                ui.onAllNodesWithText("0:00 / 0:12").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("播放语音").performClick()
            ui.onNodeWithContentDescription("停止播放").assertExists()
            ui.onNodeWithTag("audio-seek").performTouchInput {
                swipe(center, Offset(width * .8f, center.y), 300)
            }
            ui.waitUntil(3000) {
                ui.onAllNodesWithText("0:09 / 0:12").fetchSemanticsNodes().isNotEmpty() ||
                    ui.onAllNodesWithText("0:10 / 0:12").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("停止播放").performClick()
            ui.onNodeWithText("0:00 / 0:12").assertExists()
        } finally {
            store.discardUnpublished(file)
        }
    }
}
