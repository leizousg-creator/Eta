package io.github.mangi.eta.agent.voice.asr

import android.content.Context
import android.os.SystemClock
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechRecorder
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.SequenceInputStream
import java.util.Collections
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

/**
 * 内置离线中文语音识别（Vosk small-cn 模型，Apache-2.0）。
 *
 * 模型随 APK 打包在 assets，首次使用解压到应用私有目录后本地加载；
 * 录音只在本进程内交给 Vosk 引擎，不上传、不依赖网络或系统语音服务。
 */
internal object OfflineVoskRecognizer {
    private const val MODEL_ASSET_PREFIX = "models/vosk-model-small-cn-0.22.zip"
    private const val MODEL_PART_COUNT = 6
    private const val MODEL_DIR_NAME = "vosk-model-small-cn-0.22"
    private const val MODEL_ZIP_INNER_ROOT = "vosk-model-small-cn/"
    private const val STORAGE_SUBDIR = "offline-asr"

    private val extractMutex = Mutex()
    private val modelMutex = Mutex()

    @Volatile
    private var bundled: Boolean? = null

    @Volatile
    private var cachedModel: Model? = null

    /** APK 是否内置离线模型；只检查 asset 是否能打开，不做解压。 */
    fun isBundled(context: Context): Boolean {
        bundled?.let { return it }
        val exists = runCatching {
            context.applicationContext.assets.open(modelPartName(1)).use { true }
        }.getOrDefault(false)
        bundled = exists
        return exists
    }

    fun modelDir(context: Context): File =
        File(context.applicationContext.filesDir, "$STORAGE_SUBDIR/$MODEL_DIR_NAME")

    private fun modelPartName(index: Int): String = "%s.%03d".format(MODEL_ASSET_PREFIX, index)

    private fun isExtracted(dir: File): Boolean =
        File(dir, "am/final.mdl").isFile &&
            File(dir, "conf/model.conf").isFile &&
            File(dir, "graph/HCLr.fst").isFile &&
            File(dir, "graph/Gr.fst").isFile

    suspend fun ensureModelDir(context: Context): File {
        val dir = modelDir(context)
        if (isExtracted(dir)) return dir
        return extractMutex.withLock {
            if (isExtracted(dir)) return@withLock dir
            withContext(Dispatchers.IO) { extractModel(context, dir) }
            if (!isExtracted(dir)) {
                throw SpeechFailure(
                    SpeechErrorCode.CONFIGURATION,
                    AppStrings.get(R.string.voice_i18n_offline_model_missing, "离线语音模型文件不完整，请重新安装应用"),
                )
            }
            dir
        }
    }

