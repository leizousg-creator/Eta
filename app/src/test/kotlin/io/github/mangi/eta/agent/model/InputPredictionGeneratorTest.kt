package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient.ConversationMessage
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.gemini.GeminiGenerateContentRequest
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InputPredictionGeneratorTest {
    private val assets = RuntimeEnvironment.getApplication().assets
    private val prompt = assets.open("prompt_suggestion.txt").bufferedReader().use { it.readText() }
    private val config = AgentModelClient.ModelConfig(
        baseUrl = "https://fixture.invalid/v1", apiKey = "fixture", model = "small",
        systemPrompt = "", hostedWebSearchEnabled = true,
    )
    private val requests = mutableListOf<ProviderRequest>()
    private var reply = AgentMessage.assistant("""{"suggestion":"怎么复现？"}""")
    private val generator = InputPredictionGenerator(assets) {
        object : AgentProviderClient by OpenAiChatCompletionsProvider {
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                requests += request
                return ProviderResponse(reply)
            }
        }
    }

    @Test
    fun usesOnlyConversationTextAndAppendsOriginalPromptOnce() = runBlocking {
        val files = listOf(AgentFileReference("log.txt", "/private/log.txt", AgentFileReferenceKind.File))
        val supplement = AgentFileReferencePromptCodec.format("只看最新一条", files)
        val userMessages = mapOf(
            "u" to AgentComposerMessageCodec.format("分析日志", files, listOf(AgentExplicitSkillInvocation("debug"))),
            "s" to supplement,
        )
        val history = listOf(
            ConversationMessage("system", "系统指令"),
            ConversationMessage("assistant", "已有摘要", contextSummary = true),
            ConversationMessage("user", "<explicit_skill>内部指令</explicit_skill>\n\n分析日志", messageId = "u"),
            ConversationMessage("assistant", reasoningContent = "推理", toolCallsJson = """[{"id":"c1"}]"""),
            ConversationMessage("tool", "工具结果", toolCallId = "c1"),
            ConversationMessage("user", "用户补充指令：$supplement\n\n继续执行", messageId = "s"),
            ConversationMessage("user", "内部收尾提醒", messageId = "missing"),
            ConversationMessage("user", contentJson = """[{"type":"text","text":"先别改代码"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AA=="}}]"""),
            ConversationMessage("assistant", "可能是缓存问题", reasoningContent = "分析过程"),
        )
        assertEquals("怎么复现？", generator.generate(config, history, "可能是缓存问题", userMessages))
        val request = requests.single()
        assertFalse(request.effectiveConfig.hostedWebSearchEnabled)
        assertEquals(listOf(
            AgentMessage.assistant("已有摘要"),
            AgentMessage.userText("分析日志"),
            AgentMessage.userText("只看最新一条"),
            AgentMessage.userText("先别改代码"),
            AgentMessage.assistant("可能是缓存问题"),
            AgentMessage.userText(prompt),
        ), request.messages)
    }

    @Test
    fun keepsSupplementsWithTheirOriginalQuestionWhenFittingTheModelWindow() = runBlocking {
        val log = "日志内容".repeat(2_000)
        suspend fun predict(window: Int, messageId: String): String? {
            val history = listOf(
                ConversationMessage("user", messageId = "user-run"),
                ConversationMessage("assistant", "定位到缓存问题"),
                ConversationMessage("user", messageId = messageId),
            )
            val users = mapOf("user-run" to log, messageId to "怎么修复？")
            return generator.generate(config.copy(contextWindow = window), history, "检查缓存", users)
        }
        assertNull(predict(4_096, "user-run-supplement-1"))
        assertTrue(requests.isEmpty())

        val latest = listOf(
            AgentMessage.userText("怎么修复？"),
            AgentMessage.assistant("检查缓存"),
            AgentMessage.userText(prompt),
        )
        predict(4_096, "user-next")
        assertEquals(latest, requests.single().messages)
        predict(16_384, "user-run-supplement-1")
        assertEquals(
            listOf(AgentMessage.userText(log), AgentMessage.assistant("定位到缓存问题")) + latest,
            requests.last().messages,
        )
    }

    @Test
    fun keepsTheFullReplyWhenTheSummaryDoesNotFit() = runBlocking {
        val summary = ConversationMessage("assistant", "历史摘要".repeat(2_000), contextSummary = true)
        generator.generate(config, listOf(summary), "完整回复", emptyMap())
        assertEquals(listOf(
            AgentMessage.assistant("完整回复"), AgentMessage.userText(prompt),
        ), requests.single().messages)
    }

    @Test
    fun geminiThinkingBudgetLeavesRoomForTheAnswer() = runBlocking {
        val reasoning = config.copy(
            providerType = ProviderTypes.GEMINI, model = "gemini-2.5-pro",
            contextWindow = 16_384, maxOutputTokens = 16_384, reasoningEffort = ReasoningEffort.HIGH,
            reasoningCapabilities = ModelReasoningCapabilities(
                supportedEfforts = listOf(ReasoningEffort.HIGH), supportsBudget = true, maxBudgetTokens = 32_768,
            ),
        )
        generator.generate(reasoning, listOf(ConversationMessage("user", "分析日志")), "发现异常", emptyMap())
        val request = requests.single()
        val generation = GeminiGenerateContentRequest.build(
            request.effectiveConfig, request.messages, request.effectiveTools, request.purpose,
        ).getJSONObject("generationConfig")
        val thinking = generation.getJSONObject("thinkingConfig").getInt("thinkingBudget")
        assertTrue(thinking in 1 until generation.getInt("maxOutputTokens"))
    }

    @Test
    fun onlyReturnsCompleteSingleLineSuggestions() = runBlocking {
        suspend fun predict(): String? = generator.generate(config, emptyList(), "完整回复", emptyMap())

        val completed = reply
        reply = completed.copy(refusalExplanation = "拒绝")
        assertNull(predict())
        reply = completed.copy(stopReason = AssistantStopReason.OUTPUT_LIMIT)
        assertNull(predict())
        val limit = "🙂".repeat(240)
        reply = AgentMessage.assistant("""{"suggestion":"$limit"}""")
        assertEquals(limit, predict())
        for (raw in listOf(
            """{"suggestion":null}""", """{"suggestion":" "}""", """{"suggestion":"$limit!"}""",
            """{"suggestion":"a\nb"}""", "invalid",
        )) {
            reply = AgentMessage.assistant(raw)
            assertNull(raw, predict())
        }
    }
}
