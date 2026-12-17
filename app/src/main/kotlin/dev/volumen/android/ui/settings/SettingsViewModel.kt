package dev.volumen.android.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.volumen.android.update.RuntimeUpdateScheduler
import dev.volumen.data.settings.AppSettings
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.QualityMode
import dev.volumen.model.RuntimeUpdateState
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
) : ViewModel() {
    val settings: StateFlow<AppSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())
    val updateState: StateFlow<RuntimeUpdateState> = runtimeManager.state
    val runtimeVersion = runtimeManager.activeVersion

    fun checkForUpdate() {
        viewModelScope.launch { runtimeManager.checkForUpdate() }
    }

    fun installUpdate() {
        val release = (runtimeManager.state.value as? RuntimeUpdateState.Available)?.release ?: return
        viewModelScope.launch { runtimeManager.update(release) }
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
}
