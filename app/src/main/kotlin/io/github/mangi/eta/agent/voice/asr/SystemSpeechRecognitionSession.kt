package io.github.mangi.eta.agent.voice.asr

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.SpeechSettings
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal interface SystemSpeechControl {
    fun stopListening()
    fun cancel()
}

private data class SystemAsrCandidate(
    val label: String,
    val create: () -> SpeechRecognizer?,
)

private data class SystemAsrAttempt(
    val label: String,
    val failure: SpeechFailure,
)

/**
 * 手机原生语音识别（免 API Key）：直接调用系统内置或已安装的语音识别服务。
 *
 * 结果只在本机引擎与当前会话之间流转，不经过 Eta 的云端转写接口。
 * vivo 上系统默认的 CopilotRecognitionService 可能绑定成功却始终不调用 onReadyForSpeech，
 * 此时按同样的 Intent 依次尝试本机其余可绑定识别服务，避免长按一直停在「正在连接」。
 */
internal suspend fun recognizeSystemSpeech(
    context: Context,
    settings: SpeechSettings,
    endpointSilenceMs: Int,
    onControl: (SystemSpeechControl) -> Unit,
    shouldStop: () -> Boolean,
    onReady: () -> Unit,
    onLevel: (Float) -> Unit,
    onPreview: (String) -> Unit,
    onRecognizing: () -> Unit,
): String = withTimeout(90_000L) {
    withContext(Dispatchers.Main.immediate) {
        val appContext = context.applicationContext
        val candidates = buildSystemAsrCandidates(appContext)
        if (candidates.isEmpty()) {
            throw SpeechFailure(
                SpeechErrorCode.CONFIGURATION,
                AppStrings.get(
                    R.string.voice_i18n_system_asr_unavailable,
                    "当前手机未检测到可用的系统语音识别服务，请在系统设置中启用语音输入服务或切换云端服务",
                ),
            )
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            val langTag = settings.language.trim().ifEmpty { Locale.getDefault().toLanguageTag() }
            if (langTag.isNotEmpty()) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            }
            if (endpointSilenceMs > 0) {
                val silence = endpointSilenceMs.toLong()
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silence)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silence)
            }
        }
        if (candidates.size > 1) {
            AndroidAgentLogger.warn("Eta system ASR candidates: ${candidates.joinToString { it.label }}")
        }
        val attempts = mutableListOf<SystemAsrAttempt>()
        for (candidate in candidates) {
            val recognizer = runCatching { candidate.create() }.getOrNull()
            if (recognizer == null) {
                attempts += SystemAsrAttempt(candidate.label, mapSystemAsrError(SpeechRecognizer.ERROR_CLIENT))
                continue
            }
            val result = runSystemAsrSession(
                recognizer,
                intent,
                endpointSilenceMs,
                onControl,
                shouldStop,
                onReady,
                onLevel,
                onPreview,
                onRecognizing,
            )
            when (result) {
                is SystemAsrResult.Success -> return@withContext result.text
                is SystemAsrResult.Failure -> {
                    AndroidAgentLogger.warn("Eta system ASR candidate failed: ${candidate.label} code=${result.failure.code}")
                    attempts += SystemAsrAttempt(candidate.label, result.failure)
                }
            }
        }
        AndroidAgentLogger.warn(
            "Eta system ASR all candidates failed: " +
                attempts.joinToString { it.label + "=" + it.failure.code },
        )
        throw attempts.lastOrNull()?.failure ?: SpeechFailure(
            SpeechErrorCode.SERVER,
            AppStrings.get(R.string.voice_i18n_system_asr_failed_code, "系统语音识别失败（错误码 %1\$d）").format(SpeechRecognizer.ERROR_CLIENT),
        )
    }
}

private fun buildSystemAsrCandidates(context: Context): List<SystemAsrCandidate> {
    val configured = Settings.Secure.getString(
        context.contentResolver,
        "voice_recognition_service",
    )?.let(ComponentName::unflattenFromString)
    val ordered = SystemSpeechRecognizer.resolveExternalServiceOrder(
        context.packageManager.queryIntentServices(
            Intent(RecognitionService.SERVICE_INTERFACE),
            android.content.pm.PackageManager.ResolveInfoFlags.of(android.content.pm.PackageManager.MATCH_ALL.toLong()),
        ),
        context.packageName,
        configured,
    )
    val candidates = ordered.map { component ->
        SystemAsrCandidate(component.flattenToString()) {
            SpeechRecognizer.createSpeechRecognizer(context, component)
        }
    }.toMutableList()
    if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
        candidates += SystemAsrCandidate("on-device") { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
    }
    return candidates
}

