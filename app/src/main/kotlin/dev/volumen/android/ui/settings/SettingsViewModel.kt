package dev.volumen.android.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.volumen.android.update.RuntimeUpdateScheduler
import dev.volumen.data.settings.AppSettings
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.GalleryDlUpdateState
import dev.volumen.model.GalleryDlVersion
import dev.volumen.model.QualityMode
import dev.volumen.model.RuntimeUpdateState
import dev.volumen.ytdlp.GalleryDlRuntimeManager
import dev.volumen.ytdlp.YtDlpRuntimeManager
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    private val runtimeManager: YtDlpRuntimeManager,
    private val scheduler: RuntimeUpdateScheduler,
    private val galleryDlRuntimeManager: GalleryDlRuntimeManager,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())
    val updateState: StateFlow<RuntimeUpdateState> = runtimeManager.state
    val runtimeVersion = runtimeManager.activeVersion
    val galleryDlUpdateState = galleryDlRuntimeManager.state
    val galleryDlVersion = galleryDlRuntimeManager.activeVersion
    val installedGalleryDlVersions = galleryDlRuntimeManager.installedVersions

    fun checkForUpdate() {
        viewModelScope.launch { runtimeManager.checkForUpdate() }
    }

    fun installUpdate() {
        val release = (runtimeManager.state.value as? RuntimeUpdateState.Available)?.release ?: return
        viewModelScope.launch { runtimeManager.update(release) }
    }

    fun checkGalleryDlUpdate() {
        viewModelScope.launch { galleryDlRuntimeManager.checkForUpdate() }
    }

    fun installGalleryDlUpdate() {
        val release = (galleryDlRuntimeManager.state.value as? GalleryDlUpdateState.Available)?.release ?: return
        viewModelScope.launch { galleryDlRuntimeManager.update(release) }
    }

    fun switchGalleryDlVersion(version: GalleryDlVersion) {
        viewModelScope.launch { galleryDlRuntimeManager.switchTo(version) }
    }

    fun setAutomaticUpdates(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutomaticRuntimeUpdates(enabled)
            scheduler.setAutomatic(enabled, repository.settings.first().runtimeUpdatesOnUnmeteredOnly)
        }
    }

    fun setUnmeteredOnly(enabled: Boolean) {
        viewModelScope.launch {
            repository.setRuntimeUpdatesOnUnmeteredOnly(enabled)
            scheduler.setAutomatic(repository.settings.first().automaticRuntimeUpdates, enabled)
        }
    }

    fun setDefaultQuality(mode: QualityMode) {
        viewModelScope.launch { repository.setDefaultQuality(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { repository.setDynamicColor(enabled) }
    }

    fun setSaveFolder(folder: String) {
        viewModelScope.launch { repository.setSaveFolder(folder) }
    }
}
