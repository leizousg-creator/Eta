package io.github.mangi.eta.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.mangi.eta.data.model.InputPredictionSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsDataStoreTest {
    @Test
    fun predictionDefaultsToEnabledOnlyWhenSettingsAreAbsent() = runBlocking {
        SettingsDataStore.init(RuntimeEnvironment.getApplication())
        val store = ReflectionHelpers.getStaticField<DataStore<Preferences>>(SettingsDataStore::class.java, "dataStore")
        val key = stringPreferencesKey("input_prediction_settings_v1")
        val settings = SettingsDataStore.inputPredictionSettingsFlow()
        val disabled = InputPredictionSettings(enabled = false)
        assertEquals(InputPredictionSettings(enabled = true), settings.first())
        for (raw in listOf("invalid", "[]", "{}", """{"enabled":null}""", """{"enabled":"true"}""")) {
            store.edit { it[key] = raw }
            assertEquals(raw, disabled, settings.first())
        }
        store.edit { it[booleanPreferencesKey(key.name)] = true }
        assertEquals(disabled, settings.first())
        val custom = disabled.copy(modelId = "custom", reasoningEffort = "high")
        SettingsDataStore.setInputPredictionSettings(custom)
        assertEquals(custom, settings.first())
        SettingsDataStore.setInputPredictionSettings(InputPredictionSettings())
        assertEquals(InputPredictionSettings(), settings.first())
    }
}
