package io.github.mangi.eta.agent.voice.asr

import android.content.ComponentName
import io.github.mangi.eta.R
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

internal data class SystemAsrAvailability(
    val available: Boolean,
    val onDeviceOnly: Boolean,
    val serviceLabel: String?,
)

internal object SystemSpeechRecognizer {
    /** 供原生语音设置页展示：当前手机是否检测到可用的系统语音识别服务。 */
    fun inspectAvailability(context: Context): SystemAsrAvailability {
        val appContext = context.applicationContext
        if (OfflineVoskRecognizer.isBundled(appContext)) {
            return SystemAsrAvailability(
                available = true,
                onDeviceOnly = true,
                serviceLabel = appContext.getString(R.string.speech_system_asr_offline_engine),
            )
        }
        if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
            return SystemAsrAvailability(available = true, onDeviceOnly = true, serviceLabel = null)
        }
        val external = runCatching { resolveExternalService(appContext) }.getOrNull()
        if (external != null) {
            val label = runCatching {
                val pm = appContext.packageManager
                val serviceInfo = pm.getServiceInfo(external, PackageManager.ComponentInfoFlags.of(0L))
                serviceInfo.loadLabel(pm).toString().takeIf { it.isNotBlank() }
                    ?: serviceInfo.applicationInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                    ?: external.packageName
            }.getOrDefault(external.packageName)
            return SystemAsrAvailability(available = true, onDeviceOnly = false, serviceLabel = label)
        }
        return SystemAsrAvailability(available = false, onDeviceOnly = false, serviceLabel = null)
    }

    /**
     * 正式常量：`android.permission.BIND_RECOGNITION_SERVICE`。
     *
     * SDK（含 android-36/37 的 android.jar）没有把该权限暴露成 `Manifest.permission` 常量，
     * AndroidManifest 也不能引用不存在的常量，因此这里只能用字符串字面量。
     * 依据：vivo Android 15 设备上 `dumpsys package com.vivo.ai.copilot` 显示其
     * CopilotRecognitionService（android.speech.RecognitionService intent-filter）
     * 声明的正是 android.permission.BIND_RECOGNITION_SERVICE；framework.jar 中不存在
     * BIND_SPEECH_RECOGNITION_SERVICE 字符串。
     */
    internal const val BIND_RECOGNITION_SERVICE = "android.permission.BIND_RECOGNITION_SERVICE"
    fun create(context: Context): SpeechRecognizer? {
        val appContext = context.applicationContext
        if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
            return SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        }
        return resolveExternalService(appContext)?.let { SpeechRecognizer.createSpeechRecognizer(appContext, it) }
    }

    internal fun resolveExternalService(context: Context): ComponentName? {
        val configured = Settings.Secure.getString(
            context.contentResolver,
            VOICE_RECOGNITION_SERVICE,
        )?.let(ComponentName::unflattenFromString)
        val services = context.packageManager.queryIntentServices(
            Intent(RecognitionService.SERVICE_INTERFACE),
            PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
        )
        // 不把录音交给用户没有配置过的任意第三方识别服务。
        if (configured == null || configured.packageName == context.packageName) return null
        if (configured == vivoCopilotRecognizer) {
            val version = runCatching {
                context.packageManager.getPackageInfo(configured.packageName, PackageManager.PackageInfoFlags.of(0)).longVersionCode
            }.getOrNull()
            if (isKnownStub(configured, version)) return null
        }
        return selectExternalService(services, context.packageName, configured)?.takeIf { it == configured }
    }

    private val vivoCopilotRecognizer = ComponentName(
        "com.vivo.ai.copilot", "com.vivo.ai.copilot.framework.wakeup.CopilotRecognitionService",
    )

    // 已核对 7.5.1.3：公开 RecognitionService 不执行识别，也不发任何回调。
    internal fun isKnownStub(component: ComponentName, version: Long?): Boolean =
        component == vivoCopilotRecognizer && version == 7050103L

    internal fun selectExternalService(
        services: List<ResolveInfo>,
        ownPackage: String,
        configured: ComponentName?,
    ): ComponentName? = resolveExternalServiceOrder(services, ownPackage, configured).firstOrNull()

    internal fun resolveExternalServiceOrder(
        services: List<ResolveInfo>,
        ownPackage: String,
        configured: ComponentName?,
    ): List<ComponentName> {
        if (configured == null) return emptyList()
        return services.asSequence()
            .mapNotNull { it.serviceInfo }
            .filter {
                it.packageName != ownPackage && it.exported && it.enabled &&
                    it.applicationInfo?.enabled != false
            }
            .filter {
                val component = ComponentName(it.packageName, it.name)
                component == configured ||
                    it.permission == BIND_RECOGNITION_SERVICE
            }
            .sortedWith(
                compareByDescending<android.content.pm.ServiceInfo> {
                    ComponentName(it.packageName, it.name) == configured
                }.thenByDescending {
                    (it.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
                },
            )
            .map { ComponentName(it.packageName, it.name) }
            .toList()
    }

    private const val VOICE_RECOGNITION_SERVICE = "voice_recognition_service"

    /**
     * 系统语音诊断：只做能力检查，不录音、不发送、不持久化。
     * - services: 本机所有可被外部绑定的 RecognitionService（含默认服务标记）。
     * - defaultService: 设置里 `voice_recognition_service` 指向的组件，可能未安装。
     * - onDeviceAvailable: SpeechRecognizer.isOnDeviceRecognitionAvailable 的真实返回，
     *   仅表示系统能力，不代表实测识别成功。
     */
    data class SystemVoiceDiagnostics(
        val services: List<ResolveInfo>,
        val defaultService: ComponentName?,
        val onDeviceAvailable: Boolean,
    )

    fun readDiagnostics(context: Context): SystemVoiceDiagnostics {
        val appContext = context.applicationContext
        val configured = Settings.Secure.getString(
            appContext.contentResolver,
            VOICE_RECOGNITION_SERVICE,
        )?.let(ComponentName::unflattenFromString)
        val services = runCatching {
            appContext.packageManager.queryIntentServices(
                Intent(RecognitionService.SERVICE_INTERFACE),
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
        }.getOrDefault(emptyList())
        val onDevice = runCatching {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        }.getOrDefault(false)
        return SystemVoiceDiagnostics(services, configured, onDevice)
    }

    fun resolveServiceLabel(context: Context, info: ResolveInfo): String {
        val pm = context.packageManager
        val appLabel = runCatching { info.loadLabel(pm).toString() }.getOrNull().orEmpty()
        val service = info.serviceInfo
        val title = appLabel.ifBlank { service?.name.orEmpty() }
        val pkg = service?.packageName.orEmpty()
        return if (pkg.isBlank()) title else "$title ($pkg)"
    }
}
