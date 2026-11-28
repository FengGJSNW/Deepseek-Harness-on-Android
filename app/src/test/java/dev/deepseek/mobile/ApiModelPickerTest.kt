package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApiModelPickerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun enableModels() {
        AssistantState.credentials.clear()
        AssistantState.credentials.addAll(
            ApiProvider.entries.map { CredentialInfo(it.id, it.title, "••••••••", true, it) },
        )
        ExperienceSettings.hiddenModels = emptySet()
        AssistantState.policy =
            ConnectionPolicy(
                AssistantState.credentials.flatMap {
                    connectedModels(it, org.json.JSONObject(), emptySet())
                },
            )
    }

    @After
    fun reset() {
        AssistantState.policy = ConnectionPolicy()
        AssistantState.credentials.clear()
        ExperienceSettings.hiddenModels = emptySet()
    }

    @Test
    fun modelStrengthHasNoContextOverride() {
        val c =
            Conversation().apply {
                model = "gpt-6.2-astra"
                modelConnection = "openai"
            }
        ui.setContent {
            MaterialTheme { Box(Modifier.width(320.dp)) { ReasoningCard(c, Modifier) } }
        }
        ui.onNodeWithTag("reasoning-slider").assertExists()
        ui.onNodeWithContentDescription("上下文限制").assertDoesNotExist()
        ui.onNodeWithTag("context-slider").assertDoesNotExist()
    }

    @Test
    fun listShowsSixRowsAndScrollsToOtherProviders() {
        val conversation = Conversation()
        AssistantState.policy =
            ConnectionPolicy(
                AssistantState.credentials.flatMap {
                    connectedModels(it, org.json.JSONObject(), setOf(ApiModels.PRO))
                },
            )
        ui.setContent {
            MaterialTheme { Box(Modifier.width(320.dp)) { ReasoningCard(conversation, Modifier) } }
        }
        ui.onNodeWithContentDescription("选择模型").performClick()
        val list = ui.onNodeWithTag("model-list")
        val density = ui.activity.resources.displayMetrics.density
        assertEquals(240f, list.fetchSemanticsNode().boundsInRoot.height / density, 1f)
        ui.onNodeWithText("DeepSeek Pro").assertDoesNotExist()
        ui.onNodeWithText("Grok 4.7").assertIsNotDisplayed()
        list.performScrollToNode(hasText("Grok 4.7"))
        ui.onNodeWithText("Grok 4.7").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals("grok-4.7", conversation.model) }
    }

    @Test
    fun lightningAndEffortSelectTheCurrentOpenAiOptions() {
        val conversation = Conversation().apply { model = "gpt-6.2-sol" }
        ui.setContent {
            MaterialTheme { Box(Modifier.width(320.dp)) { ReasoningCard(conversation, Modifier) } }
        }
        ui.onNodeWithTag("model-speed").performClick()
        ui.runOnIdle { assertEquals(ApiSpeed.FAST.id, conversation.speed) }
        ui.onNodeWithTag("model-speed").performClick()
        ui.onNodeWithTag("model-list").assertDoesNotExist()
        ui.onNodeWithTag("reasoning-slider").performSemanticsAction(SemanticsActions.SetProgress) {
            it(1f)
        }
        ui.onNodeWithTag("effort-title").assertTextEquals("Medium")
        ui.runOnIdle {
            assertEquals(ApiSpeed.ULTRAFAST.id, conversation.speed)
            assertEquals("medium", conversation.effort)
        }
    }

    @Test
    fun modelDetailsDescribeNativeCapabilities() {
        ui.setContent { MaterialTheme { CredentialSettings {} } }
        ui.onNode(hasText("DeepSeek") and hasText(LLM_TAG)).performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("DeepSeek Pro"))
        ui.onNodeWithText("DeepSeek Pro").performClick()
        ui.onNodeWithText("允许作为子 Agent").assertDoesNotExist()
        ui.onNodeWithText("在聊天模型列表中显示").assertDoesNotExist()
        ui.onNodeWithContentDescription("图片输入").performScrollTo().assertIsNotEnabled()
    }
}
