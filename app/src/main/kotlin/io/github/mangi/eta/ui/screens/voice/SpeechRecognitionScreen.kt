package io.github.mangi.eta.ui.screens.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import android.content.ComponentName
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.validateSpeechSettings
import io.github.mangi.eta.agent.voice.asr.SystemSpeechRecognizer
import io.github.mangi.eta.agent.voice.asr.SystemVoiceDiagnosticsController
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.SpeechLifecycle
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberSpeechPermission
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SpeechRecognitionScreen(onBack: () -> Unit, onOpenOss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SpeechSettingsStore(context, scope) }
    // 系统语音诊断独立于云测试：共用麦克风时先停对方，二者不能同时录音。
    val diagnostics = remember(context, scope) { SystemVoiceDiagnosticsController(context, scope) }
    SpeechLifecycle {
        diagnostics.stop()
        store.stop()
    }
    val settings = store.settings
    val capabilities = SpeechModelCatalog.asrCapabilities(settings.asr)
    val asrLabels = AsrProvider.entries.map { it.label() }
    val asrNoteRes = when (settings.asr) {
        AsrProvider.PHONE_NATIVE -> R.string.speech_asr_note_system
        AsrProvider.QWEN_REALTIME, AsrProvider.DOUBAO -> R.string.speech_asr_note_streaming
        AsrProvider.QWEN_FLASH -> R.string.speech_asr_note_flash
        AsrProvider.QWEN_FILE -> R.string.speech_asr_note_file
        AsrProvider.MIMO -> R.string.speech_asr_note_mimo
        AsrProvider.DEEPSEEK -> R.string.speech_asr_note_deepseek
        AsrProvider.OPENAI_COMPATIBLE -> R.string.speech_asr_note_openai
    }

    ScaffoldPage(
        title = stringResource(R.string.speech_recognition_title),
        onBack = onBack,
        modifier = Modifier.imePadding(),
    ) {
        if (!store.loaded) {
            item(key = "loading") { SpeechLoadingState(store.message) }
            return@ScaffoldPage
        }
        item(key = "recognition_enabled") {
            SpeechGroupCard {
                SwitchPreference(
                    title = stringResource(R.string.speech_recognition_enabled),
                    checked = settings.recognitionEnabled,
                    onCheckedChange = { store.edit(settings.copy(recognitionEnabled = it)) },
                )
            }
        }
        if (settings.recognitionEnabled) {
            item(key = "service") {
                Column {
                    SpeechGroupCard(title = stringResource(R.string.speech_group_service)) {
                        GlassDropdownPreference(
                            title = stringResource(R.string.speech_service_and_model),
                            items = asrLabels,
                            selectedIndex = settings.asr.ordinal,
                            backdrop = currentGlassOverlayBackdrop(),
                            onSelectedIndexChange = { index ->
                                AsrProvider.entries.getOrNull(index)?.let { store.edit(settings.copy(asr = it)) }
                            },
                        )
                        SpeechAsrModelRow(store)
                    }
                    SpeechNote(stringResource(asrNoteRes))
                }
            }
            item(key = "connection") {
                SpeechConnectionSection(store, synthesis = false)
            }
            if (capabilities.supportsQwenLanguage) {
                item(key = "language") {
                    SpeechGroupCard {
                        SpeechFieldColumn {
                            SettingsTextField(
                                label = stringResource(R.string.speech_language_hint),
                                value = settings.language,
                                onChange = { store.edit(settings.copy(language = it.trim())) },
                            )
                        }
                    }
                }
            }
            if (capabilities.supportsOpenAiLanguage) {
                item(key = "openai_language") {
                    SpeechGroupCard {
                        SpeechFieldColumn {
                            SettingsTextField(
                                label = stringResource(R.string.speech_language_hint),
                                value = settings.openaiAsr.language,
                                onChange = {
                                    store.edit(settings.copy(openaiAsr = settings.openaiAsr.copy(language = it.trim())))
                                },
                            )
                        }
                    }
                }
            }
            item(key = "result") {
                SpeechResultSection(store, streaming = capabilities.streaming)
            }
            if (capabilities.requiresOss) {
                item(key = "oss") {
                    SpeechGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.speech_oss_title),
                            summary = settings.oss.bucket.ifBlank { stringResource(R.string.speech_oss_configure) },
                            onClick = onOpenOss,
                        )
                    }
                }
            }
            item(key = "test") {
                SpeechRecognitionTestSection(store, onCloudStart = { diagnostics.stop() })
            }
            item(key = "system_diag") {
                SystemVoiceDiagnosticsSection(
                    diagnostics = diagnostics,
                    onDiagStart = { if (store.recognition.state.value.active) store.recognition.cancel() },
                )
            }
        } else {
            item(key = "recognition_disabled_note") {
                SpeechNote(stringResource(R.string.speech_recognition_disabled_note))
            }
        }
        item(key = "save") {
            SpeechSaveBlock(store) {
                validateSpeechSettings(
                    store.settings,
                    store.credentials,
                    synthesis = false,
                    hasProviderDeepSeekKey = store.hasProviderDeepSeekKey,
                )
            }
        }
    }
}

