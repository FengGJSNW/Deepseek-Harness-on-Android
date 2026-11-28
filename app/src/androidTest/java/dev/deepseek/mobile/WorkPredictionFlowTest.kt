package dev.deepseek.mobile

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkPredictionFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun threeRoundsShowGrayPredictionWhichCanBeAdoptedEditedOrSentDirectly() {
        ui.waitUntil(40000) { AssistantState.ready }
        val context = checkNotNull(MainActivity.current)
        val prediction = "换成秋天的配色。"
        val server = RoleChatTestModel { _, _ ->
            chatJson(
                "choices" to
                    org.json
                        .JSONArray()
                        .put(
                            chatJson(
                                "message" to
                                    chatJson(
                                        "role" to "assistant",
                                        "content" to
                                            chatJson("speaker" to "user", "message" to prediction)
                                                .toString(),
                                    ),
                                "finish_reason" to "stop",
                            ),
                        ),
            )
        }
        val keys = KeyStore(context)
        val connection = keys.save("prediction-fixture", "预测验收", address = server.address)
        val previousPolicy = AssistantState.policy
        val previousEnabled = SettingsPreferences.predictions
        val conversation = Conversation()
        var sent = ""
        val active = androidx.compose.runtime.mutableStateOf(true)
        try {
            ui.runOnUiThread {
                SettingsPreferences.enablePredictions(true)
                AssistantState.policy = ModelConnections(context).load(keys.list())
                conversation.model = ApiModels.FLASH
                conversation.modelConnection = connection
                repeat(2) {
                    conversation.messages.addAll(
                        listOf(ChatEntry("user", "讨论工作$it"), ChatEntry("assistant", "已说明$it")),
                    )
                }
                context.setContent {
                    MaterialTheme {
                        FontEnvironment {
                            GlassWindowContent {
                                ConversationLayout(
                                    modifier = Modifier.fillMaxSize(),
                                    companionInset = ShelfClearance,
                                    composer = {
                                        Composer(conversation, active = active.value) {
                                            sent = conversation.draft
                                        }
                                    },
                                    companion = {
                                        androidx.compose.runtime.CompositionLocalProvider(
                                            androidx.compose.ui.platform
                                                .LocalInspectionMode provides true,
                                        ) {
                                            WhaleDock(allowBubble = false, wanderEnabled = false)
                                        }
                                    },
                                    header = {},
                                    content = {},
                                )
                            }
                        }
                    }
                }
            }
            Thread.sleep(1000)
            assertTrue(server.requests.isEmpty())
            ui.onNodeWithTag("adopt-prediction").assertDoesNotExist()
            ui.runOnUiThread {
                conversation.messages.addAll(
                    listOf(ChatEntry("user", "第三轮"), ChatEntry("assistant", "第三轮完成")),
                )
                active.value = false
            }
            Thread.sleep(1000)
            assertTrue("Hidden Work must not request a prediction", server.requests.isEmpty())
            ui.runOnUiThread { active.value = true }
            ui.waitUntil(15000) {
                ui.onAllNodesWithTag("adopt-prediction").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(
                "",
                ui.onNodeWithTag("message-input")
                    .fetchSemanticsNode()
                    .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText]
                    .text,
            )
            ui.onNodeWithText(prediction).assertExists()
            val prompt = server.requests.single()
            assertTrue(prompt.getJSONObject(0).getString("content").contains("不是会话中的 Agent"))
            val data = org.json.JSONObject(prompt.getJSONObject(1).getString("content"))
            assertEquals("user", data.getString("target_speaker"))
            assertTrue(data.getJSONArray("user_style_examples").length() > 0)
            assertFalse(server.requests.single().toString().contains("loopback-test-key"))
            ui.waitForIdle()
            val pill = ui.onNodeWithTag("adopt-prediction").fetchSemanticsNode().boundsInWindow
            val pet = ui.onNodeWithTag("pet-body").fetchSemanticsNode().boundsInWindow
            val lip = with(ui.density) { UiTuning.PetLipOverlap.toPx() }
            assertEquals(
                "Whale feet must rest on the prediction pill",
                pill.top + lip,
                pet.bottom,
                3f,
            )
            TestSnapshots.capture(ui, "0901-work-prediction")
            ui.onNodeWithTag("adopt-prediction").performClick()
            ui.onNodeWithTag("message-input").assertTextEquals(prediction)
            ui.onNodeWithTag("message-input").performTextReplacement("我想先修改一下")
            ui.onNodeWithTag("composer-send").performClick()
            assertEquals("我想先修改一下", sent)
            ui.runOnUiThread { conversation.draft = "" }
            ui.waitUntil(5000) {
                ui.onAllNodesWithTag("adopt-prediction").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithTag("composer-send").performClick()
            assertEquals(prediction, sent)
            ui.runOnUiThread {
                SettingsPreferences.enablePredictions(false)
                conversation.draft = ""
            }
            ui.onNodeWithTag("adopt-prediction").assertDoesNotExist()
            ui.onNodeWithTag("composer-send").assertIsNotEnabled()
        } finally {
            ui.runOnUiThread {
                SettingsPreferences.enablePredictions(previousEnabled)
                AssistantState.policy = previousPolicy
            }
            keys.delete(connection)
            server.close()
        }
    }
}