    private fun extractModel(context: Context, dest: File) {
        val parent = dest.parentFile ?: throw IOException("Invalid model directory")
        parent.mkdirs()
        val tmp = File(parent, "${dest.name}.tmp-${SystemClock.elapsedRealtime()}")
        if (tmp.exists()) tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            val assets = context.applicationContext.assets
            val parts = (1..MODEL_PART_COUNT).map { assets.open(modelPartName(it)) }
            SequenceInputStream(Collections.enumeration(parts)).use { raw ->
                ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zip ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        if (entry.isDirectory) continue
                        if (name.contains("__MACOSX") || name.substringAfterLast('/') == ".DS_Store") continue
                        val relative = name.removePrefix(MODEL_ZIP_INNER_ROOT)
                        if (relative.isBlank() || relative == name) continue
                        if (relative.startsWith("/") || relative.split('/').any { it.isEmpty() || it == ".." }) continue
                        val out = File(tmp, relative)
                        out.parentFile?.let { if (!it.exists()) it.mkdirs() }
                        out.outputStream().use { output ->
                            while (true) {
                                val read = zip.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                            }
                        }
                        zip.closeEntry()
                    }
                }
            }
            if (!isExtracted(tmp)) throw IOException("Model archive incomplete")
            if (dest.exists()) dest.deleteRecursively()
            if (!tmp.renameTo(dest)) {
                tmp.copyRecursively(dest, overwrite = true)
                tmp.deleteRecursively()
            }
        } catch (error: Throwable) {
            tmp.deleteRecursively()
            throw error
        }
    }

    suspend fun loadModel(context: Context): Model {
        cachedModel?.let { return it }
        return modelMutex.withLock {
            cachedModel?.let { return@withLock it }
            val dir = ensureModelDir(context)
            val loaded = withContext(Dispatchers.IO) {
                try {
                    runCatching { LibVosk.setLogLevel(LogLevel.WARNINGS) }
                    Model(dir.absolutePath)
                } catch (error: Throwable) {
                    AndroidAgentLogger.warn("Eta offline ASR model load failed: ${error.javaClass.simpleName}")
                    throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_offline_model_load_failed, "离线语音模型加载失败，请重试"),
                    )
                }
            }
            cachedModel = loaded
            loaded
        }
    }

    /** 供应用启动后台预热：解压并加载模型，首次长按即可立即识别。 */
    suspend fun prewarm(context: Context) {
        if (!isBundled(context)) return
        runCatching { loadModel(context) }.onFailure { error ->
            if (error is CancellationException) throw error
            AndroidAgentLogger.warn("Eta offline ASR prewarm failed: ${error.javaClass.simpleName}")
        }
    }

    /**
     * 用系统录音器采集 16 kHz PCM 并实时喂给 Vosk，返回最终中文文本。
     *
     * 回调语义与 [SystemSpeechRecognitionSession] 保持一致，方便
     * [SpeechInputController] 的按住说话/点击听写两种模式复用。
     */
    suspend fun recognize(
        context: Context,
        endpointSilenceMs: Int,
        onControl: (SystemSpeechControl) -> Unit,
        shouldStop: () -> Boolean,
        onReady: () -> Unit,
        onLevel: (Float) -> Unit,
        onPreview: (String) -> Unit,
        onRecognizing: () -> Unit,
    ): String {
        val recorder = SpeechRecorder()
        val control = object : SystemSpeechControl {
            override fun stopListening() = recorder.finish()
            override fun cancel() = recorder.cancel()
        }
        onControl(control)
        val model = loadModel(context)
        val recognizer = withContext(Dispatchers.IO) {
            try {
                Recognizer(model, SpeechRecorder.RATE.toFloat())
            } catch (error: Throwable) {
                AndroidAgentLogger.warn("Eta offline ASR recognizer init failed: ${error.javaClass.simpleName}")
                throw SpeechFailure(
                    SpeechErrorCode.CONFIGURATION,
                    AppStrings.get(R.string.voice_i18n_offline_model_load_failed, "离线语音模型加载失败，请重试"),
                )
            }
        }
        return coroutineScope {
            var captureError: Throwable? = null
            val recording = launch(Dispatchers.IO) {
                try {
                    recorder.record(
                        onReady = {
                            onReady()
                            if (shouldStop()) recorder.finish()
                        },
                        onLevel = { level -> onLevel(level) },
                    )
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    captureError = error
                    recorder.cancel()
                }
            }
            try {
                val pieces = StringBuilder()
                var lastPreview = ""
                var lastVoiceChangeAt = SystemClock.elapsedRealtime()
                var hasSpeech = false
                var recognizingAnnounced = false
                withContext(Dispatchers.IO) {
                    for (frame in recorder.frames) {
                        val endOfUtterance = try {
                            recognizer.acceptWaveForm(frame, frame.size)
                        } catch (error: Throwable) {
                            AndroidAgentLogger.warn("Eta offline ASR accept failed: ${error.javaClass.simpleName}")
                            throw SpeechFailure(
                                SpeechErrorCode.SERVER,
                                AppStrings.get(R.string.voice_i18n_offline_recognize_failed, "离线语音识别失败，请重试"),
                            )
                        }
                        var tail = ""
                        if (endOfUtterance) {
                            val text = extractText(recognizer.result)
                            if (text.isNotBlank()) {
                                pieces.append(' ').append(text)
                                hasSpeech = true
                                lastVoiceChangeAt = SystemClock.elapsedRealtime()
                            }
                        } else {
                            tail = extractPartial(recognizer.partialResult)
                            if (tail.isNotBlank()) hasSpeech = true
                        }
                        val preview = normalizeVoskTranscript("${pieces} $tail")
                        if (preview != lastPreview) {
                            if (preview.isNotBlank()) hasSpeech = true
                            lastPreview = preview
                            lastVoiceChangeAt = SystemClock.elapsedRealtime()
                            onPreview(preview)
                        }
                        if (endpointSilenceMs > 0 && hasSpeech &&
                            SystemClock.elapsedRealtime() - lastVoiceChangeAt >= endpointSilenceMs
                        ) {
                            recorder.finish()
                            break
                        }
                    }
                }
                if (!recognizingAnnounced) {
                    recognizingAnnounced = true
                    onRecognizing()
                }
                captureError?.let { throw it }
                val tail = extractText(recognizer.finalResult)
                if (tail.isNotBlank()) pieces.append(' ').append(tail)
                val finalText = normalizeVoskTranscript(pieces.toString())
                if (finalText.isBlank()) {
                    throw SpeechFailure(
                        SpeechErrorCode.NO_SPEECH,
                        AppStrings.get(R.string.voice_i18n_no_speech_recognized, "没有识别到语音，请重试"),
                    )
                }
                finalText
            } finally {
                runCatching { recognizer.close() }
                runCatching { recorder.cancel() }
                recording.cancel()
            }
        }
    }

    private fun extractText(json: String?): String =
        runCatching { JSONObject(json.orEmpty()).optString("text").trim() }.getOrDefault("")

    private fun extractPartial(json: String?): String =
        runCatching { JSONObject(json.orEmpty()).optString("partial").trim() }.getOrDefault("")

    /**
     * Vosk 中文小模型输出的是按词用空格分隔的结果（如「今天 天气 不错」）。
     * 这里只去掉中文/中文标点之间的空格，保留中英文之间的空格。
     */
    private val cjkBetweenSpace = Regex(
        "([\\u3400-\\u9FFF\\uF900-\\uFAFF，。！？、；：])\\s+(?=[\\u3400-\\u9FFF\\uF900-\\uFAFF，。！？、；：])",
    )

    internal fun normalizeVoskTranscript(raw: String): String {
        var text = raw.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return ""
        while (true) {
            val next = cjkBetweenSpace.replace(text) { it.groupValues[1] }
            if (next == text) break
            text = next
        }
        return text
    }
}
