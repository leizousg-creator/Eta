package io.github.mangi.eta.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.mind.MindSettings
import io.github.mangi.eta.data.model.AgentApprovalSettings
import io.github.mangi.eta.data.model.AgentRetrySettings
import io.github.mangi.eta.data.model.OutboundRewriteSettings
import io.github.mangi.eta.data.model.AppearanceAccentColor
import io.github.mangi.eta.data.model.AppearancePaletteStyle
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.data.model.AssistantOverlaySettings
import io.github.mangi.eta.data.model.ConversationTitleSettings
import io.github.mangi.eta.data.model.DEFAULT_APPEARANCE_DENSITY_SCALE
import io.github.mangi.eta.data.model.ImageGenSettings
import io.github.mangi.eta.data.model.InputPredictionSettings
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.StartupConversationMode
import io.github.mangi.eta.data.model.SubagentSettings
import io.github.mangi.eta.data.model.WebToolsSettings
import io.github.mangi.eta.data.model.normalizeAppearanceDensityScale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import io.github.mangi.eta.data.model.Settings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal object SettingsDataStore {
    private val SPEECH_SETTINGS = stringPreferencesKey("speech_settings_v1")
    private val WEB_TOOLS_SETTINGS = stringPreferencesKey("web_tools_settings_v1")
    private val IMAGE_GEN_SETTINGS = stringPreferencesKey("image_gen_settings_v1")
    private val SUBAGENT_SETTINGS = stringPreferencesKey("subagent_settings_v1")
    private val CONVERSATION_TITLE_SETTINGS = stringPreferencesKey("conversation_title_settings_v1")
    private val INPUT_PREDICTION_SETTINGS = stringPreferencesKey("input_prediction_settings_v1")
    private val ASSISTANT_OVERLAY_SETTINGS = stringPreferencesKey("assistant_overlay_settings_v1")
    private val MIND_SETTINGS = stringPreferencesKey("mind_settings_v1")
    private val speechJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    fun speechSettingsFlow(): Flow<SpeechSettings> {
        ensureInitialized()
        return dataStore.data.map { prefs ->
            prefs[SPEECH_SETTINGS]?.let { speechJson.decodeFromString<SpeechSettings>(it) }
                ?: SpeechSettings()
        }
    }

    suspend fun speechSettings() = speechSettingsFlow().first()

    suspend fun setSpeechSettings(settings: SpeechSettings) {
        ensureInitialized()
        dataStore.edit { it[SPEECH_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun webToolsSettingsFlow(): Flow<WebToolsSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[WEB_TOOLS_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<WebToolsSettings>(raw) }.getOrNull()
                } ?: WebToolsSettings()
            }
    }

    suspend fun webToolsSettings(): WebToolsSettings = webToolsSettingsFlow().first()

    suspend fun setWebToolsSettings(settings: WebToolsSettings) {
        ensureInitialized()
        dataStore.edit { it[WEB_TOOLS_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun imageGenSettingsFlow(): Flow<ImageGenSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[IMAGE_GEN_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<ImageGenSettings>(raw) }.getOrNull()
                } ?: ImageGenSettings()
            }
    }

    suspend fun imageGenSettings(): ImageGenSettings = imageGenSettingsFlow().first()

    suspend fun setImageGenSettings(settings: ImageGenSettings) {
        ensureInitialized()
        dataStore.edit { it[IMAGE_GEN_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun subagentSettingsFlow(): Flow<SubagentSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[SUBAGENT_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<SubagentSettings>(raw) }.getOrNull()
                } ?: SubagentSettings()
            }
    }

    suspend fun subagentSettings(): SubagentSettings = subagentSettingsFlow().first()

    suspend fun setSubagentSettings(settings: SubagentSettings) {
        ensureInitialized()
        dataStore.edit { it[SUBAGENT_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun conversationTitleSettingsFlow(): Flow<ConversationTitleSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[CONVERSATION_TITLE_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<ConversationTitleSettings>(raw) }.getOrNull()
                } ?: ConversationTitleSettings()
            }
    }

    suspend fun conversationTitleSettings(): ConversationTitleSettings = conversationTitleSettingsFlow().first()

    suspend fun setConversationTitleSettings(settings: ConversationTitleSettings) {
        ensureInitialized()
        dataStore.edit { it[CONVERSATION_TITLE_SETTINGS] = speechJson.encodeToString(settings) }
    }
    fun inputPredictionSettingsFlow(): Flow<InputPredictionSettings> {
        ensureInitialized()
        return dataStore.data
            .map { prefs ->
                try {
                    val raw = prefs[INPUT_PREDICTION_SETTINGS] ?: return@map InputPredictionSettings()
                    // 仅首次使用时默认开启。已保存的开关必须是布尔值，避免容错解码意外发起计费请求。
                    val value = speechJson.parseToJsonElement(raw)
                    val enabled = (value as? JsonObject)?.get("enabled")
                    if (enabled != JsonPrimitive(true) && enabled != JsonPrimitive(false)) {
                        throw SerializationException("Invalid input prediction switch")
                    }
                    speechJson.decodeFromJsonElement<InputPredictionSettings>(value)
                } catch (cause: Exception) {
                    if (cause !is SerializationException && cause !is ClassCastException) throw cause
                    AndroidAgentLogger.warnThrottled("input_prediction_settings_invalid") {
                        "Invalid input prediction settings"
                    }
                    InputPredictionSettings(enabled = false)
                }
            }
            .catch { cause ->
                if (cause !is IOException) throw cause
                AndroidAgentLogger.warnThrottled("input_prediction_settings_read_failed") {
                    "Failed to read input prediction settings"
                }
                emit(InputPredictionSettings(enabled = false))
            }
    }

    suspend fun setInputPredictionSettings(settings: InputPredictionSettings) {
        ensureInitialized()
        dataStore.edit { it[INPUT_PREDICTION_SETTINGS] = speechJson.encodeToString(settings) }
    }


    fun assistantOverlaySettingsFlow(): Flow<AssistantOverlaySettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[ASSISTANT_OVERLAY_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<AssistantOverlaySettings>(raw) }.getOrNull()
                } ?: AssistantOverlaySettings()
            }
    }

    suspend fun assistantOverlaySettings(): AssistantOverlaySettings = assistantOverlaySettingsFlow().first()

    suspend fun setAssistantOverlaySettings(settings: AssistantOverlaySettings) {
        ensureInitialized()
        dataStore.edit { it[ASSISTANT_OVERLAY_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun mindSettingsFlow(): Flow<MindSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[MIND_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<MindSettings>(raw) }.getOrNull()
                } ?: defaultMindSettingsFromPrefs()
            }
    }

    suspend fun mindSettings(): MindSettings = mindSettingsFlow().first()

    suspend fun setMindSettings(settings: MindSettings) {
        ensureInitialized()
        val normalized = normalizeMindSettings(settings)
        dataStore.edit { it[MIND_SETTINGS] = speechJson.encodeToString(normalized) }
        syncMindSettingsToPrefs(normalized)
    }

    suspend fun updateMindSettings(transform: (MindSettings) -> MindSettings): MindSettings {
        ensureInitialized()
        var resolved = defaultMindSettingsFromPrefs()
        dataStore.edit { prefs ->
            val current = prefs[MIND_SETTINGS]?.let { raw ->
                runCatching { speechJson.decodeFromString<MindSettings>(raw) }.getOrNull()
            } ?: defaultMindSettingsFromPrefs()
            resolved = normalizeMindSettings(transform(current))
            prefs[MIND_SETTINGS] = speechJson.encodeToString(resolved)
        }
        syncMindSettingsToPrefs(resolved)
        return resolved
    }

    private fun defaultMindSettingsFromPrefs(): MindSettings = MindSettings(
        enabled = Prefs.isMindEnabled(),
        multiSourceDigestEnabled = Prefs.isMindMultiSourceEnabled(),
        proactiveNotificationsEnabled = Prefs.isMindProactiveNotificationsEnabled(),
        excludedPackages = Prefs.mindExcludedPackages(),
    )

    suspend fun setMindEnabled(enabled: Boolean) {
        updateMindSettings { it.copy(enabled = enabled) }
    }

    suspend fun setMindMultiSourceEnabled(enabled: Boolean) {
        updateMindSettings { it.copy(multiSourceDigestEnabled = enabled) }
    }

    suspend fun setMindProactiveNotificationsEnabled(enabled: Boolean) {
        updateMindSettings { it.copy(proactiveNotificationsEnabled = enabled) }
    }

    suspend fun setMindExcludedPackages(excludedPackages: Set<String>) {
        updateMindSettings { it.copy(excludedPackages = excludedPackages) }
    }

    private fun normalizeMindSettings(settings: MindSettings): MindSettings = settings.copy(
        excludedPackages = settings.excludedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet(),
        triageModelId = settings.triageModelId?.trim()?.takeIf { it.isNotEmpty() },
        dailyTokenBudget = settings.effectiveDailyTokenBudget,
    )

    private fun syncMindSettingsToPrefs(settings: MindSettings) {
        Prefs.syncMindPreferences(
            enabled = settings.enabled,
            multiSourceEnabled = settings.multiSourceDigestEnabled,
            proactiveNotificationsEnabled = settings.proactiveNotificationsEnabled,
            excludedPackages = settings.excludedPackages,
        )
    }

    private const val STORE_NAME = "eta_settings"

    private val SELECTED_PROVIDER_ID = stringPreferencesKey("selected_provider_id")
    private val SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
    private val OFFICIAL_MODEL_CATALOG_REVISION = intPreferencesKey("official_model_catalog_revision")
    private val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
    private val STARTUP_CONVERSATION_MODE = stringPreferencesKey("startup_conversation_mode")
    private val LINUX_DISTRIBUTION = stringPreferencesKey("linux_distribution")
    private val APPEARANCE_THEME_MODE = stringPreferencesKey("appearance_theme_mode")
    private val APPEARANCE_MONET_ENABLED = booleanPreferencesKey("appearance_monet_enabled")
    private val APPEARANCE_PALETTE_STYLE = stringPreferencesKey("appearance_palette_style")
    private val APPEARANCE_ACCENT_COLOR = stringPreferencesKey("appearance_accent_color")
    private val APPEARANCE_PURE_BLACK_ENABLED = booleanPreferencesKey("appearance_pure_black_enabled")
    private val APPEARANCE_PROGRESSIVE_BLUR_ENABLED =
        booleanPreferencesKey("appearance_progressive_blur_enabled")
    private val APPEARANCE_SHOW_MESSAGE_TIMESTAMP = booleanPreferencesKey("appearance_show_message_timestamp")
    private val APPEARANCE_SWIPE_DISMISS_ENABLED =
        booleanPreferencesKey("appearance_swipe_dismiss_enabled")
    private val APPEARANCE_PREDICTIVE_BACK_ENABLED =
        booleanPreferencesKey("appearance_predictive_back_enabled")
    private val APPEARANCE_DENSITY_SCALE =
        floatPreferencesKey("appearance_density_scale")
    private const val SELECTED_MODEL_BY_PROVIDER_PREFIX = "selected_model_id_by_provider."

    private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)

    @Volatile
    private lateinit var dataStore: DataStore<Preferences>

    @Volatile
    private var cachedSettings: Settings? = null

    fun init(context: Context) {
        if (!::dataStore.isInitialized) {
            dataStore = context.applicationContext.dataStore
        }
    }

    fun cachedSettingsOrNull(): Settings? = cachedSettings

    fun settingsFlow(): Flow<Settings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw cause
                }
            }
            .map { preferences -> preferences.toSettings().also { cachedSettings = it } }
    }

    suspend fun settings(): Settings = settingsFlow().first()

    suspend fun officialModelCatalogRevision(): Int {
        ensureInitialized()
        return dataStore.data.first()[OFFICIAL_MODEL_CATALOG_REVISION] ?: 0
    }

    suspend fun setOfficialModelCatalogRevision(revision: Int) {
        ensureInitialized()
        dataStore.edit { preferences ->
            preferences[OFFICIAL_MODEL_CATALOG_REVISION] = revision
        }
    }

    suspend fun updateSettings(transform: (Settings) -> Settings) {
        ensureInitialized()
        dataStore.edit { prefs ->
            val current = prefs.toSettings()
            val updated = transform(current)
            prefs.putOrRemove(SELECTED_PROVIDER_ID, updated.selectedProviderId)
            prefs.putOrRemove(SELECTED_MODEL_ID, updated.selectedModelId)
            prefs[MEMORY_ENABLED] = updated.memoryEnabled
            prefs[STARTUP_CONVERSATION_MODE] = updated.startupConversationMode.persistedValue
            prefs.putAppearance(updated.appearance)
        }
    }

    fun selectedProviderIdFlow(): Flow<String?> =
        settingsFlow().map { it.selectedProviderId }

    fun selectedModelIdFlow(): Flow<String?> =
        settingsFlow().map { it.selectedModelId }

    suspend fun selectedModelIdForProvider(providerId: String): String? {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw cause
                }
            }
            .map { prefs -> prefs[selectedModelByProviderKey(providerId)] }
            .first()
    }

    fun memoryEnabledFlow(): Flow<Boolean> =
        settingsFlow().map { it.memoryEnabled }

    fun startupConversationModeFlow(): Flow<StartupConversationMode> =
        settingsFlow().map { it.startupConversationMode }

    fun linuxDistributionFlow(): Flow<String?> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { preferences -> preferences[LINUX_DISTRIBUTION] }
    }

    fun linuxBackendFlow(distribution: String): Flow<String?> {
        ensureInitialized()
        return dataStore.data.catch { cause ->
            if (cause is IOException) emit(emptyPreferences()) else throw cause
        }.map { it[stringPreferencesKey("linux_backend.$distribution")] }
    }

    suspend fun setLinuxBackend(distribution: String, backend: String?) {
        ensureInitialized()
        dataStore.edit { preferences ->
            val key = stringPreferencesKey("linux_backend.$distribution")
            if (backend == null) preferences.remove(key) else preferences[key] = backend
        }
    }

    fun appearanceSettingsFlow(): Flow<AppearanceSettings> =
        settingsFlow().map { it.appearance }

    suspend fun setSelectedProviderId(id: String?) {
        updateSettings { it.copy(selectedProviderId = id) }
    }

    suspend fun setSelectedModelId(id: String?) {
        updateSettings { it.copy(selectedModelId = id) }
    }

    suspend fun setSelection(providerId: String?, modelId: String?) {
        ensureInitialized()
        dataStore.edit { prefs ->
            val previousProviderId = prefs[SELECTED_PROVIDER_ID]
            val previousModelId = prefs[SELECTED_MODEL_ID]
            if (previousProviderId != null && previousModelId != null) {
                prefs[selectedModelByProviderKey(previousProviderId)] = previousModelId
            }

            prefs.putOrRemove(SELECTED_PROVIDER_ID, providerId)
            prefs.putOrRemove(SELECTED_MODEL_ID, modelId)
            if (providerId != null && modelId != null) {
                prefs[selectedModelByProviderKey(providerId)] = modelId
            }
        }
    }

    suspend fun clearSelectedModelIdForProvider(providerId: String) {
        ensureInitialized()
        dataStore.edit { prefs ->
            prefs.remove(selectedModelByProviderKey(providerId))
        }
    }

    suspend fun setMemoryEnabled(enabled: Boolean) {
        updateSettings { it.copy(memoryEnabled = enabled) }
    }

    suspend fun setStartupConversationMode(mode: StartupConversationMode) {
        updateSettings { it.copy(startupConversationMode = mode) }
    }

    suspend fun setLinuxDistribution(value: String?) {
        ensureInitialized()
        dataStore.edit { preferences -> preferences.putOrRemove(LINUX_DISTRIBUTION, value) }
    }

    suspend fun setAppearanceSettings(settings: AppearanceSettings) {
        updateSettings { it.copy(appearance = settings) }
    }

    suspend fun updateAppearanceSettings(transform: (AppearanceSettings) -> AppearanceSettings) {
        updateSettings { settings ->
            settings.copy(appearance = transform(settings.appearance))
        }
    }

    private fun ensureInitialized() {
        check(::dataStore.isInitialized) {
            "SettingsDataStore.init(context) must be called in Application.onCreate()"
        }
    }

    private fun selectedModelByProviderKey(providerId: String): Preferences.Key<String> =
        stringPreferencesKey("$SELECTED_MODEL_BY_PROVIDER_PREFIX$providerId")

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value.isNullOrBlank()) {
            remove(key)
        } else {
            this[key] = value
        }
    }

    private fun Preferences.toSettings(): Settings = Settings(
        selectedProviderId = this[SELECTED_PROVIDER_ID],
        selectedModelId = this[SELECTED_MODEL_ID],
        memoryEnabled = this[MEMORY_ENABLED] ?: true,
        startupConversationMode = StartupConversationMode.fromPersistedValue(
            this[STARTUP_CONVERSATION_MODE],
        ),
        appearance = AppearanceSettings(
            themeMode = AppearanceThemeMode.fromPersistedValue(this[APPEARANCE_THEME_MODE]),
            monetEnabled = this[APPEARANCE_MONET_ENABLED] ?: false,
            paletteStyle = AppearancePaletteStyle.fromPersistedValue(this[APPEARANCE_PALETTE_STYLE]),
            accentColor = AppearanceAccentColor.fromPersistedValue(this[APPEARANCE_ACCENT_COLOR]),
            pureBlackEnabled = this[APPEARANCE_PURE_BLACK_ENABLED] ?: false,
            progressiveBlurEnabled = this[APPEARANCE_PROGRESSIVE_BLUR_ENABLED] ?: true,
            showMessageTimestamp = this[APPEARANCE_SHOW_MESSAGE_TIMESTAMP] ?: true,
            swipeDismissEnabled = this[APPEARANCE_SWIPE_DISMISS_ENABLED] ?: true,
            predictiveBackEnabled = this[APPEARANCE_PREDICTIVE_BACK_ENABLED] ?: true,
            densityScale = normalizeAppearanceDensityScale(
                this[APPEARANCE_DENSITY_SCALE] ?: DEFAULT_APPEARANCE_DENSITY_SCALE,
            ),
        ),
    )

    private fun MutablePreferences.putAppearance(settings: AppearanceSettings) {
        this[APPEARANCE_THEME_MODE] = settings.themeMode.persistedValue
        this[APPEARANCE_MONET_ENABLED] = settings.monetEnabled
        this[APPEARANCE_PALETTE_STYLE] = settings.paletteStyle.persistedValue
        this[APPEARANCE_ACCENT_COLOR] = settings.accentColor.persistedValue
        this[APPEARANCE_PURE_BLACK_ENABLED] = settings.pureBlackEnabled
        this[APPEARANCE_PROGRESSIVE_BLUR_ENABLED] = settings.progressiveBlurEnabled
        this[APPEARANCE_SHOW_MESSAGE_TIMESTAMP] = settings.showMessageTimestamp
        this[APPEARANCE_SWIPE_DISMISS_ENABLED] = settings.swipeDismissEnabled
        this[APPEARANCE_PREDICTIVE_BACK_ENABLED] = settings.predictiveBackEnabled
        this[APPEARANCE_DENSITY_SCALE] = normalizeAppearanceDensityScale(settings.densityScale)
    }
    private val AGENT_APPROVAL_SETTINGS = stringPreferencesKey("agent_approval_settings_v1")

    // ETA-FORK: 操作审批档位（完全允许 / 自动审批 / 每次询问）
    fun agentApprovalFlow(): Flow<AgentApprovalSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[AGENT_APPROVAL_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<AgentApprovalSettings>(raw) }.getOrNull()
                }?.normalized() ?: AgentApprovalSettings()
            }
    }

    suspend fun agentApproval(): AgentApprovalSettings = agentApprovalFlow().first()

    suspend fun setAgentApproval(settings: AgentApprovalSettings) {
        ensureInitialized()
        dataStore.edit { it[AGENT_APPROVAL_SETTINGS] = speechJson.encodeToString(settings.normalized()) }
    }

    private val AGENT_RETRY_SETTINGS = stringPreferencesKey("agent_retry_settings_v1")

    private val OUTBOUND_REWRITE_SETTINGS = stringPreferencesKey("outbound_rewrite_settings_v1")

    // ETA-FORK: 出站改写（发送前把正文里的词按规则替换，只改递给模型的那份）
    fun outboundRewriteFlow(): Flow<OutboundRewriteSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[OUTBOUND_REWRITE_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<OutboundRewriteSettings>(raw) }.getOrNull()
                }?.normalized() ?: OutboundRewriteSettings()
            }
    }

    suspend fun outboundRewrite(): OutboundRewriteSettings = outboundRewriteFlow().first()

    suspend fun setOutboundRewrite(settings: OutboundRewriteSettings) {
        ensureInitialized()
        dataStore.edit {
            it[OUTBOUND_REWRITE_SETTINGS] = speechJson.encodeToString(settings.normalized())
        }
    }

    // ETA-FORK: 模型请求重试预算（次数 + 退避基数）
    fun agentRetryFlow(): Flow<AgentRetrySettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[AGENT_RETRY_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<AgentRetrySettings>(raw) }.getOrNull()
                }?.normalized() ?: AgentRetrySettings()
            }
    }

    suspend fun agentRetry(): AgentRetrySettings = agentRetryFlow().first()

    suspend fun setAgentRetry(settings: AgentRetrySettings) {
        ensureInitialized()
        dataStore.edit { it[AGENT_RETRY_SETTINGS] = speechJson.encodeToString(settings.normalized()) }
    }

}
