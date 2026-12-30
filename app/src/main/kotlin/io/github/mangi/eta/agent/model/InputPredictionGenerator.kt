package io.github.mangi.eta.agent.model

import android.content.res.AssetManager
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.completeToolFreeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal class InputPredictionGenerator(
    assets: AssetManager,
    private val providerFor: (AgentModelClient.ModelConfig) -> AgentProviderClient = ProviderClientFactory::getClient,
) {
    private val prompt by lazy {
        assets.open("prompt_suggestion.txt").bufferedReader().use { it.readText() }
    }

    suspend fun generate(
        config: AgentModelClient.ModelConfig,
        history: List<AgentModelClient.ConversationMessage>,
        assistantReply: String,
        userMessages: Map<String, String>,
    ): String? = withContext(Dispatchers.IO) {
        val window = config.knownContextWindow
        val requestConfig: AgentModelClient.ModelConfig
        val inputBudget: Int
        if (window == null) {
            requestConfig = config
            inputBudget = UNKNOWN_WINDOW_INPUT_TOKENS
        } else {
            // 思考和正文共用输出额度，目录中的输出上限可能与整个窗口一样大。
            val reasoning = config.effectiveReasoningEffort.enablesReasoning
            val limit = minOf(window / 2, config.knownMaxOutputTokens ?: window)
            val outputTokens = if (reasoning) limit else minOf(limit, MAX_ANSWER_TOKENS)
            inputBudget = (window * CONTEXT_USAGE_RATIO).toInt() - outputTokens
            val capabilities = config.reasoningCapabilities
            val requestCapabilities = if (reasoning && capabilities != null) {
                // 部分协议还会单独发送思考预算，须在协议收紧输出后给正文留出空间。
                val output = ProtocolCompat.clampMaxTokensToContext(outputTokens, window, inputBudget)
                val budget = output - minOf(MAX_ANSWER_TOKENS, output / 2)
                capabilities.copy(maxBudgetTokens = minOf(capabilities.maxBudgetTokens ?: budget, budget))
            } else capabilities
            requestConfig = config.copy(maxOutputTokens = outputTokens, reasoningCapabilities = requestCapabilities)
        }
        val messages = buildMessages(history, assistantReply, userMessages, inputBudget) ?: return@withContext null
        val raw = providerFor(requestConfig).completeToolFreeText(
            ProviderRequest(requestConfig, messages, purpose = ProviderRequestPurpose.INPUT_PREDICTION),
            timeoutMs = 15_000L,
        )
        raw?.let(::decodeSuggestion)
    }

    private fun buildMessages(
        history: List<AgentModelClient.ConversationMessage>,
        assistantReply: String,
        userMessages: Map<String, String>,
        inputBudget: Int,
    ): List<AgentMessage>? {
        var tokens = 0
        // 记录每轮起点和此前的用量，超窗时只移除完整的前缀。
        val turnStarts = mutableListOf(0 to 0)
        val messages = buildList<AgentMessage> {
            var afterReply = false
            for (item in history) {
                when (item.role) {
                    "user" -> {
                        // 有消息 ID 时只取气泡原文，避免传入展开后的技能或内部指令。
                        val text = if (item.messageId.isBlank()) {
                            AgentConversationCodec.extractPlainText(item)
                                .removeSuffix(AgentConversationCodec.IMAGE_OMITTED_TEXT)
                        } else {
                            userMessages[item.messageId] ?: continue
                        }
                        val request = AgentComposerMessageCodec.parse(text).request
                        if (request.isBlank()) continue
                        // 工具调用前的正文和运行中的补充输入都属于当前轮。
                        if (afterReply && "-supplement-" !in item.messageId) turnStarts += size to tokens
                        add(AgentMessage.userText(request))
                        tokens += estimateTokens(request)
                        afterReply = false
                    }
                    "assistant" -> {
                        val text = AgentConversationCodec.extractPlainText(item)
                        if (text.isBlank()) continue
                        add(AgentMessage.assistant(text))
                        tokens += estimateTokens(text)
                        if (item.contextSummary) turnStarts += size to tokens
                        afterReply = !item.contextSummary && item.toolCallsJson.isBlank()
                    }
                }
            }
            // 轮末压缩可能只留下摘要，仍需保留刚刚展示的完整回复。
            if ((lastOrNull() as? AgentMessage.Assistant)?.textContent?.trim() != assistantReply.trim()) {
                add(AgentMessage.assistant(assistantReply))
                tokens += estimateTokens(assistantReply)
            }
            add(AgentMessage.userText(prompt))
            tokens += estimateTokens(prompt)
        }
        val start = turnStarts.firstOrNull { (index, skipped) ->
            index < messages.lastIndex && tokens - skipped <= inputBudget
        }?.first ?: return null
        return messages.subList(start, messages.size)
    }

    @Serializable
    private data class Prediction(val suggestion: String?)

    private companion object {
        const val CONTEXT_USAGE_RATIO = 0.85
        const val UNKNOWN_WINDOW_INPUT_TOKENS = 2_048
        const val MAX_ANSWER_TOKENS = 1_024

        // 每条消息给角色标记留出余量，中文和表情按英文字符比例估算会低估用量。
        fun estimateTokens(text: String): Int {
            var ascii = 0
            var other = 0
            for (char in text) {
                when {
                    char.code < 128 -> ascii++
                    char.isHighSurrogate() -> other += 2
                    else -> other++
                }
            }
            return 4 + (ascii + 2) / 3 + other
        }

        fun decodeSuggestion(raw: String): String? {
            val text = try {
                Json.decodeFromString<Prediction>(raw).suggestion ?: return null
            } catch (_: SerializationException) {
                return null
            }
            if (text.isBlank() || text.codePointCount(0, text.length) > 240 ||
                text.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }
            ) return null
            return text.trim()
        }
    }
}
