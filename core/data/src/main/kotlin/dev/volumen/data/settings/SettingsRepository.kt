package dev.volumen.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.volumen.model.QualityMode
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    val settings: Flow<AppSettings> = dataStore.data.map { preferences ->
        AppSettings(
            defaultQuality = preferences[QUALITY]
                ?.let { stored -> QualityMode.entries.firstOrNull { it.name == stored } }
                ?: QualityMode.COMPATIBLE,
            automaticRuntimeUpdates = preferences[AUTO_UPDATE] ?: true,
            runtimeUpdatesOnUnmeteredOnly = preferences[UNMETERED_ONLY] ?: true,
            dynamicColor = preferences[DYNAMIC_COLOR] ?: true,
            saveFolder = preferences[SAVE_FOLDER]?.let { storedFolder ->
                runCatching { SaveFolder.normalize(storedFolder) }.getOrDefault(SaveFolder.DEFAULT_VALUE)
            } ?: SaveFolder.DEFAULT_VALUE,
            activeRuntimeVersion = preferences[ACTIVE_RUNTIME],
        )
    }

    suspend fun setDefaultQuality(mode: QualityMode) {
        dataStore.edit { it[QUALITY] = mode.name }
    }

    suspend fun setAutomaticRuntimeUpdates(enabled: Boolean) {
        dataStore.edit { it[AUTO_UPDATE] = enabled }
    }

    suspend fun setRuntimeUpdatesOnUnmeteredOnly(enabled: Boolean) {
        dataStore.edit { it[UNMETERED_ONLY] = enabled }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[DYNAMIC_COLOR] = enabled }
    }

    suspend fun setSaveFolder(folder: String) {
        val normalizedFolder = SaveFolder.normalize(folder)
        dataStore.edit { it[SAVE_FOLDER] = normalizedFolder }
    }

    suspend fun setActiveRuntimeVersion(version: String?) {
        dataStore.edit { preferences ->
            if (version == null) preferences.remove(ACTIVE_RUNTIME) else preferences[ACTIVE_RUNTIME] = version
        }
    }

    private companion object {
        val QUALITY = stringPreferencesKey("default_quality")
        val AUTO_UPDATE = booleanPreferencesKey("automatic_runtime_updates")
        val UNMETERED_ONLY = booleanPreferencesKey("runtime_updates_unmetered_only")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val SAVE_FOLDER = stringPreferencesKey("save_folder")
        val ACTIVE_RUNTIME = stringPreferencesKey("active_runtime_version")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) {
            context.applicationContext.preferencesDataStoreFile("volumen.preferences_pb")
        }
}

private fun Context.preferencesDataStoreFile(name: String) =
    java.io.File(applicationContext.filesDir, "datastore/$name")
