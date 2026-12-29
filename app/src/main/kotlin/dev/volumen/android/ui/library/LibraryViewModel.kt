package dev.volumen.android.ui.library

import android.content.Context
import android.os.SystemClock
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
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LibraryProjectsState(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val projects: List<NleProjectSummary> = emptyList(),
    val locationLabel: String = "",
    val error: String? = null,
)

data class LibraryProjectNotice(val id: Long, val message: String)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DownloadRepository,
    private val conversionRepository: MediaConversionRepository,
    private val settingsRepository: SettingsRepository,
    private val scanner: MediaLibraryScanner,
    private val projectRepository: NleProjectRepository,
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
    private val _projectsState = MutableStateFlow(LibraryProjectsState())
    val projectsState: StateFlow<LibraryProjectsState> = _projectsState.asStateFlow()
    private val _projectNotice = MutableStateFlow<LibraryProjectNotice?>(null)
    val projectNotice: StateFlow<LibraryProjectNotice?> = _projectNotice.asStateFlow()
    private val projectsMutex = Mutex()
    private var lastProjectsRefreshFolder: String? = null
    private var lastProjectsRefreshAtMs: Long = 0L
    private var projectNoticeCounter = 0L

    init {
        viewModelScope.launch {
            settingsRepository.settings
                .map { it.saveFolder }
                .distinctUntilChanged()
                .collect { folder ->
                    refreshProjects(folder)
                    scan(folder)
                }
        }
    }

    /**
     * Entry point for every visit to the library: refreshes the project list and rescans the save
     * folder when the previous scan is stale. The scanner is metadata-only and incremental, so a
     * short staleness window keeps navigation snappy while still picking up new downloads/exports.
     */
    fun onLibraryResumed() {
        refreshProjects()
        viewModelScope.launch {
            val folder = settingsRepository.settings.first().saveFolder
            val state = _scanState.value
            if (state.running) return@launch
            val lastScan = state.lastScannedAtMs
            if (state.saveFolder != folder || lastScan == null ||
                SystemClock.elapsedRealtime() - lastScan >= SCAN_RESUME_STALE_MS
            ) {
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

    fun refreshProjects(force: Boolean = false) {
        viewModelScope.launch {
            val folder = settingsRepository.settings.first().saveFolder
            refreshProjects(folder, force)
        }
    }

    fun renameProject(fileName: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) {
            notifyProject("项目名称不能为空")
            return
        }
        viewModelScope.launch {
            try {
                projectRepository.renameProject(fileName, trimmed)
                notifyProject("已重命名为“$trimmed”")
                refreshProjects(force = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notifyProject(error.message ?: "重命名项目失败")
            }
        }
    }

    fun deleteProject(fileName: String) {
        viewModelScope.launch {
            try {
                projectRepository.deleteProject(fileName)
                notifyProject("已删除项目")
                refreshProjects(force = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notifyProject(error.message ?: "删除项目失败")
            }
        }
    }

    fun clearProjectNotice() {
        _projectNotice.value = null
    }

    private suspend fun refreshProjects(folder: String, force: Boolean = false) {
        projectsMutex.withLock {
            val now = SystemClock.elapsedRealtime()
            if (!force && folder == lastProjectsRefreshFolder &&
                now - lastProjectsRefreshAtMs < PROJECTS_REFRESH_DEDUPE_MS
            ) {
                return@withLock
            }
            lastProjectsRefreshFolder = folder
            lastProjectsRefreshAtMs = now
            refreshProjectsLocked(folder)
        }
    }

    private suspend fun refreshProjectsLocked(folder: String) {
        val location = projectRepository.projectsLocationLabel(folder)
        _projectsState.update { it.copy(loading = true, error = null, locationLabel = location) }
        try {
            val projects = projectRepository.listProjects(folder)
            _projectsState.value = LibraryProjectsState(
                loading = false,
                loaded = true,
                projects = projects,
                locationLabel = location,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _projectsState.update {
                it.copy(
                    loading = false,
                    loaded = true,
                    error = error.message ?: "无法读取剪辑项目",
                )
            }
        }
    }

    private fun notifyProject(message: String) {
        projectNoticeCounter += 1
        _projectNotice.value = LibraryProjectNotice(projectNoticeCounter, message)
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
                    lastScannedAtMs = null,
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
                lastScannedAtMs = SystemClock.elapsedRealtime(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _scanState.update {
                it.copy(
                    running = false,
                    lastScannedAtMs = null,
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

    private companion object {
        const val SCAN_RESUME_STALE_MS = 2_000L
        const val PROJECTS_REFRESH_DEDUPE_MS = 250L
    }
}