private sealed interface SystemAsrResult {
    data class Success(val text: String) : SystemAsrResult
    data class Failure(val failure: SpeechFailure) : SystemAsrResult
}

private suspend fun runSystemAsrSession(
    recognizer: SpeechRecognizer,
    intent: Intent,
    endpointSilenceMs: Int,
    onControl: (SystemSpeechControl) -> Unit,
    shouldStop: () -> Boolean,
    onReady: () -> Unit,
    onLevel: (Float) -> Unit,
    onPreview: (String) -> Unit,
    onRecognizing: () -> Unit,
): SystemAsrResult {
    val outcome = CompletableDeferred<SystemAsrResult>()
    var lastPartial = ""
    var destroyed = false
    var ready = false

    fun destroyRecognizer() {
        if (destroyed) return
        destroyed = true
        runCatching { recognizer.cancel() }
        runCatching { recognizer.destroy() }
    }

    val control = object : SystemSpeechControl {
        override fun stopListening() {
            if (!destroyed) runCatching { recognizer.stopListening() }
        }

        override fun cancel() {
            outcome.cancel()
            destroyRecognizer()
        }
    }
    onControl(control)

    recognizer.setRecognitionListener(object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (!outcome.isActive) return
            ready = true
            onReady()
            if (shouldStop()) {
                runCatching { recognizer.stopListening() }
            }
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (!outcome.isActive) return
            onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (!outcome.isActive) return
            onRecognizing()
        }

        override fun onError(error: Int) {
            if (!outcome.isActive) return
            val recoverableNoSpeech = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            if (recoverableNoSpeech && lastPartial.isNotBlank()) {
                outcome.complete(SystemAsrResult.Success(lastPartial))
                return
            }
            outcome.complete(SystemAsrResult.Failure(mapSystemAsrError(error)))
        }

        override fun onResults(results: Bundle?) {
            if (!outcome.isActive) return
            val best = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
            outcome.complete(SystemAsrResult.Success(best.ifBlank { lastPartial }))
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!outcome.isActive) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                lastPartial = partial
                onPreview(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    })

    try {
        recognizer.startListening(intent)
        withTimeout(SystemVoiceDiagnosticsController.START_TIMEOUT_MS) {
            while (!ready && outcome.isActive) {
                kotlinx.coroutines.delay(50)
            }
        }
        if (!ready) throw SpeechFailure(
            SpeechErrorCode.TIMEOUT,
            AppStrings.get(R.string.speech_diag_start_timeout, "引擎未及时响应，测试已停止"),
        )
        return outcome.await()
    } finally {
        destroyRecognizer()
    }
}

private fun mapSystemAsrError(error: Int): SpeechFailure = when (error) {
    SpeechRecognizer.ERROR_AUDIO -> SpeechFailure(
        SpeechErrorCode.AUDIO,
        AppStrings.get(R.string.voice_i18n_system_asr_audio_error, "系统录音异常，请检查麦克风是否被占用"),
    )
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechFailure(
        SpeechErrorCode.AUDIO,
        AppStrings.get(R.string.voice_i18n_system_asr_permission, "缺少麦克风权限，无法启动系统语音识别"),
    )
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> SpeechFailure(
        SpeechErrorCode.NETWORK,
        AppStrings.get(R.string.voice_i18n_system_asr_network, "系统语音服务网络连接失败，请稍后重试"),
    )
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechFailure(
        SpeechErrorCode.SERVER,
        AppStrings.get(R.string.voice_i18n_system_asr_busy, "系统语音识别正忙，请稍后再试"),
    )
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechFailure(
        SpeechErrorCode.CONFIGURATION,
        AppStrings.get(R.string.voice_i18n_system_asr_language, "系统语音服务暂不支持当前语言，请检查系统语音包"),
    )
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechFailure(
        SpeechErrorCode.NO_SPEECH,
        AppStrings.get(R.string.voice_i18n_no_speech_recognized, "没有识别到语音，请重试"),
    )
    else -> SpeechFailure(
        SpeechErrorCode.SERVER,
        AppStrings.get(R.string.voice_i18n_system_asr_failed_code, "系统语音识别失败（错误码 %1\$d）").format(error),
    )
}
