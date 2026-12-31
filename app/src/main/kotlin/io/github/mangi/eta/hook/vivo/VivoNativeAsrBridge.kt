package io.github.mangi.eta.hook.vivo

import android.content.Context
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.ModuleLogger
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.mangi.eta.hook.support.HookSupport
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * 修复 vivo 上系统 RecognitionService 是空壳的问题。
 *
 * 7.5.1.3 的系统默认 `CopilotRecognitionService` 三个方法全是空实现，
 * Eta 的「手机原生语音」绑定成功后永远等不到 onReadyForSpeech。
 * 这里在小 V `:interact` 进程里接管该空壳服务，直接调用它自带的
 * EngineCore / RecognizeHelper 真实语音引擎，把结果转换成标准
 * RecognitionService.Callback 回调给 Eta。不换云端、不添加 API Key。
 */
internal object VivoNativeAsrBridge {
    private const val SERVICE_CLASS = "com.vivo.ai.copilot.framework.wakeup.CopilotRecognitionService"
    private const val ENGINE_CORE = "com.vivo.ai.copilot.base.voice.engine.logic.EngineCore"
    private const val RECOGNIZE_HELPER = "com.vivo.ai.copilot.base.voice.asr.logic.RecognizeHelper"
    private const val ASR_PARAMS = "com.vivo.ai.copilot.base.voice.engine.logic.SpeechGptParams"
    private const val I_ACTION_RESULT = "com.vivo.ai.copilot.base.voice.tts.logic.IActionResult"
    private const val ASR_LISTENER = "com.vivo.ai.copilot.base.voice.asr.logic.AsrResponseListener"

    private class NativeSession(
        val linkId: String,
        val callback: RecognitionService.Callback,
        val helper: Any,
        val engineCore: Any,
        val actionResultClass: Class<*>,
        val asrListenerClass: Class<*>,
    ) {
        var finished: Boolean = false
        var ready: Boolean = false
    }

    private var active: NativeSession? = null

    fun install(
        module: XposedModule,
        rootLogger: ModuleLogger,
        classLoader: ClassLoader,
    ): HookInstallation {
        val hooks = HookRegistrar(module, rootLogger, "VivoNativeAsr")
        return hooks.install {
            val serviceClass = HookSupport.findClassOrNull(classLoader, SERVICE_CLASS)
            val onStart = serviceClass?.let {
                HookSupport.findMethod(it, "onStartListening", android.content.Intent::class.java, RecognitionService.Callback::class.java)
            }
            val onStop = serviceClass?.let {
                HookSupport.findMethod(it, "onStopListening", RecognitionService.Callback::class.java)
            }
            val onCancel = serviceClass?.let {
                HookSupport.findMethod(it, "onCancel", RecognitionService.Callback::class.java)
            }
            if (serviceClass == null || onStart == null || onStop == null || onCancel == null) {
                missing("vivo.asr.native", "接管蓝心小 V 空壳 RecognitionService", "未找到 CopilotRecognitionService")
                android.util.Log.w("EtaDiag", "vivo native ASR bridge MISSING")
                return@install
            }
            intercept(
                id = "vivo.asr.native.start",
                executable = onStart,
                description = "接管 CopilotRecognitionService.onStartListening，驱动小 V 原生 ASR",
                priority = XposedInterface.PRIORITY_HIGHEST,
            ) { chain ->
                start(chain.getArg(0) as? android.content.Intent, chain.getArg(1) as? RecognitionService.Callback)
                null
            }
            intercept(
                id = "vivo.asr.native.stop",
                executable = onStop,
                description = "接管 CopilotRecognitionService.onStopListening",
                priority = XposedInterface.PRIORITY_HIGHEST,
            ) { stop(); null }
            intercept(
                id = "vivo.asr.native.cancel",
                executable = onCancel,
                description = "接管 CopilotRecognitionService.onCancel",
                priority = XposedInterface.PRIORITY_HIGHEST,
            ) { cancel(); null }
            logger.warn("vivo 原生 ASR 桥已接管 CopilotRecognitionService")
            android.util.Log.w("EtaDiag", "vivo native ASR bridge installed")
        }
    }

