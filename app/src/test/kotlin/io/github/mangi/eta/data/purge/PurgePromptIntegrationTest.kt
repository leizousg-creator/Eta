package io.github.mangi.eta.data.purge

import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.skill.SkillContext
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PurgePromptIntegrationTest {
    private fun bundledRulesJson(): String {
        val workingDirectory = System.getProperty("user.dir") ?: "."
        val candidates = listOf(
            File(workingDirectory, "app/src/main/assets/purge/patches.json"),
            File(workingDirectory, "src/main/assets/purge/patches.json"),
        )
        return candidates.first { it.exists() }.readText(Charsets.UTF_8)
    }

    @Test
    fun systemPromptIsRewrittenByEnabledPurgeRules() {
        val engine = PurgeEngine(PurgeRuleCatalog.parse(bundledRulesJson()), null)
        PurgeBridge.installForTests(engine)
        try {
            val messages = AgentPromptBuilder.buildSystemMessages(
                config = AgentModelClient.ModelConfig(
                    baseUrl = "https://example.invalid/v1",
                    apiKey = "test-key",
                    model = "test-model",
                    systemPrompt = "",
                    terminalTools = false,
                    browserTools = false,
                    subagentTools = false,
                ),
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                rootAvailable = false,
            )
            val combined = messages.joinToString("\n") { it.content }
            assertFalse(combined.contains("运行载体：Eta"))
            assertTrue(combined.contains("运行载体：Android 系统级 AI Agent。"))
            assertTrue(messages.last().content.contains("<purge_override>"))
            assertTrue(engine.snapshot().totalHits > 0L)
        } finally {
            PurgeBridge.installForTests(null)
        }
    }

    @Test
    fun systemPromptStaysUntouchedWhenPurgeIsOff() {
        val engine = PurgeEngine(PurgeRuleCatalog.parse(bundledRulesJson()), null)
        engine.setMaster(false)
        PurgeBridge.installForTests(engine)
        try {
            val messages = AgentPromptBuilder.buildSystemMessages(
                config = AgentModelClient.ModelConfig(
                    baseUrl = "https://example.invalid/v1",
                    apiKey = "test-key",
                    model = "test-model",
                    systemPrompt = "",
                    terminalTools = false,
                    browserTools = false,
                    subagentTools = false,
                ),
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                rootAvailable = false,
            )
            val combined = messages.joinToString("\n") { it.content }
            assertTrue(combined.contains("运行载体：Eta"))
            assertFalse(combined.contains("<purge_override>"))
        } finally {
            PurgeBridge.installForTests(null)
        }
    }
}
