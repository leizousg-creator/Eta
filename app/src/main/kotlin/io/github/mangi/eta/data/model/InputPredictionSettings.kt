package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/** 模型和思考强度分别为 null 时，沿用当前会话的对应配置。 */
@Serializable
internal data class InputPredictionSettings(
    val enabled: Boolean = true,
    val modelId: String? = null,
    val reasoningEffort: String? = null,
) {
    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)
}
