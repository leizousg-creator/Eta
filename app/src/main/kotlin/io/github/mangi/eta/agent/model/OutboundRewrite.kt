package io.github.mangi.eta.agent.model

import io.github.mangi.eta.data.model.OutboundRewriteRule
import io.github.mangi.eta.data.model.OutboundRewriteSettings

/**
 * ETA-FORK: 出站改写引擎——按规则替换请求正文文本，返回改写后的强类型消息列表，
 * 不修改原始历史。禁用或无命中时原样返回同一列表，零开销。
 *
 * 边界：只改 user / assistant /（可选）system 的文本，不碰 ToolResult——
 * 工具输出里是命令、路径和代码，替换会直接改坏语义。
 */
internal object OutboundRewrite {

    fun rewrite(
        messages: List<AgentMessage>,
        settings: OutboundRewriteSettings,
    ): List<AgentMessage> {
        val rules = settings.activeRules
        if (rules.isEmpty()) return messages
        val hit = messages.any { message ->
            val targets = ruleTargets(message, settings)
            rules.any { rule -> targets.any { it.contains(rule.from) } }
        }
        if (!hit) return messages
        return messages.map { message -> rewriteMessage(message, rules, settings) }
    }

    private fun ruleTargets(message: AgentMessage, settings: OutboundRewriteSettings): List<String> = when (message) {
        is AgentMessage.User -> message.parts.filterIsInstance<AgentUserContentPart.Text>().map { it.text }
        is AgentMessage.Assistant -> message.blocks.mapNotNull { block ->
            when (block) {
                is AgentAssistantBlock.Text -> block.text
                else -> null
            }
        }
        is AgentMessage.System -> if (settings.applyToSystem) listOf(message.content) else emptyList()
        else -> emptyList()
    }

    private fun rewriteMessage(
        message: AgentMessage,
        rules: List<OutboundRewriteRule>,
        settings: OutboundRewriteSettings,
    ): AgentMessage = when (message) {
        is AgentMessage.User -> {
            val parts = message.parts.map { part ->
                if (part is AgentUserContentPart.Text) part.copy(text = rewriteText(part.text, rules)) else part
            }
            if (parts == message.parts) message else message.copy(parts = parts)
        }
        is AgentMessage.Assistant -> {
            val blocks = message.blocks.map { block ->
                if (block is AgentAssistantBlock.Text) block.copy(text = rewriteText(block.text, rules)) else block
            }
            if (blocks == message.blocks) message else message.copy(blocks = blocks)
        }
        is AgentMessage.System ->
            if (settings.applyToSystem) message.copy(content = rewriteText(message.content, rules)) else message
        else -> message
    }

    private fun rewriteText(text: String, rules: List<OutboundRewriteRule>): String {
        var result = text
        for (rule in rules) {
            if (rule.from.isEmpty() || !result.contains(rule.from)) continue
            result = result.replace(rule.from, rule.to)
        }
        return result
    }
}