@Composable
private fun SpeechResultSection(store: SpeechSettingsStore, streaming: Boolean) {
    val settings = store.settings
    val options = SpeechSettings.AUTO_SEND_SILENCE_OPTIONS
    val optionLabels = options.map { millis ->
        if (millis == 0) {
            stringResource(R.string.speech_auto_send_off)
        } else {
            stringResource(R.string.speech_auto_send_seconds, (millis / 1_000f).toString().removeSuffix(".0"))
        }
    }
    val selectedOptionIndex = options.indexOf(settings.autoSendSilenceMs)
        .takeIf { it >= 0 }
        ?: options.indexOf(SpeechSettings.DEFAULT_AUTO_SEND_SILENCE_MS)

    Column {
        SpeechGroupCard(title = stringResource(R.string.speech_group_result)) {
            if (streaming) {
                GlassDropdownPreference(
                    title = stringResource(R.string.speech_auto_send_title),
                    items = optionLabels,
                    selectedIndex = selectedOptionIndex,
                    backdrop = currentGlassOverlayBackdrop(),
                    onSelectedIndexChange = { index ->
                        options.getOrNull(index)?.let { store.edit(settings.copy(autoSendSilenceMs = it)) }
                    },
                )
            }
            SwitchPreference(
                title = stringResource(R.string.speech_refine_title),
                summary = stringResource(R.string.speech_refine_summary),
                checked = settings.refineTranscript,
                onCheckedChange = { store.edit(settings.copy(refineTranscript = it)) },
            )
        }
        if (streaming) SpeechNote(stringResource(R.string.speech_auto_send_note))
    }
}

@Composable
private fun SpeechRecognitionTestSection(
    store: SpeechSettingsStore,
    onCloudStart: () -> Unit,
) {
    val state by store.recognition.state.collectAsStateWithLifecycle()
    val request = rememberSpeechPermission {
        onCloudStart()
        store.recognition.start(store.settings, store.credentials)
    }
    val summary = state.error
        ?: state.preview.take(200).ifBlank { state.progress }.ifBlank { null }
    val title = stringResource(if (state.active) R.string.speech_test_finish else R.string.speech_test_recognition)

    Column {
        SpeechGroupCard(title = stringResource(R.string.speech_test_recognition)) {
            BasicComponent(
                title = title,
                summary = summary,
                summaryColor = BasicComponentDefaults.summaryColor(
                    color = if (state.error != null) StatusError else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                ),
                enabled = !store.saving,
                onClick = { if (state.active) store.recognition.finish() else request() },
                endActions = if (state.active) {
                    {
                        TextButton(
                            text = stringResource(R.string.action_cancel),
                            onClick = { store.recognition.cancel() },
                            minWidth = 0.dp,
                            minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                } else null,
            )
        }
        SpeechNote(stringResource(R.string.speech_test_note))
    }
}

/**
 * 系统语音识别诊断（仅本机展示）：
 * - 能力检查（外部服务列表、默认服务、设备端引擎 availability）不需要麦克风；
 * - 只有明确点击测试才申请麦克风并启动设备端识别，最长 30 秒；
 * - 结果只保存在内存，不发送、不持久化；离页或应用后台自动停止。
 */
@Composable
private fun SystemVoiceDiagnosticsSection(
    diagnostics: SystemVoiceDiagnosticsController,
    onDiagStart: () -> Unit,
) {
    val context = LocalContext.current
    val snapshot = remember { SystemSpeechRecognizer.readDiagnostics(context) }
    val diagState = diagnostics

    Column {
        SpeechGroupCard(title = stringResource(R.string.speech_diag_group_title)) {
            BasicComponent(
                title = stringResource(R.string.speech_diag_on_device),
                summary = stringResource(
                    if (snapshot.onDeviceAvailable) {
                        R.string.speech_diag_on_device_ok
                    } else {
                        R.string.speech_diag_on_device_missing
                    },
                ),
                enabled = false,
                onClick = {},
            )
            snapshot.services.forEachIndexed { index, info ->
                BasicComponent(
                    title = SystemSpeechRecognizer.resolveServiceLabel(context, info),
                    summary = stringResource(
                        if (info.serviceInfo?.let { ComponentName(it.packageName, it.name) } == snapshot.defaultService) {
                            R.string.speech_diag_service_default
                        } else {
                            R.string.speech_diag_service_available
                        },
                    ),
                    enabled = false,
                    onClick = {},
                )
                if (index == snapshot.services.lastIndex && snapshot.defaultService != null &&
                    snapshot.services.none {
                        it.serviceInfo?.let { s -> ComponentName(s.packageName, s.name) } == snapshot.defaultService
                    }
                ) {
                    BasicComponent(
                        title = snapshot.defaultService.flattenToString(),
                        summary = stringResource(R.string.speech_diag_service_default_missing),
                        summaryColor = BasicComponentDefaults.summaryColor(color = StatusError),
                        enabled = false,
                        onClick = {},
                    )
                }
            }
            if (snapshot.services.isEmpty()) {
                BasicComponent(
                    title = stringResource(R.string.speech_diag_no_service),
                    summary = null,
                    enabled = false,
                    onClick = {},
                )
            }
        }

        SpeechGroupCard(title = stringResource(R.string.speech_diag_test_title)) {
            val running = diagState.active
            val request = rememberSpeechPermission {
                onDiagStart()
                diagState.start()
            }
            BasicComponent(
                title = stringResource(
                    if (running) R.string.speech_diag_test_stop else R.string.speech_diag_test_start,
                ),
                summary = diagState.error
                    ?: diagState.partial
                    ?: diagState.result
                    ?: stringResource(R.string.speech_diag_test_note),
                summaryColor = BasicComponentDefaults.summaryColor(
                    color = if (diagState.error != null) StatusError else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                ),
                onClick = { if (running) diagState.stop() else request() },
                endActions = if (!running) null else {
                    {
                        TextButton(
                            text = stringResource(R.string.action_cancel),
                            onClick = { diagState.stop() },
                            minWidth = 0.dp,
                            minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                },
            )
        }
        SpeechNote(stringResource(R.string.speech_diag_note))
    }
}
