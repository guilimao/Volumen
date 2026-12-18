package dev.volumen.android.ui.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class LibraryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DownloadRepository,
    private val conversionRepository: MediaConversionRepository,
) : ViewModel() {
    val completed: StateFlow<List<DownloadTask>> = repository.observeTasks()
        .map { tasks ->
            tasks.filter { it.status == DownloadStatus.COMPLETED }
                .map { it.withLegacyOutput() }
                .map { LibraryMediaResolver.resolveTask(context, it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val conversionState = conversionRepository.state

    fun delete(taskId: String) {
        viewModelScope.launch { repository.delete(taskId) }
    }

    fun convert(task: DownloadTask, output: DownloadOutput, action: ConversionAction, config: ConversionConfig) {
        viewModelScope.launch {
            runCatching { conversionRepository.convert(task, output, action, config) }
        }
    }

    fun cancelConversion() {
        conversionRepository.cancel()
    }
}
