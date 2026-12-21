package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONObject

/**
 * 单次 Agent run 的循环守卫。
 *
 * - 软提醒：每隔 [Config.softReminderRound] 轮把极短提示追加到近端 tool_result 尾部，
 *   不写入持久 transcript，也不中断执行（轮次本身没有硬上限，由模型自然结束、取消或错误终止）；
 * - 硬熔断：只有真正的死循环——连续失败、连续超时、重复相同失败调用——才优雅暂停，
 *   立即结束本轮并请用户拍板下一步（继续 / 只汇总 / 停止）。
 */
internal class AgentLoopGuard(
    val config: Config = Config(),
) {
    data class Config(
        /** 每隔多少有效工具轮次在请求尾部提醒一次模型收敛；<=0 表示不按轮次提醒。 */
        val softReminderRound: Int = 18,
        val softConsecutiveFailures: Int = 2,
        val hardConsecutiveFailures: Int = 3,
        val hardConsecutiveTimeouts: Int = 2,
        val hardRepeatedFailureSignature: Int = 2,
    )

    data class ToolObservation(
        val toolName: String,
        val argsSignature: String,
        val ok: Boolean,
        val timedOut: Boolean,
        val errorCode: String? = null,
        val errorSummary: String? = null,
    )

    sealed interface GuardDecision {
        data object Continue : GuardDecision

        data class SoftRemind(
            val reasonCode: String,
            val reminderText: String,
        ) : GuardDecision

        data class HardStop(
            val reasonCode: String,
            val userSummary: String,
        ) : GuardDecision
    }

    private var consecutiveFailedRounds = 0
    private var consecutiveTimeoutRounds = 0
    private var nonWorkRounds = 0
    private var softFailureRemindedForStreak = false
    private val repeatedFailureCounts = mutableMapOf<String, Int>()

    fun onToolBatchCompleted(
        round: Int,
        observations: List<ToolObservation>,
    ): GuardDecision {
        if (observations.isEmpty()) return GuardDecision.Continue
        // 纯进度同步调用（如 update_task_list）不消耗有效工作轮次，也不干扰失败/超时计数。
        if (observations.all { it.toolName in NON_WORK_TOOLS }) {
            nonWorkRounds += 1
            return GuardDecision.Continue
        }
        val effectiveRound = (round - nonWorkRounds).coerceAtLeast(1)

        val anySucceeded = observations.any { it.ok }
        val allFailed = observations.all { !it.ok }
        val anyTimedOut = observations.any { it.timedOut }

        var triggeredRepeatObs: ToolObservation? = null
        // 同一轮内多个重复调用只计 1 次，避免单次瞬态抖动误判为跨轮死循环。
        val failedKeysThisRound = linkedSetOf<String>()
        observations.forEach { obs ->
            val signatureKey = "${obs.toolName}|${obs.argsSignature}"
            if (obs.ok) {
                repeatedFailureCounts.remove(signatureKey)
            } else if (failedKeysThisRound.add(signatureKey)) {
                val count = (repeatedFailureCounts[signatureKey] ?: 0) + 1
                repeatedFailureCounts[signatureKey] = count
                if (count >= config.hardRepeatedFailureSignature && triggeredRepeatObs == null) {
                    triggeredRepeatObs = obs
                }
            }
        }

        if (allFailed) {
            consecutiveFailedRounds += 1
        } else if (anySucceeded) {
            consecutiveFailedRounds = 0
            softFailureRemindedForStreak = false
        }

        if (anyTimedOut) {
            consecutiveTimeoutRounds += 1
        } else if (anySucceeded) {
            consecutiveTimeoutRounds = 0
        }

        val lastFailure = observations.lastOrNull { !it.ok }

        // 硬熔断优先级高于软提醒。
        if (consecutiveTimeoutRounds >= config.hardConsecutiveTimeouts) {
            return hardStop(
                reasonCode = REASON_CONSECUTIVE_TIMEOUTS,
                round = round,
                headline = "工具已连续 $consecutiveTimeoutRounds 轮超时",
                lastFailure = lastFailure,
            )
        }
        if (consecutiveFailedRounds >= config.hardConsecutiveFailures) {
            return hardStop(
                reasonCode = REASON_CONSECUTIVE_FAILURES,
                round = round,
                headline = "工具已连续失败 $consecutiveFailedRounds 轮",
                lastFailure = lastFailure,
            )
        }
        triggeredRepeatObs?.let { repeated ->
            return hardStop(
                reasonCode = REASON_REPEATED_FAILURE,
                round = round,
                headline = "同一失败调用已重复 ${config.hardRepeatedFailureSignature} 次（${repeated.toolName}）",
                lastFailure = repeated,
            )
        }
        // 软刹车：同一连续失败阶段只提醒一次。
        if (consecutiveFailedRounds == config.softConsecutiveFailures && !softFailureRemindedForStreak) {
            softFailureRemindedForStreak = true
            return GuardDecision.SoftRemind(
                reasonCode = REASON_SOFT_CONSECUTIVE_FAILURES,
                reminderText = "\n\n[Runtime 提醒] 工具已连续失败 $consecutiveFailedRounds 轮。请先停下来反思根因，换用不同方法，或直接向用户确认路径/前提，不要重复失败操作。",
            )
        }
        // 轮次软提醒：每隔 softReminderRound 轮提醒一次，只提示收敛，绝不因轮次暂停或停止任务。
        val interval = config.softReminderRound
        if (interval > 0 && effectiveRound % interval == 0) {
            return GuardDecision.SoftRemind(
                reasonCode = REASON_SOFT_MAX_ROUNDS,
                reminderText = "\n\n[Runtime 提醒] 本次任务已连续执行 $effectiveRound 轮工具调用。请评估是否已有足够信息可以收敛作答；如任务尚未完成可继续执行，无需停止。",
            )
        }

        return GuardDecision.Continue
    }

    private fun hardStop(
        reasonCode: String,
        round: Int,
        headline: String,
        lastFailure: ToolObservation?,
    ): GuardDecision {
        val detail = lastFailure?.let { obs ->
            val parts = buildList {
                add("最近失败工具：`${obs.toolName}`")
                obs.errorCode?.takeIf { it.isNotBlank() }?.let { add("错误码 `$it`") }
                obs.errorSummary?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            "\n- " + parts.joinToString(" · ")
        }.orEmpty()
        val summary = "已自动暂停（第 $round 轮）：$headline。$detail\n\n" +
            "还没有继续操作，也未丢弃当前进度。\n" +
            "- 回复「继续」：沿用当前进度与上下文接着执行；\n" +
            "- 回复「汇总」：不再调用工具，只整理目前已确认的信息；\n" +
            "- 回复新条件或「停止」：按你的补充调整，或结束本次任务。"
        return GuardDecision.HardStop(
            reasonCode = reasonCode,
            userSummary = summary,
        )
    }

    companion object {
        const val REASON_CONSECUTIVE_TIMEOUTS = "CONSECUTIVE_TIMEOUTS"
        const val REASON_CONSECUTIVE_FAILURES = "CONSECUTIVE_FAILURES"
        const val REASON_REPEATED_FAILURE = "REPEATED_FAILURE"
        const val REASON_SOFT_CONSECUTIVE_FAILURES = "SOFT_CONSECUTIVE_FAILURES"
        const val REASON_SOFT_MAX_ROUNDS = "SOFT_MAX_ROUNDS"

        private val NON_WORK_TOOLS = setOf("update_task_list")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val MAX_SIGNATURE_CHARS = 256
        private const val MAX_ERROR_SUMMARY_CHARS = 120

        fun observeToolOutcome(
            call: AgentModelClient.ToolCall,
            result: AgentModelClient.ToolResult,
        ): ToolObservation {
            val json = runCatching { JSONObject(result.content) }.getOrNull()
            val ok = json?.optBoolean("ok", true) ?: true
            val code = json?.optString("code")?.trim()?.takeIf { it.isNotEmpty() }
            val exitCode = if (json != null && json.has("exit_code") && !json.isNull("exit_code")) {
                json.optInt("exit_code", 0)
            } else {
                null
            }
            val timedOut = json?.optBoolean("timed_out", false) == true ||
                code == "FILE_TIMEOUT" ||
                code == "TIMEOUT" ||
                exitCode == -2
            val rawMessage = json?.optString("message")?.trim().orEmpty()
                .ifBlank { json?.optString("stderr")?.trim().orEmpty() }
                .ifBlank { if (exitCode != null && exitCode != 0) "exit_code=$exitCode" else "" }
            val summary = rawMessage
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .take(MAX_ERROR_SUMMARY_CHARS)
                .takeIf { it.isNotEmpty() }
            return ToolObservation(
                toolName = call.name,
                argsSignature = normalizeArgsSignature(call.argumentsJson),
                ok = ok,
                timedOut = timedOut,
                errorCode = code,
                errorSummary = summary,
            )
        }

        internal fun normalizeArgsSignature(argumentsJson: String): String {
            val trimmed = argumentsJson.trim()
            if (trimmed.isEmpty()) return "{}"
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            val canonical = if (parsed != null) {
                parsed.remove("description")
                val keys = parsed.keys().asSequence().toList().sorted()
                buildString {
                    append('{')
                    keys.forEachIndexed { index, key ->
                        if (index > 0) append(',')
                        append(JSONObject.quote(key)).append(':').append(parsed.opt(key)?.toString().orEmpty())
                    }
                    append('}')
                }
            } else {
                trimmed
            }
            return canonical.replace(WHITESPACE_REGEX, " ").take(MAX_SIGNATURE_CHARS)
        }
    }
}
