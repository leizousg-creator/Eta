package io.github.mangi.eta.agent.model

import org.json.JSONObject

/**
 * 用户可配置的执行轮数提醒：控制循环守卫每隔多少有效工具轮次软提醒一次。
 *
 * 提醒只追加在请求尾部引导模型收敛，**不会因轮次暂停或停止任务**；
 * 连续失败、连续超时、重复相同失败调用等真正的死循环熔断始终锁定生效。
 */
internal data class AgentRoundBudget(
    val preset: Preset = Preset.STANDARD,
    val customReminderEvery: Int = Preset.STANDARD.reminderEvery,
) {
    enum class Preset(
        val wireValue: String,
        val reminderEvery: Int,
    ) {
        LIGHT("light", 12),
        STANDARD("standard", 18),
        HEAVY("heavy", 35),
        CUSTOM("custom", 18),
        ;

        companion object {
            fun fromWireValue(raw: String?): Preset? {
                val normalized = raw?.trim()?.lowercase().orEmpty()
                if (normalized.isEmpty()) return null
                return entries.firstOrNull { it.wireValue == normalized }
            }
        }
    }

    val effectiveReminderEvery: Int
        get() = if (preset == Preset.CUSTOM) {
            customReminderEvery.coerceIn(MIN_REMINDER_ROUNDS, MAX_REMINDER_ROUNDS)
        } else {
            preset.reminderEvery
        }

    fun toLoopGuardConfig(): AgentLoopGuard.Config = AgentLoopGuard.Config(
        softReminderRound = effectiveReminderEvery,
    )

    fun sanitized(): AgentRoundBudget = copy(
        customReminderEvery = customReminderEvery.coerceIn(MIN_REMINDER_ROUNDS, MAX_REMINDER_ROUNDS),
    )

    fun toJson(): String {
        val clean = sanitized()
        return JSONObject()
            .put(KEY_PRESET, clean.preset.wireValue)
            .put(KEY_REMINDER_EVERY, clean.customReminderEvery)
            .toString()
    }

    companion object {
        const val MIN_REMINDER_ROUNDS = 6
        const val MAX_REMINDER_ROUNDS = 120

        val DEFAULT = AgentRoundBudget()

        private const val KEY_PRESET = "preset"
        private const val KEY_REMINDER_EVERY = "reminder_every"
        private const val LEGACY_KEY_HARD_STOP = "normal_hard_stop"

        fun fromJson(raw: String?): AgentRoundBudget {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            return runCatching {
                val obj = JSONObject(trimmed)
                val preset = Preset.fromWireValue(obj.optString(KEY_PRESET, "")) ?: Preset.STANDARD
                // 兼容上一版把同一数值存成 normal_hard_stop 的旧配置。
                val rawEvery = when {
                    obj.has(KEY_REMINDER_EVERY) && !obj.isNull(KEY_REMINDER_EVERY) ->
                        obj.optInt(KEY_REMINDER_EVERY, Preset.STANDARD.reminderEvery)
                    obj.has(LEGACY_KEY_HARD_STOP) && !obj.isNull(LEGACY_KEY_HARD_STOP) ->
                        obj.optInt(LEGACY_KEY_HARD_STOP, Preset.STANDARD.reminderEvery)
                    else -> Preset.STANDARD.reminderEvery
                }
                AgentRoundBudget(
                    preset = preset,
                    customReminderEvery = rawEvery,
                ).sanitized()
            }.getOrDefault(DEFAULT)
        }
    }
}
