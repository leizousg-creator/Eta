package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopGuardTest {
    private fun obs(
        name: String,
        args: String,
        ok: Boolean,
        timedOut: Boolean = false,
    ): AgentLoopGuard.ToolObservation = AgentLoopGuard.ToolObservation(
        toolName = name,
        argsSignature = args,
        ok = ok,
        timedOut = timedOut,
    )

    @Test
    fun softReminderTriggersOnceAtFailureStreakAndRoundThreshold() {
        val guard = AgentLoopGuard(
            AgentLoopGuard.Config(
                softReminderRound = 8,
                softConsecutiveFailures = 2,
                hardConsecutiveFailures = 3,
                hardConsecutiveTimeouts = 2,
                hardRepeatedFailureSignature = 5,
            ),
        )
        assertTrue(guard.onToolBatchCompleted(1, listOf(obs("read_file", """{"path":"a"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        assertTrue(guard.onToolBatchCompleted(2, listOf(obs("terminal", """{"cmd":"1"}""", false))) is AgentLoopGuard.GuardDecision.Continue)
        val failSoft = guard.onToolBatchCompleted(3, listOf(obs("terminal", """{"cmd":"2"}""", false)))
        assertTrue(failSoft is AgentLoopGuard.GuardDecision.SoftRemind)
        assertEquals(
            AgentLoopGuard.REASON_SOFT_CONSECUTIVE_FAILURES,
            (failSoft as AgentLoopGuard.GuardDecision.SoftRemind).reasonCode,
        )

        // 中间成功清零连续失败计数
        assertTrue(guard.onToolBatchCompleted(4, listOf(obs("read_file", """{"path":"b"}""", true))) is AgentLoopGuard.GuardDecision.Continue)

        val roundSoft = guard.onToolBatchCompleted(8, listOf(obs("read_file", """{"path":"c"}""", true)))
        assertTrue(roundSoft is AgentLoopGuard.GuardDecision.SoftRemind)
        assertEquals(
            AgentLoopGuard.REASON_SOFT_MAX_ROUNDS,
            (roundSoft as AgentLoopGuard.GuardDecision.SoftRemind).reasonCode,
        )
    }

    @Test
    fun hardStopTriggersForFailuresTimeoutsAndRepeatedSignatureOnly() {
        // 连续失败 3 次
        val failGuard = AgentLoopGuard(AgentLoopGuard.Config(hardRepeatedFailureSignature = 10))
        failGuard.onToolBatchCompleted(1, listOf(obs("terminal", """{"command":"a"}""", false)))
        failGuard.onToolBatchCompleted(2, listOf(obs("terminal", """{"command":"b"}""", false)))
        val failStop = failGuard.onToolBatchCompleted(3, listOf(obs("terminal", """{"command":"c"}""", false))) as AgentLoopGuard.GuardDecision.HardStop
        assertEquals(AgentLoopGuard.REASON_CONSECUTIVE_FAILURES, failStop.reasonCode)
        assertTrue(failStop.userSummary.contains("已自动暂停"))
        assertTrue(failStop.userSummary.contains("继续"))

        // 连续超时 2 次
        val timeoutGuard = AgentLoopGuard(AgentLoopGuard.Config(hardRepeatedFailureSignature = 10))
        timeoutGuard.onToolBatchCompleted(1, listOf(obs("read_file", """{"path":"a"}""", false, timedOut = true)))
        val timeoutStop = timeoutGuard.onToolBatchCompleted(2, listOf(obs("read_file", """{"path":"b"}""", false, true))) as AgentLoopGuard.GuardDecision.HardStop
        assertEquals(AgentLoopGuard.REASON_CONSECUTIVE_TIMEOUTS, timeoutStop.reasonCode)

        // 同一失败签名重复 2 次（忽略 description 差异）
        val repeatGuard = AgentLoopGuard()
        val sig1 = AgentLoopGuard.observeToolOutcome(
            AgentModelClient.ToolCall("1", "terminal", """{"command":"ls /bad","description":"尝试1"}"""),
            AgentModelClient.ToolResult("""{"ok":false,"exit_code":2}"""),
        )
        val sig2 = AgentLoopGuard.observeToolOutcome(
            AgentModelClient.ToolCall("2", "terminal", """{"command":"ls /bad","description":"尝试2"}"""),
            AgentModelClient.ToolResult("""{"ok":false,"exit_code":2}"""),
        )
        repeatGuard.onToolBatchCompleted(1, listOf(sig1))
        val repeatStop = repeatGuard.onToolBatchCompleted(2, listOf(sig2)) as AgentLoopGuard.GuardDecision.HardStop
        assertEquals(AgentLoopGuard.REASON_REPEATED_FAILURE, repeatStop.reasonCode)

        // 轮次本身永不硬停：到达任意轮次只软提醒一次，后续继续执行不中断。
        val roundGuard = AgentLoopGuard(AgentLoopGuard.Config(softReminderRound = 5))
        assertTrue(roundGuard.onToolBatchCompleted(4, listOf(obs("read_file", """{"path":"ok"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        val softAtLimit = roundGuard.onToolBatchCompleted(5, listOf(obs("read_file", """{"path":"ok"}""", true)))
        assertTrue(softAtLimit is AgentLoopGuard.GuardDecision.SoftRemind)
        assertEquals(AgentLoopGuard.REASON_SOFT_MAX_ROUNDS, (softAtLimit as AgentLoopGuard.GuardDecision.SoftRemind).reasonCode)
        assertTrue(softAtLimit.reminderText.contains("无需停止"))
        assertTrue(roundGuard.onToolBatchCompleted(6, listOf(obs("read_file", """{"path":"ok"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        assertTrue(roundGuard.onToolBatchCompleted(18, listOf(obs("read_file", """{"path":"ok"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        val softAgain = roundGuard.onToolBatchCompleted(20, listOf(obs("read_file", """{"path":"ok"}""", true)))
        assertTrue(softAgain is AgentLoopGuard.GuardDecision.SoftRemind)

        // 纯 update_task_list 轮次不消耗有效轮次计数
        val taskGuard = AgentLoopGuard(AgentLoopGuard.Config(softReminderRound = 3))
        assertTrue(taskGuard.onToolBatchCompleted(1, listOf(obs("update_task_list", """{"v":1}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        assertTrue(taskGuard.onToolBatchCompleted(2, listOf(obs("terminal", """{"cmd":"1"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        assertTrue(taskGuard.onToolBatchCompleted(3, listOf(obs("update_task_list", """{"v":2}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        assertTrue(taskGuard.onToolBatchCompleted(4, listOf(obs("terminal", """{"cmd":"2"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        val softAfterSkip = taskGuard.onToolBatchCompleted(5, listOf(obs("terminal", """{"cmd":"3"}""", true))) as AgentLoopGuard.GuardDecision.SoftRemind
        assertEquals(AgentLoopGuard.REASON_SOFT_MAX_ROUNDS, softAfterSkip.reasonCode)
        assertTrue(taskGuard.onToolBatchCompleted(6, listOf(obs("terminal", """{"cmd":"4"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
        assertTrue(taskGuard.onToolBatchCompleted(9, listOf(obs("terminal", """{"cmd":"5"}""", true))) is AgentLoopGuard.GuardDecision.Continue)
    }

    @Test
    fun observeToolOutcomeReadsOkTimeoutAndSummary() {
        val timedOut = AgentLoopGuard.observeToolOutcome(
            AgentModelClient.ToolCall("1", "terminal", """{"command":"sleep 99"}"""),
            AgentModelClient.ToolResult("""{"ok":false,"code":"TIMEOUT","message":"命令超时"}"""),
        )
        assertFalse(timedOut.ok)
        assertTrue(timedOut.timedOut)
        assertEquals("TIMEOUT", timedOut.errorCode)
        assertEquals("命令超时", timedOut.errorSummary)

        val exitFailure = AgentLoopGuard.observeToolOutcome(
            AgentModelClient.ToolCall("2", "terminal", """{"command":"false"}"""),
            AgentModelClient.ToolResult("""{"ok":false,"exit_code":1,"stderr":"boom"}"""),
        )
        assertFalse(exitFailure.ok)
        assertFalse(exitFailure.timedOut)
        assertTrue(exitFailure.errorSummary!!.contains("boom"))

        val plainText = AgentLoopGuard.observeToolOutcome(
            AgentModelClient.ToolCall("3", "read_file", """{"path":"a"}"""),
            AgentModelClient.ToolResult("纯文本结果"),
        )
        assertTrue(plainText.ok)
        assertEquals("""{"path":a}""", plainText.argsSignature)
    }

    @Test
    fun agentLoopHardStopStopsRepeatedFailuresWithoutForgingToolCalls() {
        var rounds = 0
        val provider = object : AgentProviderClient {
            override val id = "failing-terminal"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                rounds += 1
                return ProviderResponse(
                    assistantMessage = AgentMessage.assistant(
                        toolCalls = listOf(
                            AgentModelClient.ToolCall("tc-$rounds", "terminal", """{"command":"bad-$rounds"}"""),
                        ),
                        stopReason = AssistantStopReason.TOOL_USE,
                        rawStopReason = "tool_calls",
                    ),
                )
            }
        }
        val response = AgentModelClient.complete(
            modelConfig(),
            "排查一下",
            AgentModelClient.ToolExecutor {
                AgentModelClient.ToolResult("""{"ok":false,"code":"EXEC_FAILED","message":"命令执行失败"}""")
            },
            provider = provider,
        )
        assertEquals(3, rounds)
        assertTrue(response.content.contains("已自动暂停"))
        val assistantMessages = response.transcript
            .mapNotNull { AgentConversationCodec.toAgentMessage(it) }
            .filterIsInstance<AgentMessage.Assistant>()
        // 熔断摘要写为纯文本 assistant，不伪造 tool_call；前面只有模型真实发出的工具调用。
        val guardSummary = assistantMessages.last()
        assertTrue(guardSummary.textContent.contains("已自动暂停"))
        assertTrue(guardSummary.toolCalls.isEmpty())
        val toolCallsInTranscript = assistantMessages.flatMap { it.toolCalls }
        assertEquals(3, toolCallsInTranscript.size)
    }

    private fun modelConfig(): AgentModelClient.ModelConfig =
        AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "test-model",
            contextWindow = 128_000,
            systemPrompt = "",
            browserTools = false,
        )
}
