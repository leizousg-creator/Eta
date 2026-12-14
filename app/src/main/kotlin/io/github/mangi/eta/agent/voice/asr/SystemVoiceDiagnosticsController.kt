package io.github.mangi.eta.agent.voice.asr

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 系统语音（设备端识别）手动诊断控制器。仅用于「语音识别」页的诊断入口：
 * - 只在用户明确点击测试并授予麦克风后才开始，绝不自动启动；
 * - 结果只在内存中展示，不持久化、不发送消息、不保存录音；
 * - 单次最长 [MAX_RUN_MS]，启动 [START_TIMEOUT_MS] 内没有 ready 回调视为失败；
 * - 页面离开、应用后台、销毁都会 stop 并销毁 recognizer，隔离旧回调。
 */
internal class SystemVoiceDiagnosticsController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    enum class Phase { IDLE, STARTING, LISTENING, DONE }

    var active by mutableStateOf(false)
        private set
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var result by mutableStateOf<String?>(null)
        private set
    var partial by mutableStateOf<String?>(null)
        private set
    var usedOnDevice by mutableStateOf<Boolean?>(null)
        private set

    private var recognizer: SpeechRecognizer? = null
    private var generation = 0
    private var timeoutJob: Job? = null

    /** 只对设备端引擎可用时才允许测试；不可用给出明确结果，不静默走云。 */
    fun isTestSupported(context: Context): Boolean =
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context.applicationContext)

    fun start() {
        if (active) return
        val appContext = context.applicationContext
        if (!isTestSupported(appContext)) {
            // 能力检查失败时明确报告，不静默切换到云识别。
            error = context.getString(io.github.mangi.eta.R.string.speech_diag_on_device_unavailable)
            return
        }
        generation += 1
        val currentGeneration = generation
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        this.recognizer = recognizer
        active = true
        phase = Phase.STARTING
        error = null
        result = null
        partial = null
        usedOnDevice = true
        recognizer.setRecognitionListener(Listener(currentGeneration))
        timeoutJob = scope.launch {
            delay(START_TIMEOUT_MS)
            failGeneration(currentGeneration, context.getString(io.github.mangi.eta.R.string.speech_diag_start_timeout))
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { recognizer.startListening(intent) }.onFailure {
            failGeneration(currentGeneration, it.message ?: it.javaClass.simpleName)
        }
    }

    fun stop() {
        if (!active) return
        generation += 1
        timeoutJob?.cancel()
        timeoutJob = null
        recognizer?.let { r ->
            r.setRecognitionListener(null)
            runCatching { r.cancel() }
            runCatching { r.destroy() }
        }
        recognizer = null
        active = false
        phase = Phase.IDLE
        partial = null
    }

    private fun failGeneration(expectedGeneration: Int, message: String) {
        if (expectedGeneration != generation) return
        stop()
        error = message
    }

    private fun finishGeneration(expectedGeneration: Int) {
        if (expectedGeneration != generation) return
        timeoutJob?.cancel()
        timeoutJob = null
        recognizer?.let { r ->
            r.setRecognitionListener(null)
            runCatching { r.destroy() }
        }
        recognizer = null
        active = false
        phase = Phase.DONE
    }

    private inner class Listener(private val generation: Int) : RecognitionListener {
        private fun isCurrent() = generation == this@SystemVoiceDiagnosticsController.generation && active

        override fun onReadyForSpeech(params: Bundle) {
            if (!isCurrent()) return
            phase = Phase.LISTENING
            // 进入 LISTENING 后改用整体 30 秒上限，避免超长占用麦克风。
            timeoutJob?.cancel()
            timeoutJob = scope.launch {
                delay(MAX_RUN_MS)
                failGeneration(generation, context.getString(io.github.mangi.eta.R.string.speech_diag_max_duration))
            }
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray) = Unit
        override fun onEndOfSpeech() {
            if (isCurrent()) phase = Phase.DONE
        }

        override fun onError(code: Int) {
            if (!isCurrent()) return
            failGeneration(generation, describeError(code))
        }

        override fun onResults(results: Bundle) {
            if (!isCurrent()) return
            finishGeneration(generation)
            val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.takeIf { it.isNotBlank() }
            if (text == null) {
                error = context.getString(io.github.mangi.eta.R.string.speech_diag_no_result)
            } else {
                result = text
            }
        }

        override fun onPartialResults(partialResults: Bundle) {
            if (!isCurrent()) return
            partial = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.lastOrNull()?.takeIf { it.isNotBlank() }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        /** 诊断上限 30 秒，超时自动停止并报告，避免无限占用麦克风。 */
        internal const val MAX_RUN_MS = 30_000L

        /** 启动超时：10 秒内没有 ready 视为引擎无响应。 */
        internal const val START_TIMEOUT_MS = 10_000L

        /** 把 SpeechRecognizer 错误码转成可读文案。 */
        fun describeError(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH -> "no_match：没有识别到匹配语音"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "speech_timeout：录音超时或没有检测到语音"
            SpeechRecognizer.ERROR_AUDIO -> "audio：音频录制或处理失败"
            SpeechRecognizer.ERROR_CLIENT -> "client：客户端错误"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "insufficient_permissions：缺少麦克风权限"
            SpeechRecognizer.ERROR_NETWORK -> "network：网络错误"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network_timeout：网络超时"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer_busy：识别引擎忙"
            SpeechRecognizer.ERROR_SERVER -> "server：服务端错误"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language_not_supported：语言（模型）不支持"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language_unavailable：所需语言资源当前不可用"
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "cannot_check_support：无法查询语言支持状态"
            else -> "error($code)"
        }

        /** 检查默认系统识别服务组件是否真的安装并可绑定。 */
        fun isServiceInstalled(context: Context, component: ComponentName?): Boolean {
            if (component == null) return false
            val pm = context.packageManager
            return runCatching {
                pm.getServiceInfo(component, 0) != null
            }.getOrDefault(false)
        }
    }
}
