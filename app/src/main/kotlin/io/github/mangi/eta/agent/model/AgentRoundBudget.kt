package io.github.mangi.eta.agent.model

import org.json.JSONObject

/**
 * 用户可配置的执行轮数预算：统一约束普通会话/子代理单轮上限、编排执行层单次上限与单轮最大派发次数。
 *
 * 软提醒轮次按硬上限约 65% 自动推导；连续失败/连续超时/重复失败签名等真死循环熔断始终锁定保留。
 */
internal data class AgentRoundBudget(
    val preset: Preset = Preset.STANDARD,
    val customNormalHardStop: Int = Preset.STANDARD.normalHardStop,
    val customExecutorHardStop: Int = Preset.STANDARD.executorHardStop,
    val customOrchestratorMaxCycles: Int = Preset.STANDARD.orchestratorMaxCycles,
    /** 默认只软提醒不按轮次硬停；开启后才在达到轮次上限时暂停。 */
    val hardStopEnabled: Boolean = false,
) {
    enum class Preset(
        val wireValue: String,
        val normalHardStop: Int,
        val executorHardStop: Int,
        val orchestratorMaxCycles: Int,
    ) {
        LIGHT(
            wireValue = "light",
            normalHardStop = 12,
            executorHardStop = 18,
            orchestratorMaxCycles = 4,
        ),
        STANDARD(
            wireValue = "standard",
            normalHardStop = 18,
            executorHardStop = 28,
            orchestratorMaxCycles = 6,
        ),
        HEAVY(
            wireValue = "heavy",
            normalHardStop = 35,
            executorHardStop = 50,
            orchestratorMaxCycles = 10,
        ),
        CUSTOM(
            wireValue = "custom",
            normalHardStop = 18,
            executorHardStop = 28,
            orchestratorMaxCycles = 6,
        ),
        ;

        companion object {
            fun fromWireValue(raw: String?): Preset? {
                val normalized = raw?.trim()?.lowercase().orEmpty()
                if (normalized.isEmpty()) return null
                return entries.firstOrNull { it.wireValue == normalized }
            }
        }
    }

    val effectiveNormalHardStop: Int
        get() = if (preset == Preset.CUSTOM) {
            customNormalHardStop.coerceAtLeast(MIN_NORMAL_ROUNDS)
        } else {
            preset.normalHardStop
        }

    val effectiveExecutorHardStop: Int
        get() = if (preset == Preset.CUSTOM) {
            customExecutorHardStop.coerceAtLeast(MIN_EXECUTOR_ROUNDS)
        } else {
            preset.executorHardStop
        }

    val effectiveOrchestratorMaxCycles: Int
        get() = if (preset == Preset.CUSTOM) {
            customOrchestratorMaxCycles.coerceAtLeast(MIN_ORCHESTRATOR_CYCLES)
        } else {
            preset.orchestratorMaxCycles
        }

    val effectiveNormalSoftReminder: Int
        get() = deriveSoftReminderRound(effectiveNormalHardStop)

    val effectiveExecutorSoftReminder: Int
        get() = deriveSoftReminderRound(effectiveExecutorHardStop)

    fun toNormalLoopGuardConfig(): AgentLoopGuard.Config = AgentLoopGuard.Config(
        softReminderRound = effectiveNormalSoftReminder,
        hardStopRound = if (hardStopEnabled) effectiveNormalHardStop else 0,
    )

    fun toExecutorLoopGuardConfig(): AgentLoopGuard.Config = AgentLoopGuard.Config(
        softReminderRound = effectiveExecutorSoftReminder,
        hardStopRound = if (hardStopEnabled) effectiveExecutorHardStop else 0,
    )

    /** 当前聊天主循环沿用的入口：轮次软提醒，硬上限仅显式开启时生效。 */
    fun toLoopGuardConfig(): AgentLoopGuard.Config = toNormalLoopGuardConfig()

    fun sanitized(): AgentRoundBudget = copy(
        customNormalHardStop = customNormalHardStop.coerceAtLeast(MIN_NORMAL_ROUNDS),
        customExecutorHardStop = customExecutorHardStop.coerceAtLeast(MIN_EXECUTOR_ROUNDS),
        customOrchestratorMaxCycles = customOrchestratorMaxCycles.coerceAtLeast(MIN_ORCHESTRATOR_CYCLES),
    )

    fun toJson(): String {
        val clean = sanitized()
        return JSONObject()
            .put(KEY_PRESET, clean.preset.wireValue)
            .put(KEY_NORMAL_HARD_STOP, clean.customNormalHardStop)
            .put(KEY_EXECUTOR_HARD_STOP, clean.customExecutorHardStop)
            .put(KEY_ORCHESTRATOR_MAX_CYCLES, clean.customOrchestratorMaxCycles)
            .put(KEY_HARD_STOP_ENABLED, clean.hardStopEnabled)
            .toString()
    }

    companion object {
        const val MIN_NORMAL_ROUNDS = 6
        const val MIN_EXECUTOR_ROUNDS = 8
        const val MIN_ORCHESTRATOR_CYCLES = 1

        val DEFAULT = AgentRoundBudget()

        private const val KEY_PRESET = "preset"
        private const val KEY_NORMAL_HARD_STOP = "normal_hard_stop"
        private const val KEY_EXECUTOR_HARD_STOP = "executor_hard_stop"
        private const val KEY_ORCHESTRATOR_MAX_CYCLES = "orchestrator_max_cycles"
        private const val KEY_HARD_STOP_ENABLED = "hard_stop_enabled"

        fun deriveSoftReminderRound(hardStop: Int): Int {
            val safeHardStop = hardStop.toLong()
            val upper = (safeHardStop - 2L).coerceAtLeast(3L)
            return ((safeHardStop * 65L) / 100L).coerceIn(3L, upper).toInt()
        }

        fun fromJson(raw: String?): AgentRoundBudget {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            return runCatching {
                val obj = JSONObject(trimmed)
                val preset = Preset.fromWireValue(obj.optString(KEY_PRESET, "")) ?: Preset.STANDARD
                val normal = if (obj.has(KEY_NORMAL_HARD_STOP) && !obj.isNull(KEY_NORMAL_HARD_STOP)) {
                    obj.optInt(KEY_NORMAL_HARD_STOP, Preset.STANDARD.normalHardStop)
                } else {
                    Preset.STANDARD.normalHardStop
                }
                val executor = if (obj.has(KEY_EXECUTOR_HARD_STOP) && !obj.isNull(KEY_EXECUTOR_HARD_STOP)) {
                    obj.optInt(KEY_EXECUTOR_HARD_STOP, Preset.STANDARD.executorHardStop)
                } else {
                    Preset.STANDARD.executorHardStop
                }
                val cycles = if (obj.has(KEY_ORCHESTRATOR_MAX_CYCLES) && !obj.isNull(KEY_ORCHESTRATOR_MAX_CYCLES)) {
                    obj.optInt(KEY_ORCHESTRATOR_MAX_CYCLES, Preset.STANDARD.orchestratorMaxCycles)
                } else {
                    Preset.STANDARD.orchestratorMaxCycles
                }
                AgentRoundBudget(
                    preset = preset,
                    customNormalHardStop = normal,
                    customExecutorHardStop = executor,
                    customOrchestratorMaxCycles = cycles,
                    hardStopEnabled = obj.optBoolean(KEY_HARD_STOP_ENABLED, false),
                ).sanitized()
            }.getOrDefault(DEFAULT)
        }
    }
}