    private fun start(intent: android.content.Intent?, callback: RecognitionService.Callback?) {
        if (callback == null) return
        cancel()
        val classLoader = callback.javaClass.classLoader ?: RecognitionService::class.java.classLoader ?: return
        val engineCoreClass = HookSupport.findClassOrNull(classLoader, ENGINE_CORE)
        val helperClass = HookSupport.findClassOrNull(classLoader, RECOGNIZE_HELPER)
        val paramsClass = HookSupport.findClassOrNull(classLoader, ASR_PARAMS)
        val actionResultClass = HookSupport.findClassOrNull(classLoader, I_ACTION_RESULT)
        val asrListenerClass = HookSupport.findClassOrNull(classLoader, ASR_LISTENER)
        if (engineCoreClass == null || helperClass == null || paramsClass == null ||
            actionResultClass == null || asrListenerClass == null
        ) {
            safeError(callback, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        val engineCore = runCatching { engineCoreClass.getField("INSTANCE").get(null) }.getOrNull()
        val helper = runCatching { helperClass.getMethod("getInstance").invoke(null) }.getOrNull()
        val params = runCatching { paramsClass.getField("INSTANCE").get(null) }.getOrNull()
        if (engineCore == null || helper == null || params == null) {
            safeError(callback, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        val linkId = "eta-asr-${UUID.randomUUID()}"
        val session = NativeSession(linkId, callback, helper, engineCore, actionResultClass, asrListenerClass)
        val bundle = buildAsrBundle(params, intent)
        val listener = Proxy.newProxyInstance(classLoader, arrayOf(asrListenerClass)) { _, method, args ->
            onAsrEvent(session, method, args)
            unitOrNull(method.returnType)
        }
        val actionResult = Proxy.newProxyInstance(classLoader, arrayOf(actionResultClass)) { _, method, args ->
            if (method.name == "onSuccess") {
                runCatching {
                    helperClass.getMethod("startRecognize", String::class.java, Bundle::class.java)
                        .invoke(helper, linkId, bundle)
                }.onFailure {
                    AndroidAgentLogger.warn("Eta vivo native ASR startRecognize failed: ${it.javaClass.simpleName}")
                    safeError(callback, SpeechRecognizer.ERROR_CLIENT)
                }
            } else if (method.name == "onFail") {
                val code = args?.getOrNull(0) as? Int ?: -1
                val msg = args?.getOrNull(1) as? String
                AndroidAgentLogger.warn("Eta vivo native ASR engine init failed: code=$code msg=$msg")
                safeError(callback, SpeechRecognizer.ERROR_CLIENT)
            }
            unitOrNull(method.returnType)
        }
        runCatching {
            engineCore.javaClass.getMethod("injectRecognizeListener", asrListenerClass).invoke(engineCore, listener)
            engineCore.javaClass.getMethod("initSpeechEngine", String::class.java, actionResultClass)
                .invoke(engineCore, linkId, actionResult)
            active = session
        }.onFailure {
            AndroidAgentLogger.warn("Eta vivo native ASR initSpeechEngine failed: ${it.javaClass.simpleName}: ${it.message}")
            safeError(callback, SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun onAsrEvent(session: NativeSession, method: Method, args: Array<Any?>?) {
        val callback = session.callback
        when (method.name) {
            "onRecordStart" -> {
                session.ready = true
                safeCall(callback) { readyForSpeech(Bundle()) }
            }
            "onSpeechStart" -> {
                if (!session.ready) {
                    session.ready = true
                    safeCall(callback) { readyForSpeech(Bundle()) }
                }
                safeCall(callback) { beginningOfSpeech() }
            }
            "onSpeechEnd" -> safeCall(callback) { endOfSpeech() }
            "onRecordEnd" -> Unit
            "onVolumeChanged" -> {
                val volume = args?.getOrNull(0) as? Int ?: 0
                safeCall(callback) { rmsChanged(volume.toFloat()) }
            }
            "onResult" -> {
                val type = args?.getOrNull(0) as? Int ?: 0
                val text = args?.getOrNull(1) as? String
                if (text.isNullOrBlank()) return
                val results = Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                }
                if (type == 0) {
                    if (!session.ready) {
                        session.ready = true
                        safeCall(callback) { readyForSpeech(Bundle()) }
                    }
                    safeCall(callback) { partialResults(results) }
                } else {
                    session.finished = true
                    if (!session.ready) {
                        session.ready = true
                        safeCall(callback) { readyForSpeech(Bundle()) }
                    }
                    safeCall(callback) { results(results) }
                    if (active === session) active = null
                }
            }
            "onError" -> {
                val err = args?.getOrNull(0)
                val code = runCatching { err?.javaClass?.getMethod("getCode")?.invoke(err) as? Int }.getOrNull()
                val desc = runCatching { err?.javaClass?.getMethod("getDescription")?.invoke(err) as? String }.getOrNull()
                AndroidAgentLogger.warn("Eta vivo native ASR engine error: code=$code desc=$desc")
                session.finished = true
                safeError(callback, SpeechRecognizer.ERROR_SERVER)
                if (active === session) active = null
            }
            "onEnd" -> {
                if (!session.finished) {
                    session.finished = true
                    safeError(callback, SpeechRecognizer.ERROR_NO_MATCH)
                }
                if (active === session) active = null
            }
        }
    }

    private fun buildAsrBundle(params: Any, intent: android.content.Intent?): Bundle {
        val bundle = runCatching {
            params.javaClass.getMethod("getAsrAbilityBundle", String::class.java)
                .invoke(params, "normal") as? Bundle
        }.getOrNull()?.deepCopy() ?: Bundle()
        bundle.putString("key_language", "cn")
        bundle.putBoolean("key_chinese_to_digital", true)
        bundle.putInt("domain", 1)
        bundle.putInt("key_nbest_num", 5)
        intent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)?.takeIf { it.isNotBlank() }?.let {
            bundle.putString("key_language", it)
        }
        return bundle
    }

    private fun stop() {
        val session = active ?: return
        runCatching {
            session.helper.javaClass.getMethod("stopRecognize", String::class.java)
                .invoke(session.helper, session.linkId)
        }.onFailure { AndroidAgentLogger.warn("Eta vivo native ASR stop failed: ${it.javaClass.simpleName}") }
    }

    private fun cancel() {
        val session = active ?: return
        active = null
        runCatching {
            session.engineCore.javaClass.getMethod("cancel", String::class.java)
                .invoke(session.engineCore, session.linkId)
        }
        safeCall(session.callback) { cancel() }
    }

    private fun safeCall(callback: RecognitionService.Callback, block: RecognitionService.Callback.() -> Unit) {
        runCatching { callback.block() }
            .onFailure { AndroidAgentLogger.warn("Eta vivo native ASR callback failed: ${it.javaClass.simpleName}") }
    }

    private fun safeError(callback: RecognitionService.Callback, code: Int) =
        safeCall(callback) { error(code) }

    private fun unitOrNull(returnType: Class<*>): Any? = when (returnType) {
        Void.TYPE -> null
        Unit::class.java -> Unit
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        else -> null
    }
}
