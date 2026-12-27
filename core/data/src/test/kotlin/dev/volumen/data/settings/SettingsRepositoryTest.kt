package dev.volumen.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.volumen.model.QualityMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryTest {
    @Test
    fun `save folder defaults to Volumen`() = runBlocking {
        val repository = SettingsRepository(InMemoryDataStore())

        assertEquals(SaveFolder.DEFAULT_VALUE, repository.settings.first().saveFolder)
    }

    @Test
    fun `save folder is normalized and persisted`() = runBlocking {
        val repository = SettingsRepository(InMemoryDataStore())

        repository.setSaveFolder("  Media\\Clips  ")

        assertEquals("Media/Clips", repository.settings.first().saveFolder)
    }

    @Test
    fun `invalid save folder does not replace persisted value`() = runBlocking {
        val repository = SettingsRepository(InMemoryDataStore())
        repository.setSaveFolder("Media")

        val error = runCatching { repository.setSaveFolder("../Other") }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals("Media", repository.settings.first().saveFolder)
    }

    @Test
    fun `unknown stored quality falls back to compatible`() = runBlocking {
        val store = InMemoryDataStore()
        store.putString("default_quality", "NOT_A_MODE")
        val repository = SettingsRepository(store)

        assertEquals(QualityMode.COMPATIBLE, repository.settings.first().defaultQuality)

        repository.setDefaultQuality(QualityMode.BEST)
        assertEquals(QualityMode.BEST, repository.settings.first().defaultQuality)
    }

    @Test
    fun `invalid stored save folder falls back to the default`() = runBlocking {
        val store = InMemoryDataStore()
        store.putString("save_folder", "../Other")
        val repository = SettingsRepository(store)

        assertEquals(SaveFolder.DEFAULT_VALUE, repository.settings.first().saveFolder)
    }

    private class InMemoryDataStore : DataStore<Preferences> {
        private val preferences = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = preferences

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(preferences.value).also { preferences.value = it }

        suspend fun putString(key: String, value: String) {
            val preferencesKey = stringPreferencesKey(key)
            updateData { current ->
                current.toMutablePreferences().apply { this[preferencesKey] = value }
            }
        }
    }
}
