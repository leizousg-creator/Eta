package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.runtime.AgentRunController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout

internal suspend fun AgentProviderClient.completeToolFreeText(
    request: ProviderRequest,
    timeoutMs: Long,
): String? = withTimeout(timeoutMs) {
    val controller = AgentRunController()
    // Provider 可能阻塞在 HTTP 流读取上，取消协程时也要中止底层连接。
    val work = async(Dispatchers.IO) {
        val response = complete(request, controller) { event ->
            if (event is ProviderEvent.HostedToolStarted ||
                (event is ProviderEvent.BlockStart && event.kind == AssistantBlockKind.TOOL_CALL)
            ) {
                throw IllegalStateException("unexpected_tool_call")
            }
        }
        if (response.stopReason != AssistantStopReason.END_TURN) return@async null
        val message = response.assistantMessage
        if (request.purpose == ProviderRequestPurpose.INPUT_PREDICTION &&
            (message.refusalExplanation != null || message.toolCalls.isNotEmpty())
        ) return@async null
        message.textContent
    }
    try {
        work.await()
    } catch (cancelled: CancellationException) {
        controller.cancel()
        throw cancelled
    }
}
