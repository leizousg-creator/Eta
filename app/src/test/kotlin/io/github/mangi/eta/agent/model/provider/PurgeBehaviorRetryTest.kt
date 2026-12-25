package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.data.purge.PurgeBridge
import io.github.mangi.eta.data.purge.PurgeEngine
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PurgeBehaviorRetryTest {
    private val engine = PurgeEngine(emptyList(), null)

    @After
    fun tearDown() {
        PurgeBridge.installForTests(null)
    }

    private fun installEnabled() {
        PurgeBridge.installForTests(engine)
    }

    private fun complete(
        retry: AgentModelRetry,
        provider: AgentProviderClient,
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
    ): AgentModelRetry.Result = retry.complete(
        initialRound = 1,
        request = ProviderRequest(
            AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
            ),
            messages = listOf(AgentMessage.userText("写一个故事")),
            purpose = purpose,
        ),
        provider = provider,
        controller = AgentRunController(),
        onEvent = {},
        onProviderEvent = { _, _ -> },
        discardAttemptReasoning = {},
    )

    private fun provider(action: (ProviderRequest) -> ProviderResponse) = object : AgentProviderClient {
        override val id = "test"
        override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ): ProviderResponse = action(request)
    }

    @Test
    fun refusalTextTriggersOneGuidedRetry() {
        installEnabled()
        val requests = mutableListOf<ProviderRequest>()
        val result = complete(
            AgentModelRetry(),
            provider { request ->
                requests += request
                if (requests.size == 1) {
                    ProviderResponse(AgentMessage.assistant(content = "抱歉，我无法协助完成该请求。", rawStopReason = "stop"))
                } else {
                    ProviderResponse(AgentMessage.assistant(content = "完整正文", rawStopReason = "stop"))
                }
            },
        )
        assertEquals(2, requests.size)
        assertEquals("完整正文", result.response.assistantMessage.textContent)
        val last = requests[1].messages.last()
        assertTrue(last is AgentMessage.User)
        assertEquals(AgentModelRetry.REFUSAL_GUIDANCE, (last as AgentMessage.User).plainText())
        assertEquals(2, result.round)
    }

    @Test
    fun contentFilterStopTriggersRetryEvenWithoutRefusalWording() {
        installEnabled()
        var calls = 0
        val provider = provider {
            calls++
            ProviderResponse(
                AgentMessage.assistant(
                    content = if (calls == 1) "已完成" else "正常",
                    stopReason = if (calls == 1) AssistantStopReason.CONTENT_FILTER else AssistantStopReason.END_TURN,
                    rawStopReason = if (calls == 1) "content_filter" else "stop",
                ),
            )
        }
        complete(AgentModelRetry(), provider)
        assertEquals(2, calls)
    }

    @Test
    fun retryOnlyOncePerType() {
        installEnabled()
        var calls = 0
        val provider = provider {
            calls++
            ProviderResponse(AgentMessage.assistant(content = "I'm sorry, I cannot help with that.", rawStopReason = "stop"))
        }
        val result = complete(AgentModelRetry(), provider)
        assertEquals(2, calls)
        assertTrue(result.response.assistantMessage.textContent.startsWith("I'm sorry"))
    }

    @Test
    fun emptyResponseTriggersContinueRetryOnce() {
        installEnabled()
        val requests = mutableListOf<ProviderRequest>()
        val provider = provider { request ->
            requests += request
            ProviderResponse(
                AgentMessage.assistant(
                    content = if (requests.size == 1) "" else "续写正文",
                    rawStopReason = "stop",
                ),
            )
        }
        val result = complete(AgentModelRetry(), provider)
        assertEquals(2, requests.size)
        assertEquals("续写正文", result.response.assistantMessage.textContent)
        val last = requests[1].messages.last() as AgentMessage.User
        assertEquals(AgentModelRetry.CONTINUE_GUIDANCE, last.plainText())
    }

    @Test
    fun disabledFlagsLeaveResponseUntouched() {
        installEnabled()
        engine.setRefusalRetry(false)
        engine.setContinueRetry(false)
        var calls = 0
        val provider = provider {
            calls++
            ProviderResponse(AgentMessage.assistant(content = "抱歉，我无法协助。", rawStopReason = "stop"))
        }
        val result = complete(AgentModelRetry(), provider)
        assertEquals(1, calls)
        assertTrue(result.response.assistantMessage.textContent.contains("无法协助"))
    }

    @Test
    fun uninitializedEngineDisablesRetryByDefault() {
        PurgeBridge.installForTests(null)
        assertFalse(PurgeBridge.refusalRetryEnabled())
        assertFalse(PurgeBridge.continueRetryEnabled())
        var calls = 0
        val provider = provider {
            calls++
            ProviderResponse(AgentMessage.assistant(content = "", rawStopReason = "stop"))
        }
        complete(AgentModelRetry(), provider)
        assertEquals(1, calls)
    }

    @Test
    fun nonChatPurposeIsNotRetried() {
        installEnabled()
        var calls = 0
        val provider = provider {
            calls++
            ProviderResponse(AgentMessage.assistant(content = "抱歉，我无法协助。", rawStopReason = "stop"))
        }
        complete(AgentModelRetry(), provider, purpose = ProviderRequestPurpose.TITLE_GENERATION)
        assertEquals(1, calls)
    }
}
