package dev.volumen.android.ui.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.converter.MediaMetadata
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

@HiltViewModel
class LibraryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DownloadRepository,
    private val conversionRepository: MediaConversionRepository,
    private val settingsRepository: SettingsRepository,
    private val scanner: MediaLibraryScanner,
) : ViewModel() {
    private val libraryTasks = repository.observeLibraryTasks()
        .map { tasks ->
            tasks.filter { it.status == DownloadStatus.COMPLETED }
                .map { it.withLegacyOutput() }
        }
        .distinctUntilChanged()

    val completed: StateFlow<List<DownloadTask>> = combine(
        libraryTasks,
        settingsRepository.settings.map { it.saveFolder }.distinctUntilChanged(),
    ) { tasks, saveFolder ->
        withContext(Dispatchers.IO) {
            tasks.map { task ->
                // Records created by the scanner/converters already carry a usable URI.
                // Keep filename repair for legacy yt-dlp records whose stored URI may be stale,
                // restricted to the current save folder so same-named files elsewhere are ignored.
                if (task.hasTrustedOutputUris()) {
                    task
                } else {
                    LibraryMediaResolver.resolveTask(context, task, saveFolder)
                }
            }
        }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val conversionState = conversionRepository.state
    private val _scanState = MutableStateFlow(MediaScanState())
    val scanState: StateFlow<MediaScanState> = _scanState.asStateFlow()
    private val scanMutex = Mutex()
    private var activeScanFolder: String? = null
    private var pendingScanFolder: String? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings
                .map { it.saveFolder }
                .distinctUntilChanged()
                .collect { folder ->
                    scan(folder)
                }
        }
    }

    fun scan() {
        viewModelScope.launch {
            val folder = settingsRepository.settings.first().saveFolder
            scan(folder)
        }
    }

    /**
     * Triggers a scan only when the current save folder has not already been scanned successfully
     * and no scan is running, so the initial ViewModel scan and the screen's first composition do
     * not race into two back-to-back scans.
     */
    fun scanIfNeeded() {
        viewModelScope.launch {
            val folder = settingsRepository.settings.first().saveFolder
            val state = _scanState.value
            if (state.running || (state.saveFolder == folder && state.lastResult != null)) return@launch
            scan(folder)
        }
    }

    private suspend fun scan(folder: String) {
        if (!scanMutex.tryLock()) {
            // A settings change during enumeration must not be dropped.
            if (folder != activeScanFolder || pendingScanFolder != null) pendingScanFolder = folder
            return
        }
        try {
            activeScanFolder = folder
            scanLocked(folder)
            while (pendingScanFolder != null) {
                val next = pendingScanFolder ?: break
                pendingScanFolder = null
                activeScanFolder = next
                scanLocked(next)
            }
        } finally {
            activeScanFolder = null
            scanMutex.unlock()
        }
    }

    private suspend fun scanLocked(folder: String) {
        if (!MediaLibraryPermissions.canScan(context)) {
            _scanState.update {
                it.copy(
                    running = false,
                    saveFolder = folder,
                    lastResult = if (it.saveFolder == folder) it.lastResult else null,
                    error = "需要媒体读取权限才能扫描保存目录，请授权后重试。",
                )
            }
            return
        }
        _scanState.value = MediaScanState(running = true, saveFolder = folder)
        try {
            val result = scanner.scan(folder) { progress ->
                _scanState.update { it.copy(progress = progress) }
            }
            _scanState.value = MediaScanState(
                running = false,
                saveFolder = folder,
                progress = MediaScanProgress(MediaScanPhase.IDLE),
                lastResult = result,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _scanState.update {
                it.copy(
                    running = false,
                    error = error.message ?: "扫描保存目录失败，请稍后重试。",
                )
            }
        }
    }

    fun delete(taskId: String) {
        viewModelScope.launch { repository.delete(taskId) }
    }

    fun convert(task: DownloadTask, output: DownloadOutput, action: ConversionAction, config: ConversionConfig): Boolean =
        convert(task, listOf(output), action, config)

    /** Returns false when a conversion is already running, so the UI keeps its current selection. */
    fun convert(task: DownloadTask, outputs: List<DownloadOutput>, action: ConversionAction, config: ConversionConfig): Boolean =
        conversionRepository.start(task, outputs, action, config)

    suspend fun probeGifMetadata(output: DownloadOutput): MediaMetadata? =
        conversionRepository.probeGifMetadata(output)

    fun cancelConversion() {
        conversionRepository.cancel()
    }

    private fun DownloadTask.hasTrustedOutputUris(): Boolean {
        if (outputs.any { it.uri.isBlank() }) return false
        return request.extractor == "local-scan" ||
            request.engine.startsWith("FFmpeg") ||
            request.engine == "AndroidX Media3 Transformer"
    }
}
