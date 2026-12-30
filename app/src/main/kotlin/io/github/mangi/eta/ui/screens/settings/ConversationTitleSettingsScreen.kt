package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ConversationTitleSettings
import io.github.mangi.eta.data.model.InputPredictionSettings
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun ConversationTitleSettingsScreen(
    onBack: () -> Unit,
) {
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val titleSettings by RuntimeConfigRepository.conversationTitleSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = ConversationTitleSettings())

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
    }

    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }
    ConversationModelSettingsScreen(
        onBack = onBack,
        pickerState = pickerState,
        providers = providers,
        enabled = titleSettings.enabled,
        modelId = titleSettings.modelId,
        effort = titleSettings.resolvedReasoningEffort,
        pageTitle = stringResource(R.string.conversation_title_settings_title),
        enabledTitle = stringResource(R.string.conversation_title_settings_enabled),
        modelTitle = stringResource(R.string.conversation_title_settings_model),
        automaticEffortLabel = stringResource(R.string.conversation_title_settings_reasoning_auto_minimal),
        noteText = stringResource(R.string.conversation_title_settings_note),
    ) { enabled, modelId, effort ->
        RuntimeConfigRepository.setConversationTitleSettings(
            titleSettings.copy(enabled = enabled, modelId = modelId, reasoningEffort = effort?.wireValue),
        )
    }
}

@Composable
internal fun InputPredictionSettingsScreen(
    pickerState: AgentModelPickerUiState,
    onBack: () -> Unit,
) {
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by RuntimeConfigRepository.inputPredictionSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = InputPredictionSettings())
    ConversationModelSettingsScreen(
        onBack = onBack,
        pickerState = pickerState,
        providers = providers,
        enabled = settings.enabled,
        modelId = settings.modelId,
        effort = settings.resolvedReasoningEffort,
        pageTitle = stringResource(R.string.input_prediction_title),
        enabledTitle = stringResource(R.string.input_prediction_enabled),
        modelTitle = stringResource(R.string.input_prediction_model),
        automaticEffortLabel = stringResource(R.string.input_prediction_follow_conversation),
        noteText = stringResource(R.string.input_prediction_note),
        preserveEffortOnModelChange = true,
    ) { enabled, modelId, effort ->
        RuntimeConfigRepository.setInputPredictionSettings(
            settings.copy(enabled = enabled, modelId = modelId, reasoningEffort = effort?.wireValue),
        )
    }
}

@Composable
private fun ConversationModelSettingsScreen(
    onBack: () -> Unit,
    pickerState: AgentModelPickerUiState,
    providers: List<ProviderSetting>,
    enabled: Boolean,
    modelId: String?,
    effort: ReasoningEffort?,
    pageTitle: String,
    enabledTitle: String,
    modelTitle: String,
    automaticEffortLabel: String,
    noteText: String,
    preserveEffortOnModelChange: Boolean = false,
    onChange: suspend (Boolean, String?, ReasoningEffort?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val primaryModelId = pickerState.selectedModel?.id
    val resolvedCustom = remember(providers, modelId) {
        providers.enabledModel(modelId)
    }
    val primaryModelName = pickerState.selectedModel?.displayName
    val followTitle = stringResource(R.string.conversation_title_settings_follow_conversation)
    val followSubtitle = primaryModelName?.let {
        stringResource(R.string.conversation_title_settings_follow_conversation_with_name, it)
    } ?: stringResource(R.string.conversation_title_settings_follow_conversation_hint)
    val modelSummary = when {
        resolvedCustom != null -> "${resolvedCustom.provider.name} / ${resolvedCustom.model.displayName}"
        !primaryModelName.isNullOrBlank() ->
            stringResource(R.string.conversation_title_settings_follow_conversation_with_name, primaryModelName)
        else -> followTitle
    }

    val effectiveCapabilities = remember(providers, resolvedCustom, primaryModelId) {
        val target = resolvedCustom ?: providers.enabledModel(primaryModelId)
        target?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
    }
    val effortOptions = remember(effectiveCapabilities) {
        val efforts = effectiveCapabilities?.selectableEfforts.orEmpty()
        listOf<ReasoningEffort?>(null) + efforts
    }
    val providerDefaultLabel = stringResource(R.string.conversation_title_settings_reasoning_provider_default)
    val effortLabels = remember(effortOptions, automaticEffortLabel, providerDefaultLabel) {
        effortOptions.map { option ->
            when (option) {
                null -> automaticEffortLabel
                ReasoningEffort.DEFAULT -> providerDefaultLabel
                else -> option.displayName
            }
        }
    }
    val displayedEffort = if (preserveEffortOnModelChange && effort != null) {
        effectiveCapabilities?.normalize(effort)
    } else effort
    val selectedEffortIndex = effortOptions.indexOf(displayedEffort).coerceAtLeast(0)

    var showModelSheet by remember { mutableStateOf(false) }

    fun selectModel(nextId: String?) {
        showModelSheet = false
        if (preserveEffortOnModelChange) {
            if (nextId != modelId) scope.launch { onChange(enabled, nextId, effort) }
            return
        }
        val nextTarget = providers.enabledModel(nextId) ?: providers.enabledModel(primaryModelId)
        val nextCapabilities = nextTarget?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
        val nextEffort = effort?.takeIf { it in nextCapabilities?.selectableEfforts.orEmpty() }
        scope.launch { onChange(enabled, nextId, nextEffort) }
    }

    val groupTitle = stringResource(R.string.conversation_title_settings_group)
    val effortTitle = stringResource(R.string.conversation_title_settings_reasoning_effort)
    val unsupportedSummary = stringResource(R.string.conversation_title_settings_reasoning_unsupported)

    ScaffoldPage(
        title = pageTitle,
        onBack = onBack,
        overlay = {
            GlassBottomSheet(
                show = showModelSheet,
                backdrop = currentGlassOverlayBackdrop(),
                progressiveBlur = false,
                title = modelTitle,
                onDismissRequest = { showModelSheet = false },
                insideMargin = DpSize(0.dp, 0.dp),
            ) { _ ->
                OptionalModelPickerContent(
                    pickerState = pickerState,
                    selectedSecondaryModelId = resolvedCustom?.model?.id,
                    followTitle = followTitle,
                    followSubtitle = followSubtitle,
                    onSelectModel = ::selectModel,
                )
            }
        },
    ) {
        item(key = "conversation_model_settings_group") {
            SmallTitle(groupTitle)
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = enabledTitle,
                    checked = enabled,
                    onCheckedChange = { checked -> scope.launch { onChange(checked, modelId, effort) } },
                )
                ArrowPreference(
                    title = modelTitle,
                    summary = modelSummary,
                    enabled = enabled,
                    onClick = { showModelSheet = true },
                )
                if (effortOptions.size > 1) {
                    GlassDropdownPreference(
                        title = effortTitle,
                        items = effortLabels,
                        selectedIndex = selectedEffortIndex,
                        backdrop = currentGlassOverlayBackdrop(),
                        enabled = enabled,
                        onSelectedIndexChange = { index ->
                            val chosen = effortOptions.getOrNull(index)
                            scope.launch { onChange(enabled, modelId, chosen) }
                        },
                    )
                } else {
                    BasicComponent(
                        title = effortTitle,
                        summary = unsupportedSummary,
                        enabled = false,
                    )
                }
            }
            FooterHint(text = noteText)
        }
    }
}
