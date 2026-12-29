@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.VideoSize
import androidx.media3.effect.MultipleInputVideoGraph
import androidx.media3.effect.DefaultGlFrameProcessor
import androidx.media3.effect.HardwareBufferJni
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.util.UUID
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MediaTrimEditorState(
    val loading: Boolean = true,
    val ready: Boolean = false,
    val source: MediaTrimSource? = null,
    val durationMs: Long = 0,
    val segments: List<TrimSegment> = emptyList(),
    val selectedSegmentId: String? = null,
    val playheadTimelineMs: Long = 0,
    val timelineZoom: Float = 0.055f,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double? = null,
    val project: NleProject? = null,
    val selectedClipIds: Set<String> = emptySet(),
    val selectedTrackId: String? = null,
    val editorMode: NleEditorMode = NleEditorMode.EDIT,
    val importing: Boolean = false,
    val canUndoProject: Boolean = false,
    val canRedoProject: Boolean = false,
    val canvasItems: List<MediaCanvasItem> = emptyList(),
    val selectedCanvasItemId: String? = null,
    val canvasTool: MediaCanvasTool = MediaCanvasTool.SELECT,
    val canvasShape: MediaCanvasShape = MediaCanvasShape.RECTANGLE,
    val canvasColor: Int = 0xFFFFFFFF.toInt(),
    val canvasStrokeWidth: Float = 0.008f,
    val canUndoCanvas: Boolean = false,
    val canRedoCanvas: Boolean = false,
    val playing: Boolean = false,
    val previewReady: Boolean = false,
    val previewError: String? = null,
    val notice: String? = null,
    val error: String? = null,
    val composition: Composition? = null,
    val projectId: String? = null,
    val projectName: String? = null,
    val projectFileName: String? = null,
    val projectDirty: Boolean = false,
    val projectSaving: Boolean = false,
    val projectCreatedAtEpochMs: Long? = null,
    val projectSavedAtEpochMs: Long? = null,
    val exportOptions: NleExportOptions = NleExportOptions(),
    val reversedClipUris: Map<String, String> = emptyMap(),
    val reversingClipIds: Set<String> = emptySet(),
) {
    val selectedSegment: TrimSegment?
        get() = segments.firstOrNull { it.id == selectedSegmentId }

    val timelineDurationMs: Long
        get() = project?.durationMs ?: segments.totalOutputDurationMs()

    val canSplitSelected: Boolean
        get() {
            val selectedProject = project
            if (selectedProject != null) {
                return selectedClips.any { clip ->
                    selectedProject.canSplitClipAt(clip.id, playheadTimelineMs)
                }
            }
            return selectedSegment?.let { segment ->
                val position = trimTimelinePositionAt(segments, playheadTimelineMs) ?: return@let false
                position.segment.id == segment.id &&
                    segment.canSplitAtSourcePosition(position.sourcePositionMs)
            } ?: false
        }

    // Kept as convenient read-only aliases for callers that still display the selected range.
    val startPositionMs: Long
        get() = selectedSegment?.sourceStartMs ?: 0

    val endPositionMs: Long
        get() = selectedSegment?.sourceEndMs ?: 0

    val selectedCanvasItem: MediaCanvasItem?
        get() = canvasItems.firstOrNull { it.id == selectedCanvasItemId }

    val resolvedSelectedCanvasItem: MediaCanvasItem?
        get() = selectedCanvasItem
            // Include the end boundary so a keyframe can be added when the playhead is snapped to
            // the layer's segment point (start is already inclusive).
            ?.takeIf {
                playheadTimelineMs >= it.startMs && playheadTimelineMs <= it.endMs
            }
            ?.resolvedAt(playheadTimelineMs)

    /**
     * The single selected video clip that is active under the playhead, if any. When the playhead
     * sits exactly on the selected clip's end boundary (a common snap target), that clip is
     * returned as well so keyframes can be placed at the segment point.
     */
    val selectedVideoClip: NleClip?
        get() {
            val selectedProject = project ?: return null
            val selected = selectedProject.clips.filter {
                it.id in selectedClipIds && it.videoEnabled
            }
            val active = selected.filter { clip ->
                playheadTimelineMs >= clip.timelineStartMs &&
                    playheadTimelineMs < clip.timelineEndMs
            }
            return when {
                active.size == 1 -> active.single()
                active.isNotEmpty() -> null
                else -> selected.singleOrNull { playheadTimelineMs == it.timelineEndMs }
            }
        }

    /** Compatibility alias for callers that only handle one selected clip. */
    val selectedClipId: String?
        get() = selectedClipIds.singleOrNull() ?: selectedClipIds.firstOrNull()

    val selectedClips: List<NleClip>
        get() = project?.clips?.filter { it.id in selectedClipIds }.orEmpty()

    val selectedClipGroups: List<List<NleClip>>
        get() = project?.selectedClipGroups(selectedClipIds).orEmpty()

    val selectedClip: NleClip?
        get() = selectedClips.firstOrNull()

    val selectedTrack: NleTrack?
        get() = project?.track(selectedTrackId.orEmpty())
}

@HiltViewModel
class MediaTrimViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: MediaTrimRepository,
    private val downloads: DownloadRepository,
    private val projectRepository: NleProjectRepository,
    private val reverseRenderer: NleReverseRenderer,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MediaTrimEditorState())
    val state = mutableState.asStateFlow()
    val exportState = repository.state

    private var player: CompositionPlayer? = null
    private var loadJob: Job? = null
    private var importJob: Job? = null
    private var previewJob: Job? = null
    private var previewUpdateJob: Job? = null
    private var sourceTask: DownloadTask? = null
    private var loadedKey: String? = null
    private var lastExportRequest: MediaTrimRequest? = null
    private var attached = false
    private var playerUsesMultiVideoPipeline = false
    private val canvasUndoStack = ArrayDeque<List<MediaCanvasItem>>()
    private val canvasRedoStack = ArrayDeque<List<MediaCanvasItem>>()
    private var canvasEditSnapshot: List<MediaCanvasItem>? = null
    private var videoTransformSnapshot: NleProject? = null
    private var canvasBrushItemId: String? = null
    private val projectUndoStack = ArrayDeque<NleProject>()
    private val projectRedoStack = ArrayDeque<NleProject>()
    private var timelineViewCenterMs: Long = 0L
    private var timelineViewRestorable: Boolean = false
    private var scrubbingActive = false
    private var pendingPreviewRecovery = false
    private var previewRecoveryAttempts = 0
    private var previewRecoveryJob: Job? = null
    private var scrubSeekJob: Job? = null
    private var pendingScrubSeekMs: Long? = null
    private var reversePreviewJob: Job? = null
    private var reversedPreviewKeys: Map<String, String> = emptyMap()

    val previewPlayer: CompositionPlayer?
        get() = player

    private fun editingLocked(): Boolean =
        mutableState.value.importing || repository.state.value.running

    private fun isGif(): Boolean =
        mutableState.value.source?.kind == MediaKind.GIF

    fun load(
        taskId: String,
        outputName: String,
        outputUri: String,
        projectName: String? = null,
    ) {
        attached = true
        val key = "$taskId\n$outputName\n$outputUri\n${projectName.orEmpty()}"
        if (key == loadedKey) {
            val current = mutableState.value
            if (current.loading || current.ready) {
                // Same media (configuration change / recomposition): keep the project, undo
                // history and any in-flight export instead of resetting the editor.
                if (current.ready && current.source?.kind == MediaKind.VIDEO && player == null) {
                    current.source?.let(::restoreVideoPreview)
                }
                return
            }
        }
        loadedKey = key
        loadJob?.cancel()
        importJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        previewRecoveryJob?.cancel()
        scrubSeekJob?.cancel()
        pendingScrubSeekMs = null
        pendingPreviewRecovery = false
        previewRecoveryAttempts = 0
        scrubbingActive = false
        releasePlayer()
        canvasUndoStack.clear()
        canvasRedoStack.clear()
        canvasEditSnapshot = null
        videoTransformSnapshot = null
        canvasBrushItemId = null
        reversePreviewJob?.cancel()
        reversedPreviewKeys = emptyMap()
        projectUndoStack.clear()
        projectRedoStack.clear()
        lastExportRequest = null
        sourceTask = null
        timelineViewCenterMs = 0L
        timelineViewRestorable = false
        repository.clearResult()
        mutableState.value = MediaTrimEditorState()
        loadJob = viewModelScope.launch {
            try {
                val task = downloads.getTask(taskId)?.withLegacyOutput()
                    ?: throw MediaTrimException("下载记录不存在或已删除")
                val output = task.outputs.firstOrNull {
                    it.name == outputName && (outputUri.isBlank() || it.uri == outputUri)
                } ?: task.outputs.firstOrNull { it.name == outputName }
                    ?: outputUri.takeIf { it.isNotBlank() }?.let { uri ->
                        DownloadOutput(
                            name = outputName.ifBlank {
                                task.outputs.firstOrNull()?.name ?: task.request.title
                            },
                            uri = uri,
                        )
                    }
                    ?: throw MediaTrimException("找不到要编辑的媒体文件")
                sourceTask = task
                // Cleanup can delete imported NLE sources, so never run it while an export is
                // reading them; also keep file IO off the main thread.
                if (!repository.state.value.running) {
                    withContext(Dispatchers.IO) { MediaClipImporter.cleanup(context) }
                }
                val source = repository.inspectSource(task, output)
                if (loadedKey != key) return@launch
                val durationMs = source.durationMs
                    ?: throw MediaTrimException("无法读取媒体时长")
                if (durationMs < MEDIA_TRIM_MIN_SEGMENT_MS) {
                    throw MediaTrimException("媒体时长过短，无法选择有效裁剪区间")
                }
                val initialSegment = TrimSegment(
                    id = UUID.randomUUID().toString(),
                    sourceStartMs = 0,
                    sourceEndMs = durationMs,
                )
                val project = if (source.kind == MediaKind.VIDEO || source.kind == MediaKind.GIF) {
                    val isGif = source.kind == MediaKind.GIF
                    nleProjectForSourceWithAudio(
                        NleMediaSource(
                            id = "base",
                            name = output.name,
                            uri = source.output.uri,
                            mime = if (isGif) "image/gif" else "video/*",
                            durationMs = durationMs,
                            width = source.width,
                            height = source.height,
                            hasVideo = true,
                            hasAudio = !isGif && source.hasAudio,
                            channelCount = if (isGif) 0 else source.channelCount,
                        ),
                    ).ensureCanvasTracks()
                } else {
                    null
                }
                val gifSegments = project
                    ?.takeIf { source.kind == MediaKind.GIF }
                    ?.toGifSegments()
                    .orEmpty()
                mutableState.value = MediaTrimEditorState(
                    loading = false,
                    ready = true,
                    source = source,
                    durationMs = durationMs,
                    segments = gifSegments.ifEmpty { listOf(initialSegment) },
                    selectedSegmentId = gifSegments.firstOrNull()?.id ?: initialSegment.id,
                    width = source.width,
                    height = source.height,
                    fps = source.fps,
                    project = project,
                    selectedClipIds = project?.clips
                        ?.mapTo(mutableSetOf(), NleClip::id)
                        ?: emptySet(),
                    selectedTrackId = project?.tracks?.firstOrNull()?.id,
                    canvasItems = project?.canvasItems.orEmpty(),
                    composition = if (source.kind == MediaKind.VIDEO) {
                        project?.let(::buildProjectComposition)
                    } else {
                        null
                    },
                    projectName = projectName?.trim()?.take(60)?.takeIf { it.isNotBlank() }
                        ?: defaultProjectName(output.name),
                )
                // If the dialog was dismissed while loading, keep the ready state but do not
                // allocate a preview player until load() attaches again.
                if (source.kind == MediaKind.VIDEO && attached) prepareVideo(source)
                prepareReversedVideoPreview(mutableState.value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (loadedKey != key) return@launch
                mutableState.value = mutableState.value.copy(
                    loading = false,
                    error = error.message ?: "无法读取媒体",
                )
            }
        }
    }

    /** Loads a saved project from the projects directory in the configured save folder. */
    fun loadProject(fileName: String) {
        attached = true
        val key = "project\n$fileName"
        if (key == loadedKey) {
            val current = mutableState.value
            if (current.loading || current.ready) {
                if (current.ready && current.source?.kind == MediaKind.VIDEO && player == null) {
                    current.source?.let(::restoreVideoPreview)
                }
                return
            }
        }
        loadedKey = key
        loadJob?.cancel()
        importJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        previewRecoveryJob?.cancel()
        scrubSeekJob?.cancel()
        pendingScrubSeekMs = null
        pendingPreviewRecovery = false
        previewRecoveryAttempts = 0
        scrubbingActive = false
        releasePlayer()
        canvasUndoStack.clear()
        canvasRedoStack.clear()
        canvasEditSnapshot = null
        videoTransformSnapshot = null
        canvasBrushItemId = null
        reversePreviewJob?.cancel()
        reversedPreviewKeys = emptyMap()
        projectUndoStack.clear()
        projectRedoStack.clear()
        lastExportRequest = null
        sourceTask = null
        timelineViewCenterMs = 0L
        timelineViewRestorable = false
        repository.clearResult()
        mutableState.value = MediaTrimEditorState()
        loadJob = viewModelScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    projectRepository.loadProject(fileName)
                }
                if (loadedKey != key) return@launch
                val document = loaded.document
                val project = document.project.ensureCanvasTracks()
                val kind = if (
                    project.sources.any { it.mime.equals("image/gif", ignoreCase = true) }
                ) {
                    MediaKind.GIF
                } else {
                    document.mediaKind
                }
                val primary = project.sources.firstOrNull { it.hasVideo }
                    ?: project.sources.firstOrNull()
                    ?: throw MediaTrimException("项目中没有媒体源")
                val output = DownloadOutput(primary.name, primary.uri)
                val source = MediaTrimSource(
                    output = output,
                    kind = kind,
                    durationMs = project.durationMs,
                    width = project.width,
                    height = project.height,
                    fps = null,
                    hasAudio = project.sources.any { it.hasAudio },
                )
                val segments = if (kind == MediaKind.GIF) {
                    project.toGifSegments()
                } else {
                    listOf(TrimSegment("nle", 0L, project.durationMs.coerceAtLeast(1L)))
                }
                var composition: Composition? = null
                var previewError: String? = null
                if (kind == MediaKind.VIDEO) {
                    runCatching { buildProjectComposition(project) }
                        .onSuccess { composition = it }
                        .onFailure {
                            previewError = "无法更新预览：${it.message ?: "未知错误"}"
                        }
                }
                sourceTask = projectTask(document, primary, kind)
                timelineViewCenterMs = document.timelineCenterMs.coerceAtLeast(0L)
                timelineViewRestorable = true
                val notice = loaded.missingSourceNames.takeIf { it.isNotEmpty() }?.let { missing ->
                    "部分媒体文件缺失：${missing.joinToString("、")}"
                }
                mutableState.value = MediaTrimEditorState(
                    loading = false,
                    ready = true,
                    source = source,
                    durationMs = project.durationMs,
                    segments = segments,
                    selectedSegmentId = segments.firstOrNull()?.id,
                    playheadTimelineMs = document.playheadTimelineMs
                        .coerceIn(0L, project.durationMs),
                    timelineZoom = document.timelineZoom
                        .takeIf { it.isFinite() && it > 0f } ?: 0.055f,
                    width = project.width,
                    height = project.height,
                    project = project,
                    editorMode = document.editorMode,
                    canvasItems = project.canvasItems,
                    composition = composition,
                    notice = notice,
                    previewError = previewError,
                    projectId = document.id,
                    projectName = document.name,
                    projectFileName = fileName,
                    projectDirty = false,
                    projectCreatedAtEpochMs = document.createdAtEpochMs,
                    projectSavedAtEpochMs = document.updatedAtEpochMs,
                    exportOptions = document.exportOptions
                        .normalized(project.width, project.height),
                )
                if (kind == MediaKind.VIDEO && attached && composition != null) {
                    prepareVideo(source)
                }
                prepareReversedVideoPreview(mutableState.value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (loadedKey != key) return@launch
                mutableState.value = mutableState.value.copy(
                    loading = false,
                    error = error.message ?: "无法加载剪辑项目",
                )
            }
        }
    }

    /** Saves the current NLE project into the projects directory of the configured save folder. */
    fun saveProject(nameOverride: String? = null) {
        endCanvasEdit()
        val current = mutableState.value
        val project = current.project ?: return
        if (!current.ready || current.projectSaving || current.importing) return
        val source = current.source ?: return
        val name = (nameOverride ?: current.projectName ?: defaultProjectName(source.output.name))
            .trim()
            .ifBlank { "未命名项目" }
        val now = System.currentTimeMillis()
        val document = NleProjectDocument(
            id = current.projectId ?: UUID.randomUUID().toString(),
            name = name,
            createdAtEpochMs = current.projectCreatedAtEpochMs ?: now,
            updatedAtEpochMs = now,
            kind = source.kind.name,
            project = project,
            exportOptions = current.exportOptions.normalized(project.width, project.height),
            playheadTimelineMs = current.playheadTimelineMs,
            timelineZoom = current.timelineZoom,
            timelineCenterMs = timelineViewCenterMs,
            editorMode = current.editorMode,
        )
        mutableState.update { it.copy(projectSaving = true, notice = null) }
        val saveKey = loadedKey
        viewModelScope.launch {
            try {
                // Once the user taps save, finish writing even if the editor is dismissed while
                // the project file (and any imported media copies) is still being persisted.
                val saved = withContext(NonCancellable + Dispatchers.IO) {
                    projectRepository.saveProject(document, current.projectFileName)
                }
                if (loadedKey != saveKey) return@launch
                val summary = saved.summary
                mutableState.update { latest ->
                    // Edits made while the save was in flight must not be overwritten or marked
                    // clean; only adopt the persisted project when nothing changed meanwhile.
                    val unchanged = latest.project == document.project
                    latest.copy(
                        // Saving copies imported cache clips into the project directory; keep the
                        // in-memory project in sync so later saves reuse the persisted sources.
                        project = if (unchanged) saved.document.project else latest.project,
                        projectId = summary.id,
                        projectName = summary.name,
                        projectFileName = summary.fileName,
                        projectDirty = if (unchanged) false else latest.projectDirty,
                        projectSaving = false,
                        projectCreatedAtEpochMs = summary.createdAtEpochMs,
                        projectSavedAtEpochMs = summary.updatedAtEpochMs,
                        exportOptions = summary.exportOptions,
                        notice = if (unchanged) {
                            "项目已保存：${summary.name}"
                        } else {
                            "项目已保存，但保存期间的编辑尚未写入"
                        },
                    )
                }
                if (!attached && !repository.state.value.running) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        MediaClipImporter.cleanup(context)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        projectSaving = false,
                        notice = "保存项目失败：${error.message ?: "未知错误"}",
                    )
                }
            }
        }
    }

    fun updateExportOptions(options: NleExportOptions) {
        val current = mutableState.value
        val project = current.project ?: return
        if (current.projectSaving || current.importing) return
        val normalized = options.normalized(project.width, project.height)
        if (normalized == current.exportOptions) return
        mutableState.update {
            it.copy(exportOptions = normalized, projectDirty = true)
        }
    }

    private fun projectTask(
        document: NleProjectDocument,
        source: NleMediaSource,
        kind: MediaKind,
    ): DownloadTask = DownloadTask(
        id = "project-${document.id}",
        request = DownloadRequest(
            url = source.uri,
            formatSelector = "project",
            formatLabel = "剪辑项目",
            title = document.name,
            mediaKind = kind,
            engine = "Project",
        ),
        status = DownloadStatus.COMPLETED,
        outputName = source.name,
        outputUri = source.uri,
        outputs = listOf(DownloadOutput(source.name, source.uri)),
        createdAtEpochMs = document.createdAtEpochMs,
        completedAtEpochMs = document.updatedAtEpochMs,
    )

    private fun defaultProjectName(fileName: String): String =
        fileName.substringBeforeLast('.', fileName).trim().take(60).ifBlank { "未命名项目" }

    fun selectSegment(segmentId: String) {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
        if (current.segments.none { it.id == segmentId }) return
        mutableState.update { it.copy(selectedSegmentId = segmentId, notice = null) }
    }

    /** Timeline zoom lives in the ViewModel so rotation keeps the same scale. */
    fun setTimelineZoom(zoom: Float) {
        if (!zoom.isFinite() || zoom <= 0f) return
        if (mutableState.value.timelineZoom == zoom) return
        mutableState.update { it.copy(timelineZoom = zoom) }
    }

    /**
     * Remembers the timeline viewport center so rotation can restore the same time range.
     * Deliberately not Compose state: it updates on every scroll frame and is only read when the
     * timeline is composed again after a configuration change.
     */
    fun rememberTimelineCenter(centerMs: Long) {
        timelineViewCenterMs = centerMs.coerceAtLeast(0L)
        timelineViewRestorable = true
    }

    val restoreTimelineCenterMs: Long get() = timelineViewCenterMs
    val hasRestorableTimelineCenter: Boolean get() = timelineViewRestorable

    fun selectClip(clipId: String?) {
        val current = mutableState.value
        if (repository.state.value.running) return
        val project = current.project
        if (clipId != null && project?.clip(clipId) == null) return
        val selected = if (clipId == null) {
            emptySet()
        } else {
            project?.expandClipSelection(setOf(clipId)) ?: emptySet()
        }
        mutableState.update {
            it.copy(
                selectedClipIds = selected,
                selectedTrackId = clipId?.let { id -> it.project?.clip(id)?.trackId } ?: it.selectedTrackId,
                selectedCanvasItemId = null,
                selectedSegmentId = null,
                notice = null,
            )
        }
    }

    /** Tap toggles the whole link group; other selected groups stay selected. */
    fun toggleClipSelection(clipId: String) {
        val current = mutableState.value
        if (repository.state.value.running) return
        val project = current.project ?: return
        val group = project.expandClipSelection(setOf(clipId))
        if (group.isEmpty()) return
        val next = if (group.all { it in current.selectedClipIds }) {
            current.selectedClipIds - group
        } else {
            current.selectedClipIds + group
        }
        mutableState.update {
            it.copy(
                selectedClipIds = next,
                selectedTrackId = project.clip(clipId)?.trackId ?: it.selectedTrackId,
                selectedCanvasItemId = null,
                selectedSegmentId = null,
                notice = null,
            )
        }
    }

    fun clearClipSelection() {
        if (repository.state.value.running) return
        mutableState.update {
            it.copy(
                selectedClipIds = emptySet(),
                selectedCanvasItemId = null,
                selectedSegmentId = null,
                notice = null,
            )
        }
    }

    fun selectTrack(trackId: String) {
        val current = mutableState.value
        val track = current.project?.track(trackId) ?: return
        if (repository.state.value.running) return
        val canvas = track.type == NleTrackType.CANVAS
        mutableState.update {
            it.copy(
                selectedTrackId = trackId,
                selectedClipIds = emptySet(),
                selectedCanvasItemId = null,
                selectedSegmentId = null,
                editorMode = if (canvas) NleEditorMode.CANVAS else NleEditorMode.EDIT,
                notice = null,
            )
        }
    }

    /** Selecting the canvas track enters canvas mode; no separate mode switch is required. */
    fun selectCanvasTrack() {
        val current = mutableState.value
        if (repository.state.value.running) return
        val project = current.project ?: return
        val ensured = project.ensureCanvasTracks()
        if (ensured != project) {
            commitProject(ensured)
        }
        val trackId = mutableState.value.project?.canvasTracks()?.firstOrNull()?.id ?: return
        mutableState.update {
            it.copy(
                editorMode = NleEditorMode.CANVAS,
                selectedTrackId = trackId,
                selectedClipIds = emptySet(),
                selectedCanvasItemId = null,
                selectedSegmentId = null,
                notice = null,
            )
        }
    }

    fun importClips(uris: List<Uri>) {
        val current = mutableState.value
        if (current.project == null || current.importing || repository.state.value.running) return
        if (isGif()) {
            mutableState.update { it.copy(notice = "GIF 编辑器不支持导入片段") }
            return
        }
        val loadKey = loadedKey
        val importTrackId = current.selectedTrackId
        val importPlayheadMs = current.playheadTimelineMs
        mutableState.update { it.copy(importing = true, notice = null) }
        importJob = viewModelScope.launch {
            try {
                val imported = MediaClipImporter.import(context, uris)
                if (loadedKey != loadKey) return@launch
                if (imported.isEmpty()) {
                    mutableState.update { it.copy(notice = "没有可导入的视频或音频片段") }
                    return@launch
                }
                // Rebuild from the live project instead of a snapshot captured before the
                // asynchronous import; mutators are locked while importing.
                var project = mutableState.value.project ?: return@launch
                val before = project
                var lastSourceId: String? = null
                var lastStartMs = -1L
                for (source in imported) {
                    val beforeCount = project.clips.size
                    project = project.addSourceMedia(source, importTrackId, importPlayheadMs)
                    val added = project.clips.drop(beforeCount)
                    if (added.isNotEmpty()) {
                        lastSourceId = source.id
                        lastStartMs = added.first().timelineStartMs
                    }
                }
                commitProject(project, historySnapshot = before)
                val lastClips = project.clips.filter {
                    it.sourceId == lastSourceId && it.timelineStartMs == lastStartMs
                }
                mutableState.update {
                    it.copy(
                        selectedClipIds = lastClips.mapTo(mutableSetOf(), NleClip::id),
                        selectedTrackId = lastClips.firstOrNull { clip -> clip.videoEnabled }?.trackId
                            ?: lastClips.firstOrNull()?.trackId
                            ?: it.selectedTrackId,
                        notice = "已导入 ${imported.size} 个片段",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (loadedKey == loadKey) {
                    mutableState.update { it.copy(notice = error.message ?: "导入片段失败") }
                }
            } finally {
                mutableState.update { it.copy(importing = false) }
            }
        }
    }

    fun addTrack(type: NleTrackType) {
        if (editingLocked()) return
        if (isGif() && type != NleTrackType.CANVAS) {
            mutableState.update { it.copy(notice = "GIF 编辑器只支持一条视频轨") }
            return
        }
        val project = mutableState.value.project ?: return
        if (type != NleTrackType.CANVAS &&
            project.tracks.count { it.type == type } >= NLE_MAX_TRACKS_PER_TYPE
        ) {
            mutableState.update {
                it.copy(
                    notice = "最多支持 ${NLE_MAX_TRACKS_PER_TYPE} 条" +
                        "${if (type == NleTrackType.VIDEO) "视频" else "音频"}轨",
                )
            }
            return
        }
        val updated = project.addTrack(type)
        updateProject(updated)
        if (type == NleTrackType.CANVAS) {
            val addedId = mutableState.value.project?.tracks?.lastOrNull()?.id
            if (addedId != null) selectTrack(addedId)
        }
    }

    fun deleteTrack(trackId: String) {
        if (editingLocked()) return
        val current = mutableState.value
        val project = current.project ?: return
        val track = project.track(trackId) ?: return
        if (isGif() && track.type != NleTrackType.CANVAS) {
            mutableState.update { it.copy(notice = "GIF 编辑器不支持删除轨道") }
            return
        }
        if (track.type == NleTrackType.VIDEO &&
            project.tracks.count { it.type == NleTrackType.VIDEO } <= 1
        ) {
            mutableState.update { it.copy(notice = "至少保留一条视频轨") }
            return
        }
        val updated = project.deleteTrack(trackId)
        if (updated == project) return
        if (track.type == NleTrackType.CANVAS) {
            commitProject(updated, preserveCanvasItems = false)
            val remainingCanvas = mutableState.value.project?.canvasTracks().orEmpty()
            val selectedTrackId = mutableState.value.selectedTrackId
            val nextTrackId = if (selectedTrackId == trackId) {
                remainingCanvas.firstOrNull()?.id ?: updated.tracks.firstOrNull()?.id
            } else {
                selectedTrackId?.takeIf { updated.track(it) != null }
            }
            mutableState.update {
                it.copy(
                    selectedTrackId = nextTrackId,
                    editorMode = if (
                        remainingCanvas.isEmpty() && it.editorMode == NleEditorMode.CANVAS
                    ) {
                        NleEditorMode.EDIT
                    } else {
                        it.editorMode
                    },
                )
            }
        } else {
            updateProject(updated)
        }
        mutableState.update { it.copy(notice = "已删除轨道") }
    }

    fun renameTrack(trackId: String, name: String) {
        if (editingLocked()) return
        val project = mutableState.value.project ?: return
        if (name.isBlank()) {
            mutableState.update { it.copy(notice = "轨道名称不能为空") }
            return
        }
        updateProject(project.renameTrack(trackId, name))
    }

    fun moveClip(clipId: String, timelineStartMs: Long, trackId: String? = null) {
        if (editingLocked()) return
        val project = mutableState.value.project ?: return
        updateProject(project.moveClip(clipId, timelineStartMs, trackId))
    }

    fun moveSelectedClips(primaryClipId: String, deltaMs: Long, trackId: String? = null) {
        if (editingLocked()) return
        val current = mutableState.value
        val selected = current.selectedClipIds.ifEmpty { setOf(primaryClipId) }
        moveClips(selected, primaryClipId, deltaMs, trackId)
    }

    fun moveClips(
        selectedClipIds: Set<String>,
        primaryClipId: String,
        deltaMs: Long,
        trackId: String? = null,
    ) {
        if (editingLocked()) return
        val project = mutableState.value.project ?: return
        if (isGif()) {
            updateProject(project.shiftGifClips(selectedClipIds, deltaMs))
            return
        }
        updateProject(project.moveClips(selectedClipIds, primaryClipId, deltaMs, trackId))
    }

    fun trimClipStart(clipId: String, timelineStartMs: Long) {
        if (editingLocked()) return
        val project = mutableState.value.project ?: return
        if (isGif()) {
            val clip = project.clip(clipId) ?: return
            val deltaMs = timelineStartMs - clip.timelineStartMs
            val sourceDelta = (deltaMs * clip.speed).roundToLong()
            val updated = project.trimGifClipStart(clipId, clip.sourceStartMs + sourceDelta)
            if (updated != project) updateProject(updated)
            return
        }
        updateProject(project.trimClipStart(clipId, timelineStartMs))
    }

    fun trimClipEnd(clipId: String, timelineEndMs: Long) {
        if (editingLocked()) return
        val project = mutableState.value.project ?: return
        if (isGif()) {
            val clip = project.clip(clipId) ?: return
            val deltaMs = timelineEndMs - clip.timelineEndMs
            val sourceDelta = (deltaMs * clip.speed).roundToLong()
            val updated = project.trimGifClipEnd(clipId, clip.sourceEndMs + sourceDelta)
            if (updated != project) updateProject(updated)
            return
        }
        updateProject(project.trimClipEnd(clipId, timelineEndMs))
    }

    fun setClipSpeed(clipId: String, speed: Float) {
        if (editingLocked()) return
        val project = mutableState.value.project ?: return
        if (!speed.isFinite() || speed !in MEDIA_TRIM_MIN_SPEED..MEDIA_TRIM_MAX_SPEED) {
            mutableState.update { it.copy(notice = "变速范围仅支持 0.25× – 4×") }
            return
        }
        if (isGif()) {
            val updated = project.setGifClipsSpeed(setOf(clipId), speed)
            if (updated != project) updateProject(updated)
            return
        }
        val target = project.clip(clipId) ?: return
        val groupId = target.linkGroupId
        val updated = project.copy(
            clips = project.clips.map { clip ->
                if (clip.id == clipId || (groupId != null && clip.linkGroupId == groupId)) {
                    clip.copy(speed = speed)
                } else {
                    clip
                }
            },
        )
        val changedClips = updated.clips.filter { clip ->
            clip.id == clipId || (groupId != null && clip.linkGroupId == groupId)
        }
        val overlaps = changedClips.any { changed ->
            updated.clips.any { other ->
                other.id != changed.id &&
                    other.trackId == changed.trackId &&
                    other.timelineStartMs < changed.timelineEndMs &&
                    changed.timelineStartMs < other.timelineEndMs
            }
        }
        if (overlaps) {
            mutableState.update { it.copy(notice = "变速后会与同轨片段重叠，请先移动片段") }
            return
        }
        updateProject(updated)
    }

    fun setSelectedClipsSpeed(speed: Float) {
        if (editingLocked()) return
        val current = mutableState.value
        val project = current.project ?: return
        if (!speed.isFinite() || speed !in MEDIA_TRIM_MIN_SPEED..MEDIA_TRIM_MAX_SPEED) {
            mutableState.update { it.copy(notice = "变速范围仅支持 0.25× – 4×") }
            return
        }
        val selected = current.selectedClipIds
        if (selected.isEmpty()) return
        if (isGif()) {
            val updated = project.setGifClipsSpeed(selected, speed)
            if (updated != project) updateProject(updated)
            return
        }
        val expanded = project.expandClipSelection(selected)
        if (expanded.all { project.clip(it)?.speed == speed }) return
        val updated = project.setClipsSpeed(selected, speed)
        if (updated == project) {
            mutableState.update { it.copy(notice = "变速后会与同轨片段重叠，请先移动片段") }
            return
        }
        updateProject(updated)
    }

    fun setSelectedClipsReversed(reversed: Boolean) {
        if (editingLocked()) return
        if (isGif()) {
            mutableState.update { it.copy(notice = "GIF 编辑器不支持倒放") }
            return
        }
        val current = mutableState.value
        val project = current.project ?: return
        val selected = project.expandClipSelection(current.selectedClipIds)
        if (selected.isEmpty()) return
        val updated = project.copy(
            clips = project.clips.map { clip ->
                if (clip.id in selected) clip.copy(reversed = reversed) else clip
            },
        )
        if (updated == project) return
        updateProject(updated)
    }

    fun toggleSelectedClipsReversed() {
        val current = mutableState.value
        val project = current.project ?: return
        val selected = project.expandClipSelection(current.selectedClipIds)
        if (selected.isEmpty()) return
        val allReversed = selected.all { project.clip(it)?.reversed == true }
        setSelectedClipsReversed(!allReversed)
    }

    fun setSelectedClipsPitch(pitch: Float) {
        if (editingLocked()) return
        if (!pitch.isFinite() || pitch !in NLE_MIN_AUDIO_PITCH..NLE_MAX_AUDIO_PITCH) {
            mutableState.update { it.copy(notice = "音调范围仅支持 0.25× – 4×") }
            return
        }
        val current = mutableState.value
        val project = current.project ?: return
        val selected = project.expandClipSelection(current.selectedClipIds)
        if (selected.isEmpty()) return
        val updated = project.copy(
            clips = project.clips.map { clip ->
                if (clip.id in selected && clip.audioEnabled) clip.copy(pitch = pitch) else clip
            },
        )
        if (updated == project) {
            mutableState.update { it.copy(notice = "请选择音频片段调整音调") }
            return
        }
        updateProject(updated)
    }

    /** Adds or removes a keyframe for the active video clip / canvas item at the playhead. */
    fun toggleSelectedKeyframe() {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        if (isGif() && current.editorMode == NleEditorMode.EDIT) return
        if (current.editorMode == NleEditorMode.CANVAS) {
            toggleSelectedCanvasKeyframe()
        } else {
            toggleSelectedVideoKeyframe()
        }
    }

    private fun toggleSelectedVideoKeyframe() {
        val current = mutableState.value
        val clip = current.selectedVideoClip ?: return
        val project = current.project ?: return
        val localMs = (current.playheadTimelineMs - clip.timelineStartMs)
            .coerceIn(0L, clip.outputDurationMs)
        val resolved = selectedVideoTransform(current, clip)
        val updatedClip = if (clip.videoKeyframeAt(localMs) != null) {
            val removed = clip.removeVideoKeyframe(localMs)
            if (removed.keyframes.isEmpty()) removed.copy(videoTransform = resolved) else removed
        } else {
            clip.upsertVideoKeyframe(localMs, resolved)
        }
        if (updatedClip == clip) return
        commitProject(
            project.copy(clips = project.clips.map { if (it.id == clip.id) updatedClip else it }),
        )
    }

    private fun toggleSelectedCanvasKeyframe() {
        val current = mutableState.value
        val base = current.selectedCanvasItem ?: return
        if (
            current.playheadTimelineMs < base.startMs ||
            current.playheadTimelineMs > base.endMs
        ) {
            return
        }
        val resolved = base.resolvedAt(current.playheadTimelineMs)
        val updated = if (base.canvasKeyframeAt(current.playheadTimelineMs) != null) {
            val removed = base.removeCanvasKeyframe(current.playheadTimelineMs)
            if (removed.keyframes.isEmpty()) {
                removed.withResolvedBaseGeometry(resolved)
            } else {
                removed
            }
        } else {
            base.upsertCanvasKeyframe(current.playheadTimelineMs, resolved.geometryTransform())
        }
        if (updated == base) return
        commitCanvasItems(
            items = current.canvasItems.map { if (it.id == base.id) updated else it },
            selectedId = base.id,
            recordHistory = true,
        )
    }

    fun beginVideoTransformEdit() {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        if (videoTransformSnapshot == null) {
            videoTransformSnapshot = current.project
        }
    }

    fun updateSelectedVideoTransform(transform: NleTransform) {
        val current = mutableState.value
        val clip = current.selectedVideoClip ?: return
        val project = current.project ?: return
        val safeTransform = transform.clampedToFrame()
        val localMs = (current.playheadTimelineMs - clip.timelineStartMs).coerceAtLeast(0L)
        val updatedClip = if (clip.keyframes.isNotEmpty()) {
            clip.upsertVideoKeyframe(localMs, safeTransform)
        } else {
            clip.copy(videoTransform = safeTransform)
        }
        if (updatedClip == clip) return
        mutableState.update { state ->
            state.copy(
                project = project.copy(
                    clips = project.clips.map { if (it.id == clip.id) updatedClip else it },
                ),
                projectDirty = true,
                notice = null,
            )
        }
        // The effect reads the live project through the transform provider, but a paused player
        // does not re-render a frame when only the provider's state changes. Rebuilding the
        // preview composition (debounced) makes the paused frame match the dragged box once the
        // gesture pauses or ends. Dragging itself stays cheap: the debounce is reset on every
        // pointer update.
        if (!mutableState.value.playing) schedulePreviewUpdate()
    }

    fun endVideoTransformEdit() {
        val before = videoTransformSnapshot ?: return
        videoTransformSnapshot = null
        val currentProject = mutableState.value.project ?: return
        if (before == currentProject) return
        pushProjectHistory(before)
        mutableState.update {
            it.copy(
                canUndoProject = projectUndoStack.isNotEmpty(),
                canRedoProject = false,
                projectDirty = true,
            )
        }
        if (!mutableState.value.playing) schedulePreviewUpdate()
    }

    /** Restores the selected video clip to its default fitted transform and clears keyframes. */
    fun resetSelectedVideoTransform() {
        if (editingLocked()) return
        val current = mutableState.value
        val clip = current.selectedVideoClip ?: return
        val project = current.project ?: return
        val updatedClip = clip.copy(videoTransform = null, keyframes = emptyList())
        if (updatedClip == clip) return
        commitProject(
            project.copy(clips = project.clips.map { if (it.id == clip.id) updatedClip else it }),
        )
    }

    private fun selectedVideoTransform(
        current: MediaTrimEditorState,
        clip: NleClip,
    ): NleTransform {
        val project = current.project ?: return NleTransform()
        val source = project.source(clip.sourceId)
        return clip.resolvedVideoTransform(
            projectWidth = project.width.takeIf { it > 0 } ?: current.width,
            projectHeight = project.height.takeIf { it > 0 } ?: current.height,
            sourceWidth = source?.width ?: 0,
            sourceHeight = source?.height ?: 0,
            localMs = (current.playheadTimelineMs - clip.timelineStartMs).coerceAtLeast(0L),
        )
    }

    private fun MediaCanvasItem.withResolvedBaseGeometry(
        resolved: MediaCanvasItem,
    ): MediaCanvasItem = when (type) {
        MediaCanvasType.STROKE -> copy(
            points = resolved.points,
            additionalStrokes = resolved.additionalStrokes,
            keyframes = emptyList(),
        )

        else -> copy(
            x = resolved.x,
            y = resolved.y,
            width = resolved.width,
            height = resolved.height,
            keyframes = emptyList(),
        )
    }

    private fun prepareReversedVideoPreview(state: MediaTrimEditorState) {
        val project = state.project ?: return
        val reversedClips = if (isGif()) emptyList() else project.clips.filter { it.reversed }
        val desiredKeys = reversedClips.associate { clip ->
            clip.id to "${clip.sourceId}|${clip.sourceStartMs}|${clip.sourceEndMs}"
        }
        if (desiredKeys == reversedPreviewKeys &&
            (
                reversedClips.all { state.reversedClipUris.containsKey(it.id) } ||
                    reversePreviewJob?.isActive == true
                )
        ) {
            return
        }
        reversePreviewJob?.cancel()
        reversedPreviewKeys = desiredKeys
        if (desiredKeys.isEmpty()) {
            if (state.reversedClipUris.isNotEmpty() || state.reversingClipIds.isNotEmpty()) {
                mutableState.update {
                    it.copy(reversedClipUris = emptyMap(), reversingClipIds = emptySet())
                }
                schedulePreviewUpdate()
            }
            return
        }
        val key = loadedKey
        mutableState.update {
            it.copy(
                reversingClipIds = desiredKeys.keys,
                notice = if (it.reversingClipIds.isEmpty()) "正在准备倒放预览…" else it.notice,
            )
        }
        reversePreviewJob = viewModelScope.launch {
            try {
                val uris = reverseRenderer.prepareReversedVideos(project)
                if (loadedKey != key) return@launch
                val filtered = uris.filterKeys { it in desiredKeys }
                mutableState.update {
                    it.copy(
                        reversedClipUris = filtered,
                        reversingClipIds = emptySet(),
                        notice = if (it.notice == "正在准备倒放预览…") "倒放预览已就绪" else it.notice,
                    )
                }
                schedulePreviewUpdate()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (loadedKey != key) return@launch
                mutableState.update {
                    it.copy(
                        reversingClipIds = emptySet(),
                        notice = "倒放预处理失败：${error.message ?: "未知错误"}",
                    )
                }
            }
        }
    }

    fun splitSelectedClip() {
        val current = mutableState.value
        if (editingLocked()) return
        val project = current.project ?: return
        val groups = project.selectedClipGroups(current.selectedClipIds)
        if (groups.isEmpty()) return
        var updated = project
        val splitOriginalIds = mutableSetOf<String>()
        val firstHalfIds = mutableSetOf<String>()
        groups.forEach { group ->
            val representative = group.firstOrNull() ?: return@forEach
            if (!updated.canSplitClipAt(representative.id, current.playheadTimelineMs)) {
                return@forEach
            }
            val before = updated
            val split = updated.splitClipAt(representative.id, current.playheadTimelineMs)
            if (split == before) return@forEach
            updated = split
            group.forEach { original ->
                splitOriginalIds += original.id
                updated.clips
                    .filter { it.id.startsWith("${original.id}-a") }
                    .forEach { firstHalfIds += it.id }
            }
        }
        if (updated == project) {
            mutableState.update { it.copy(notice = "请把播放头移到选中片段内部再分割") }
            return
        }
        updateProject(updated)
        val remainingSelected = (current.selectedClipIds - splitOriginalIds)
            .filter { id -> updated.clip(id) != null }
            .toSet()
        mutableState.update {
            it.copy(selectedClipIds = firstHalfIds + remainingSelected)
        }
    }

    fun duplicateSelectedClip() {
        if (editingLocked()) return
        val current = mutableState.value
        val project = current.project ?: return
        if (current.selectedClipIds.isEmpty()) return
        val updated = project.duplicateClips(current.selectedClipIds)
        if (updated != project) updateProject(updated)
    }

    fun deleteSelectedClip() {
        if (editingLocked()) return
        val current = mutableState.value
        val project = current.project ?: return
        if (current.selectedClipIds.isEmpty()) return
        if (isGif() &&
            project.expandClipSelection(current.selectedClipIds).size >= project.clips.size
        ) {
            mutableState.update { it.copy(notice = "GIF 至少保留一个片段") }
            return
        }
        val updated = project.deleteClips(current.selectedClipIds)
        if (updated == project) return
        updateProject(updated)
        mutableState.update { it.copy(selectedClipIds = emptySet()) }
    }

    fun unlinkSelectedClips() {
        if (editingLocked()) return
        if (isGif()) return
        val current = mutableState.value
        val project = current.project ?: return
        val updated = project.unlinkClips(current.selectedClipIds)
        if (updated == project) return
        updateProject(updated)
        mutableState.update { it.copy(notice = "已取消链接") }
    }

    fun setSelectedClipTimelineRange(startMs: Long, endMs: Long) {
        if (isGif()) {
            mutableState.update { it.copy(notice = "GIF 请使用时长调整（按源区间裁切）") }
            return
        }
        applySelectedClipDuration(startMs, endMs, NleDurationAdjustMode.TRIM)
    }

    fun setSelectedClipSourceRange(startMs: Long, endMs: Long) {
        if (editingLocked() || !isGif()) return
        applySelectedClipDuration(startMs, endMs, NleDurationAdjustMode.TRIM)
    }

    /**
     * Changes the selected clip to [startMs]..[endMs] with [mode]. For GIF projects the range is a
     * source-media range and only [NleDurationAdjustMode.TRIM] is allowed; for other projects it is
     * a timeline range and [NleDurationAdjustMode.SPEED] keeps the source range while changing
     * speed. All validation lives in [nlePlanDurationAdjust] so the panel preview matches what is
     * applied here.
     */
    fun adjustSelectedClipDuration(
        startMs: Long,
        endMs: Long,
        mode: NleDurationAdjustMode,
    ) {
        applySelectedClipDuration(startMs, endMs, mode)
    }

    private fun applySelectedClipDuration(
        startMs: Long,
        endMs: Long,
        mode: NleDurationAdjustMode,
    ) {
        if (editingLocked()) return
        val current = mutableState.value
        val project = current.project ?: return
        val clip = project.selectedClipGroups(current.selectedClipIds)
            .singleOrNull()
            ?.firstOrNull()
            ?: return
        when (
            val result = nleApplyDurationAdjust(
                project = project,
                clipId = clip.id,
                startMs = startMs,
                endMs = endMs,
                mode = mode,
                isGif = isGif(),
            )
        ) {
            is NleDurationAdjustResult.Updated -> updateProject(result.project)
            NleDurationAdjustResult.Unchanged -> Unit
            is NleDurationAdjustResult.Rejected ->
                mutableState.update { it.copy(notice = result.message) }
        }
    }

    fun addGifSegment() {
        if (editingLocked() || !isGif()) return
        val current = mutableState.value
        val project = current.project ?: return
        val source = project.sources.singleOrNull() ?: return
        val segments = project.toGifSegments()
        val uncovered = segments.firstUncoveredTrimRange(source.durationMs)
        val selected = project.selectedClipGroups(current.selectedClipIds)
            .singleOrNull()
            ?.singleOrNull()
        val range = uncovered ?: selected?.let { clip ->
            val afterSelectionMs = clip.sourceEndMs + 1_000L
            when {
                source.durationMs - afterSelectionMs >= MEDIA_TRIM_MIN_SEGMENT_MS ->
                    afterSelectionMs to source.durationMs
                source.durationMs - clip.sourceEndMs >= MEDIA_TRIM_MIN_SEGMENT_MS ->
                    clip.sourceEndMs to source.durationMs
                else -> clip.sourceStartMs to clip.sourceEndMs
            }
        } ?: (0L to source.durationMs)
        val updated = project.addGifClip(source.id, range.first, range.second)
        if (updated == project) return
        val newClipId = updated.clips.lastOrNull { it.sourceId == source.id }?.id
        updateProject(updated)
        mutableState.update {
            it.copy(
                selectedClipIds = newClipId?.let(::setOf) ?: it.selectedClipIds,
                notice = if (uncovered != null) {
                    "已添加未覆盖区间，可继续精细裁剪"
                } else {
                    "源片已完整覆盖，已添加可复制的选段"
                },
            )
        }
    }

    fun moveSelectedClipBy(offset: Int) {
        if (editingLocked() || !isGif()) return
        val current = mutableState.value
        val project = current.project ?: return
        val clip = project.selectedClipGroups(current.selectedClipIds)
            .singleOrNull()
            ?.singleOrNull()
            ?: return
        val updated = project.reorderGifClip(clip.id, offset)
        if (updated == project) return
        updateProject(updated)
        mutableState.update {
            it.copy(selectedClipIds = setOf(clip.id), notice = "已调整片段顺序")
        }
    }

    fun toggleSelectedTrackMuted() {
        if (editingLocked()) return
        if (isGif()) return
        val trackId = mutableState.value.selectedTrackId ?: return
        val project = mutableState.value.project ?: return
        updateProject(project.toggleTrackMuted(trackId))
    }

    fun toggleTrackMuted(trackId: String) {
        if (editingLocked()) return
        if (isGif()) return
        val project = mutableState.value.project ?: return
        updateProject(project.toggleTrackMuted(trackId))
    }

    fun toggleSelectedTrackHidden() {
        if (editingLocked()) return
        if (isGif()) return
        val trackId = mutableState.value.selectedTrackId ?: return
        val project = mutableState.value.project ?: return
        updateProject(project.toggleTrackHidden(trackId))
    }

    fun toggleTrackHidden(trackId: String) {
        if (editingLocked()) return
        if (isGif()) return
        val project = mutableState.value.project ?: return
        updateProject(project.toggleTrackHidden(trackId))
    }

    fun undoProject() {
        if (editingLocked()) return
        val previous = projectUndoStack.removeLastOrNull() ?: return
        projectRedoStack.addLast(mutableState.value.project ?: return)
        pausePreview()
        applyProjectHistory(previous)
    }

    fun redoProject() {
        if (editingLocked()) return
        val next = projectRedoStack.removeLastOrNull() ?: return
        projectUndoStack.addLast(mutableState.value.project ?: return)
        pausePreview()
        applyProjectHistory(next)
    }

    fun setCanvasTool(tool: MediaCanvasTool) {
        if (editingLocked()) return
        if (tool != MediaCanvasTool.PEN) canvasBrushItemId = null
        mutableState.update { it.copy(canvasTool = tool, notice = null) }
    }

    fun setCanvasShape(shape: MediaCanvasShape) {
        if (editingLocked()) return
        mutableState.update { it.copy(canvasShape = shape, notice = null) }
    }

    fun setCanvasColor(color: Int) {
        if (editingLocked()) return
        canvasBrushItemId = null
        mutableState.update { it.copy(canvasColor = color) }
    }

    fun setCanvasStrokeWidth(width: Float) {
        if (editingLocked()) return
        val safeWidth = width.coerceIn(0.001f, 0.1f)
        canvasBrushItemId = null
        mutableState.update { it.copy(canvasStrokeWidth = safeWidth) }
    }

    fun selectCanvasItem(itemId: String?) {
        val current = mutableState.value
        if (itemId != null && current.canvasItems.none { it.id == itemId }) return
        if (itemId != canvasBrushItemId) canvasBrushItemId = null
        mutableState.update { it.copy(selectedCanvasItemId = itemId) }
    }

    fun addCanvasItem(item: MediaCanvasItem) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val ensured = current.project?.ensureCanvasTracks()
        val canvasItems = ensured?.canvasItems ?: current.canvasItems
        val targetTrackId = ensured
            ?.track(current.selectedTrackId.orEmpty())
            ?.takeIf { it.type == NleTrackType.CANVAS }
            ?.id
            ?: ensured?.canvasTracks()?.firstOrNull()?.id
        val safeStart = item.startMs.coerceIn(0L, (current.timelineDurationMs - 1L).coerceAtLeast(0L))
        val safeItem = item.copy(
            startMs = safeStart,
            endMs = item.endMs.coerceIn(safeStart + 1L, current.timelineDurationMs),
            trackId = item.trackId?.takeIf { id -> ensured?.canvasTracks()?.any { it.id == id } == true }
                ?: targetTrackId,
        )
        if (safeItem.startMs >= safeItem.endMs) return
        if (safeItem.type == MediaCanvasType.STROKE) {
            val brushTarget = canvasBrushItemId
                ?.let { id -> canvasItems.firstOrNull { it.id == id } }
                ?.takeIf { target ->
                    target.type == MediaCanvasType.STROKE &&
                        target.keyframes.isEmpty() &&
                        target.color == safeItem.color &&
                        target.strokeWidth == safeItem.strokeWidth &&
                        target.trackId == safeItem.trackId &&
                        target.isActiveAt(safeItem.startMs)
                }
            if (brushTarget != null) {
                // Consecutive pen strokes at the same playhead share one timeline clip; undo still
                // removes a single stroke because commitCanvasItems snapshots the previous item.
                val merged = brushTarget.copy(
                    additionalStrokes = brushTarget.additionalStrokes + safeItem.strokePaths,
                )
                commitCanvasItems(
                    items = canvasItems.map { existing ->
                        if (existing.id == brushTarget.id) merged else existing
                    },
                    selectedId = brushTarget.id,
                    recordHistory = true,
                )
                return
            }
        }
        canvasBrushItemId = safeItem.id.takeIf { safeItem.type == MediaCanvasType.STROKE }
        commitCanvasItems(
            items = canvasItems + safeItem,
            selectedId = safeItem.id,
            recordHistory = true,
        )
    }

    fun updateCanvasItem(item: MediaCanvasItem) {
        if (editingLocked()) return
        val current = mutableState.value
        if (current.canvasItems.none { it.id == item.id }) return
        if (item.type != MediaCanvasType.STROKE) canvasBrushItemId = null
        commitCanvasItems(
            items = current.canvasItems.map { if (it.id == item.id) item else it },
            selectedId = item.id,
            recordHistory = true,
        )
    }

    /** Moves a canvas layer in time without changing its duration. */
    fun moveCanvasItem(itemId: String, newStartMs: Long) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val item = current.canvasItems.firstOrNull { it.id == itemId } ?: return
        val durationMs = (item.endMs - item.startMs).coerceAtLeast(1L)
        val limitMs = canvasTimeLimitMs(current)
        val startMs = newStartMs.coerceIn(0L, (limitMs - durationMs).coerceAtLeast(0L))
        if (startMs == item.startMs) return
        commitCanvasItems(
            items = current.canvasItems.map { existing ->
                if (existing.id == itemId) {
                    existing.copy(startMs = startMs, endMs = startMs + durationMs)
                } else {
                    existing
                }
            },
            selectedId = itemId,
            recordHistory = true,
        )
    }

    /** Trims the start of a canvas layer while keeping its end fixed. */
    fun trimCanvasItemStart(itemId: String, newStartMs: Long) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val item = current.canvasItems.firstOrNull { it.id == itemId } ?: return
        val minimumDuration = NLE_MIN_CLIP_DURATION_MS
            .coerceAtMost((item.endMs - item.startMs).coerceAtLeast(1L))
        val startMs = newStartMs.coerceIn(0L, (item.endMs - minimumDuration).coerceAtLeast(0L))
        if (startMs == item.startMs) return
        val deltaMs = startMs - item.startMs
        commitCanvasItems(
            items = current.canvasItems.map { existing ->
                if (existing.id == itemId) {
                    existing.copy(
                        startMs = startMs,
                        keyframes = existing.shiftedKeyframesForStartTrim(
                            deltaMs = deltaMs,
                            newDurationMs = existing.endMs - startMs,
                        ),
                    )
                } else {
                    existing
                }
            },
            selectedId = itemId,
            recordHistory = true,
        )
    }

    /** Trims the end of a canvas layer while keeping its start fixed. */
    fun trimCanvasItemEnd(itemId: String, newEndMs: Long) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val item = current.canvasItems.firstOrNull { it.id == itemId } ?: return
        val limitMs = canvasTimeLimitMs(current)
        if (item.startMs >= limitMs) return
        val minimumDuration = NLE_MIN_CLIP_DURATION_MS
            .coerceAtMost((limitMs - item.startMs).coerceAtLeast(1L))
        val endMs = newEndMs.coerceIn(
            (item.startMs + minimumDuration).coerceAtMost(limitMs),
            limitMs,
        )
        if (endMs == item.endMs) return
        val newDurationMs = endMs - item.startMs
        commitCanvasItems(
            items = current.canvasItems.map { existing ->
                if (existing.id == itemId) {
                    existing.copy(
                        endMs = endMs,
                        keyframes = existing.clampedKeyframes(newDurationMs),
                    )
                } else {
                    existing
                }
            },
            selectedId = itemId,
            recordHistory = true,
        )
    }

    fun beginCanvasEdit() {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        if (canvasEditSnapshot == null) {
            canvasEditSnapshot = current.canvasItems
            pausePreview()
        }
    }

    fun updateCanvasItemDraft(item: MediaCanvasItem) {
        val current = mutableState.value
        val base = current.canvasItems.firstOrNull { it.id == item.id } ?: return
        val updated = when {
            item.startMs != base.startMs || item.endMs != base.endMs -> {
                // Duration sliders edit the item's timeline range, not its keyframe geometry.
                val startDelta = item.startMs - base.startMs
                val retimed = if (startDelta != 0L) {
                    base.copy(
                        startMs = item.startMs,
                        endMs = item.endMs,
                        keyframes = base.shiftedKeyframesForStartTrim(
                            deltaMs = startDelta,
                            newDurationMs = item.endMs - item.startMs,
                        ),
                    )
                } else {
                    base.copy(
                        endMs = item.endMs,
                        keyframes = base.clampedKeyframes(item.endMs - base.startMs),
                    )
                }
                retimed.copy(color = item.color, strokeWidth = item.strokeWidth, text = item.text)
            }

            item.geometryTransform() != base.geometryTransform() -> {
                if (base.keyframes.isNotEmpty()) {
                    // With keyframes present, geometry edits at the playhead update/create a
                    // keyframe while the base item keeps its original geometry for interpolation.
                    base.upsertCanvasKeyframe(current.playheadTimelineMs, item.geometryTransform())
                        .copy(color = item.color, strokeWidth = item.strokeWidth, text = item.text)
                } else {
                    item.copy(keyframes = emptyList(), trackId = base.trackId)
                }
            }

            else -> base.copy(
                color = item.color,
                strokeWidth = item.strokeWidth,
                text = item.text,
            )
        }
        mutableState.update {
            it.copy(
                canvasItems = it.canvasItems.map { existing ->
                    if (existing.id == item.id) updated else existing
                },
                selectedCanvasItemId = item.id,
            )
        }
    }

    fun endCanvasEdit() {
        val before = canvasEditSnapshot ?: return
        canvasEditSnapshot = null
        val current = mutableState.value
        val changed = before != current.canvasItems
        if (changed) {
            pushCanvasHistory(before)
        }
        // Draft edits only updated state.canvasItems; keep project.canvasItems in sync so GIF
        // export and single-clip export see the same layers.
        val updatedProject = current.project
            ?.copy(canvasItems = current.canvasItems)
            ?.let { if (isGif()) it.normalizeGifProject() else it }
        val items = updatedProject?.canvasItems ?: current.canvasItems
        mutableState.update {
            it.copy(
                project = updatedProject ?: it.project,
                canvasItems = items,
                canUndoCanvas = canvasUndoStack.isNotEmpty(),
                canRedoCanvas = if (changed) false else it.canRedoCanvas,
                projectDirty = it.projectDirty || changed,
            )
        }
    }

    fun deleteCanvasItem(itemId: String) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        if (current.canvasItems.none { it.id == itemId }) return
        if (canvasBrushItemId == itemId) canvasBrushItemId = null
        commitCanvasItems(
            items = current.canvasItems.filterNot { it.id == itemId },
            selectedId = null,
            recordHistory = true,
            notice = "已删除画布元素",
        )
    }

    fun undoCanvas() {
        if (editingLocked()) return
        canvasBrushItemId = null
        val previous = canvasUndoStack.removeLastOrNull() ?: return
        canvasRedoStack.addLast(mutableState.value.canvasItems)
        applyCanvasHistory(previous)
    }

    fun redoCanvas() {
        if (editingLocked()) return
        canvasBrushItemId = null
        val next = canvasRedoStack.removeLastOrNull() ?: return
        canvasUndoStack.addLast(mutableState.value.canvasItems)
        applyCanvasHistory(next)
    }

    fun onSelectedStartChange(position: Float) {
        val current = mutableState.value
        val segment = current.selectedSegment ?: return
        if (!current.ready || editingLocked()) return
        val start = position.roundToLong()
            .coerceIn(0L, segment.sourceEndMs - MEDIA_TRIM_MIN_SEGMENT_MS)
        updateSelectedSegment(segment.copy(sourceStartMs = start))
    }

    fun onSelectedEndChange(position: Float) {
        val current = mutableState.value
        val segment = current.selectedSegment ?: return
        if (!current.ready || editingLocked()) return
        val end = position.roundToLong()
            .coerceIn(segment.sourceStartMs + MEDIA_TRIM_MIN_SEGMENT_MS, current.durationMs)
        updateSelectedSegment(segment.copy(sourceEndMs = end))
    }

    fun setSegmentSpeed(segmentId: String, speed: Float) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val segment = current.segments.firstOrNull { it.id == segmentId } ?: return
        if (!speed.isFinite() || speed !in MEDIA_TRIM_MIN_SPEED..MEDIA_TRIM_MAX_SPEED) {
            mutableState.update { it.copy(notice = "变速范围仅支持 0.25× – 4×") }
            return
        }
        updateSelectedSegment(segment.copy(speed = speed), segmentId)
    }

    fun splitAtPlayhead() {
        val current = mutableState.value
        val segment = current.selectedSegment ?: return
        if (!current.ready || editingLocked()) return
        val sourcePosition = trimTimelinePositionAt(current.segments, current.playheadTimelineMs)
            ?.takeIf { it.segment.id == segment.id }
            ?.sourcePositionMs
            ?: run {
                mutableState.update { it.copy(notice = "请先把播放头移到要分割的选段内") }
                return
            }
        val split = current.segments.splitAtSourcePosition(segment.id, sourcePosition)
        if (split == null) {
            mutableState.update { it.copy(notice = "分割点距选段边界至少需要 100 毫秒") }
            return
        }
        commitSegments(
            segments = split,
            selectedSegmentId = split[current.segments.indexOf(segment)].id,
            playheadTimelineMs = current.playheadTimelineMs,
            notice = "已在播放头处分割",
        )
    }

    fun deleteSegment(segmentId: String) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        if (current.segments.size <= 1) {
            mutableState.update { it.copy(notice = "至少需要保留一个选段") }
            return
        }
        val removedIndex = current.segments.indexOfFirst { it.id == segmentId }
        if (removedIndex < 0) return
        val remaining = current.segments.filterNot { it.id == segmentId }
        val selected = remaining[removedIndex.coerceAtMost(remaining.lastIndex)]
        commitSegments(
            segments = remaining,
            selectedSegmentId = selected.id,
            playheadTimelineMs = remaining.outputStartMs(selected.id) ?: 0,
            notice = "已删除选段",
        )
    }

    fun moveSegment(segmentId: String, targetIndex: Int) {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val moved = current.segments.moved(segmentId, targetIndex)
        if (moved == current.segments) return
        commitSegments(
            segments = moved,
            selectedSegmentId = segmentId,
            playheadTimelineMs = moved.outputStartMs(segmentId) ?: current.playheadTimelineMs,
            notice = "已调整片段顺序",
        )
    }

    fun moveSegmentBy(segmentId: String, offset: Int) {
        val current = mutableState.value
        val index = current.segments.indexOfFirst { it.id == segmentId }
        if (index >= 0) moveSegment(segmentId, index + offset)
    }

    fun addSegment() {
        val current = mutableState.value
        if (!current.ready || editingLocked()) return
        val uncovered = current.segments.firstUncoveredTrimRange(current.durationMs)
        val selected = current.selectedSegment
        val range = uncovered ?: selected?.let { segment ->
            val afterSelectionMs = segment.sourceEndMs + 1_000L
            when {
                current.durationMs - afterSelectionMs >= MEDIA_TRIM_MIN_SEGMENT_MS ->
                    afterSelectionMs to current.durationMs
                current.durationMs - segment.sourceEndMs >= MEDIA_TRIM_MIN_SEGMENT_MS ->
                    segment.sourceEndMs to current.durationMs
                else -> segment.sourceStartMs to segment.sourceEndMs
            }
        } ?: (0L to current.durationMs)
        val segment = TrimSegment(
            id = UUID.randomUUID().toString(),
            sourceStartMs = range.first,
            sourceEndMs = range.second,
        )
        val segments = current.segments + segment
        commitSegments(
            segments = segments,
            selectedSegmentId = segment.id,
            playheadTimelineMs = segments.outputStartMs(segment.id) ?: 0,
            notice = if (uncovered != null) {
                "已添加未覆盖区间，可拖动滑块精细裁切"
            } else {
                "源片已完整覆盖，已添加可复制的选段；请调整其起止时间"
            },
        )
    }

    fun seekToSelectionStart() {
        val current = mutableState.value
        val segmentId = current.selectedSegmentId ?: return
        current.segments.outputStartMs(segmentId)?.let(::seekToTimelinePosition)
    }

    fun seekToTimelinePosition(positionMs: Long) {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
        val position = positionMs.coerceIn(0L, current.timelineDurationMs)
        mutableState.update { it.copy(playheadTimelineMs = position) }
        // While the preview player is being rebuilt, only the playhead state matters; the new
        // player restores the current timeline position when it is created.
        if (pendingPreviewRecovery) return
        if (scrubbingActive && playerUsesMultiVideoPipeline) {
            // The GL FrameProcessor used for multi-video preview can time out when it receives a
            // seek for every pointer sample. Coalesce scrubbing seeks while keeping the playhead
            // state immediate, then flush the final position when the gesture ends.
            pendingScrubSeekMs = position
            if (scrubSeekJob?.isActive != true) {
                scrubSeekJob = viewModelScope.launch {
                    while (isActive) {
                        delay(MULTI_VIDEO_SCRUB_SEEK_INTERVAL_MS)
                        val target = pendingScrubSeekMs ?: break
                        pendingScrubSeekMs = null
                        player?.seekTo(target)
                    }
                }
            }
        } else {
            player?.seekTo(position)
        }
    }

    fun onPreviewPositionChange(position: Float) {
        seekToTimelinePosition(position.roundToLong())
    }

    fun onScrubbingChanged(scrubbing: Boolean) {
        scrubbingActive = scrubbing
        if (scrubbing) {
            previewJob?.cancel()
            scrubSeekJob?.cancel()
            scrubSeekJob = null
            pendingScrubSeekMs = null
            if (!pendingPreviewRecovery) {
                player?.pause()
                player?.setScrubbingModeEnabled(true)
            }
            if (mutableState.value.playing) {
                mutableState.update { it.copy(playing = false) }
            }
        } else {
            scrubSeekJob?.cancel()
            scrubSeekJob = null
            val finalSeek = pendingScrubSeekMs
            pendingScrubSeekMs = null
            if (pendingPreviewRecovery) {
                schedulePreviewRecovery()
                return
            }
            player?.setScrubbingModeEnabled(false)
            if (finalSeek != null) {
                player?.seekTo(finalSeek)
            }
        }
    }

    fun previewFromStart() {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running || pendingPreviewRecovery) return
        seekToTimelinePosition(0)
        if (current.source?.kind == MediaKind.GIF) {
            mutableState.update { it.copy(playing = true) }
            startGifPreviewMonitor()
        } else {
            val currentPlayer = player
            if (current.composition == null) {
                ensurePreviewComposition { currentPlayer?.play() }
            } else {
                currentPlayer?.play()
            }
        }
    }

    fun togglePreview() {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running || pendingPreviewRecovery) return
        if (current.source?.kind == MediaKind.GIF) {
            if (current.playing) {
                pausePreview()
            } else {
                if (current.playheadTimelineMs >= current.timelineDurationMs - 1L) {
                    seekToTimelinePosition(0)
                }
                mutableState.update { it.copy(playing = true) }
                startGifPreviewMonitor()
            }
            return
        }
        val currentPlayer = player ?: return
        if (currentPlayer.playWhenReady && currentPlayer.playbackState != Player.STATE_ENDED) {
            currentPlayer.pause()
        } else {
            if (
                currentPlayer.playbackState == Player.STATE_ENDED ||
                current.playheadTimelineMs >= current.timelineDurationMs - 40L
            ) {
                currentPlayer.seekTo(0)
                mutableState.update { it.copy(playheadTimelineMs = 0) }
            }
            if (current.composition == null) {
                ensurePreviewComposition { currentPlayer.play() }
            } else {
                currentPlayer.play()
            }
        }
    }

    fun export() {
        endCanvasEdit()
        val current = mutableState.value
        val source = current.source ?: return
        if (!current.ready || editingLocked()) return
        if (current.project != null && current.project.clips.none { clip ->
                clip.videoEnabled &&
                    current.project.track(clip.trackId)?.type == NleTrackType.VIDEO &&
                    current.project.track(clip.trackId)?.hidden == false &&
                    current.project.source(clip.sourceId)?.hasVideo == true
            }
        ) {
            mutableState.update { it.copy(notice = "时间轴上至少需要一个可见视频片段") }
            return
        }
        val task = sourceTask ?: return
        pausePreview()
        if (source.kind == MediaKind.GIF) {
            val project = current.project ?: return
            project.gifTimelineIssue()?.let { issue ->
                mutableState.update { it.copy(notice = issue) }
                return
            }
            val request = MediaTrimRequest(
                segments = project.toGifSegments(),
                exportKind = MediaTrimExportKind.EDIT,
                canvasItems = project.visibleCanvasItems(),
                projectName = current.projectName,
                exportOptions = current.exportOptions,
            )
            lastExportRequest = request
            repository.start(task, source.output, request)
            return
        }
        val canvasItems = normalizeCanvasItems(current.canvasItems, current.timelineDurationMs)
        val project = current.project?.copy(canvasItems = canvasItems)
        val request = MediaTrimRequest(
            segments = current.project?.let { listOf(TrimSegment("nle", 0, it.durationMs)) }
                ?: current.segments,
            canvasItems = canvasItems,
            project = project,
            projectName = current.projectName,
            exportOptions = current.exportOptions,
        )
        lastExportRequest = request
        repository.start(
            task,
            source.output,
            request,
        )
    }

    /** Exports exactly one selected GIF clip with canvas layers shifted to the clip-local origin. */
    fun exportSelectedClip() {
        endCanvasEdit()
        val current = mutableState.value
        val source = current.source ?: return
        if (!current.ready || editingLocked()) return
        if (source.kind != MediaKind.GIF) {
            mutableState.update { it.copy(notice = "仅 GIF 支持导出所选片段") }
            return
        }
        val project = current.project ?: return
        project.gifTimelineIssue()?.let { issue ->
            mutableState.update { it.copy(notice = issue) }
            return
        }
        val clip = project.selectedClipGroups(current.selectedClipIds)
            .singleOrNull()
            ?.singleOrNull()
            ?: return
        val task = sourceTask ?: return
        pausePreview()
        val canvasItems = shiftCanvasItemsForClip(
            items = project.visibleCanvasItems(),
            clipStartMs = clip.timelineStartMs,
            clipEndMs = clip.timelineEndMs,
            outputDurationMs = clip.outputDurationMs,
        )
        val request = MediaTrimRequest(
            segments = listOf(
                TrimSegment(
                    id = clip.id,
                    sourceStartMs = clip.sourceStartMs,
                    sourceEndMs = clip.sourceEndMs,
                    speed = clip.speed,
                ),
            ),
            exportKind = MediaTrimExportKind.CLIP,
            canvasItems = canvasItems,
            exportOptions = current.exportOptions,
        )
        lastExportRequest = request
        repository.start(task, source.output, request)
    }

    fun exportSegment(segmentId: String) {
        endCanvasEdit()
        val current = mutableState.value
        val source = current.source ?: return
        if (!current.ready || editingLocked()) return
        val segment = current.segments.firstOrNull { it.id == segmentId } ?: return
        val task = sourceTask ?: return
        pausePreview()
        val outputStartMs = current.segments.outputStartMs(segment.id) ?: 0L
        val outputEndMs = outputStartMs + segment.outputDurationMs
        val canvasItems = (current.project?.visibleCanvasItems(current.canvasItems) ?: current.canvasItems)
            .filter { it.endMs > outputStartMs && it.startMs < outputEndMs }
            .map { item ->
                item.copy(
                    startMs = (item.startMs - outputStartMs).coerceAtLeast(0L),
                    endMs = (item.endMs - outputStartMs).coerceAtMost(segment.outputDurationMs),
                )
            }
        val request = MediaTrimRequest(
            segments = listOf(segment),
            exportKind = MediaTrimExportKind.CLIP,
            canvasItems = canvasItems,
        )
        lastExportRequest = request
        repository.start(task, source.output, request)
    }

    /** Retries the exact last export request (including clip vs. full edit) after a failure. */
    fun retryExport() {
        endCanvasEdit()
        val current = mutableState.value
        val source = current.source ?: return
        if (!current.ready || editingLocked()) return
        val task = sourceTask ?: return
        val request = lastExportRequest
        if (request == null) {
            export()
            return
        }
        pausePreview()
        repository.start(task, source.output, request)
    }

    fun cancelExport() {
        repository.cancel()
    }

    fun clearNotice() {
        mutableState.update { it.copy(notice = null) }
    }

    fun close() {
        attached = false
        importJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        previewRecoveryJob?.cancel()
        scrubSeekJob?.cancel()
        pendingScrubSeekMs = null
        pendingPreviewRecovery = false
        previewRecoveryAttempts = 0
        scrubbingActive = false
        pausePreview()
        releasePlayer()
        canvasEditSnapshot = null
        videoTransformSnapshot = null
        canvasBrushItemId = null
        reversePreviewJob?.cancel()
        reversedPreviewKeys = emptyMap()
    }

    override fun onCleared() {
        attached = false
        loadJob?.cancel()
        importJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        previewRecoveryJob?.cancel()
        scrubSeekJob?.cancel()
        pendingScrubSeekMs = null
        pendingPreviewRecovery = false
        previewRecoveryAttempts = 0
        scrubbingActive = false
        releasePlayer()
        projectUndoStack.clear()
        projectRedoStack.clear()
        canvasUndoStack.clear()
        canvasRedoStack.clear()
        canvasEditSnapshot = null
        videoTransformSnapshot = null
        canvasBrushItemId = null
        reversePreviewJob?.cancel()
        reversedPreviewKeys = emptyMap()
        loadedKey = null
        if (!repository.state.value.running && !mutableState.value.projectSaving) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                MediaClipImporter.cleanup(context)
            }
        }
        super.onCleared()
    }

    private fun restoreVideoPreview(source: MediaTrimSource) {
        val current = mutableState.value
        val composition = current.composition ?: try {
            current.project?.let(::buildProjectComposition)
                ?: buildComposition(source, current.segments)
        } catch (error: Throwable) {
            mutableState.update {
                it.copy(previewError = "无法更新预览：${error.message ?: "未知错误"}")
            }
            return
        }
        if (current.composition == null) {
            mutableState.update { it.copy(composition = composition, previewReady = false) }
        }
        prepareVideo(source)
    }

    private fun prepareVideo(source: MediaTrimSource) {
        val composition = mutableState.value.composition ?: return
        val project = mutableState.value.project
        val videoSequences = project?.tracks?.count { track ->
            track.type == NleTrackType.VIDEO && project.clips.any { it.trackId == track.id }
        } ?: 0
        playerUsesMultiVideoPipeline = videoSequences > 1
        val playerBuilder = CompositionPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true)
            .experimentalSetEnableReplayableCache(true)
        if (playerUsesMultiVideoPipeline && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            playerBuilder
                .setNativeHardwareBufferHelpers(HardwareBufferJni.INSTANCE)
                .experimentalSetLateThresholdToDropInputUs(C.TIME_UNSET)
                .setFrameProcessorFactory(
                    DefaultGlFrameProcessor.Factory.Builder(context).build(),
                )
        } else if (playerUsesMultiVideoPipeline) {
            playerBuilder.setVideoGraphFactory(MultipleInputVideoGraph.Factory())
        }
        val newPlayer = playerBuilder.build()
        player = newPlayer
        newPlayer.addListener(object : Player.Listener {
            private fun isCurrentPlayer(): Boolean = player === newPlayer

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!isCurrentPlayer()) return
                when (playbackState) {
                    Player.STATE_READY -> {
                        previewRecoveryAttempts = 0
                        pendingPreviewRecovery = false
                        mutableState.update {
                            it.copy(previewReady = true, previewError = null)
                        }
                    }
                    Player.STATE_ENDED -> mutableState.update {
                        it.copy(playing = false, playheadTimelineMs = it.timelineDurationMs)
                    }
                    else -> mutableState.update { it.copy(previewReady = false) }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (!isCurrentPlayer()) return
                if (videoSize.width > 0 && videoSize.height > 0) {
                    mutableState.update { it.copy(width = videoSize.width, height = videoSize.height) }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isCurrentPlayer()) return
                mutableState.update { it.copy(playing = isPlaying) }
                if (isPlaying) startPreviewMonitor() else previewJob?.cancel()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!isCurrentPlayer()) return
                previewJob?.cancel()
                previewRecoveryJob?.cancel()
                val recoverable = isRecoverablePreviewError(error.errorCode, error)
                if (recoverable && previewRecoveryAttempts < MAX_PREVIEW_RECOVERY_ATTEMPTS) {
                    // FrameProcessor can time out while scrubbing a multi-video composition. The
                    // failure is transient; rebuild the player and restore the current timeline
                    // position instead of leaving the editor stuck on an error.
                    pendingPreviewRecovery = true
                    mutableState.update {
                        it.copy(playing = false, previewReady = false, previewError = null)
                    }
                    // Do not release the player from inside its own error callback; the delayed
                    // recovery rebuilds it on the main queue once the callback has returned.
                    if (!scrubbingActive) schedulePreviewRecovery()
                } else {
                    pendingPreviewRecovery = false
                    mutableState.update {
                        it.copy(
                            playing = false,
                            previewReady = false,
                            previewError = "无法预览此视频：${error.errorCodeName}",
                        )
                    }
                }
            }
        })
        try {
            newPlayer.setComposition(composition, mutableState.value.playheadTimelineMs)
            newPlayer.prepare()
        } catch (error: Exception) {
            mutableState.update {
                it.copy(previewError = "无法预览此视频：${error.message ?: "未知错误"}")
            }
        }
    }

    /** Rebuilds the preview player after a transient frame-processing failure. */
    private fun schedulePreviewRecovery(delayMs: Long = PREVIEW_RECOVERY_DELAY_MS) {
        previewRecoveryJob?.cancel()
        previewRecoveryJob = viewModelScope.launch {
            delay(delayMs)
            if (!pendingPreviewRecovery) return@launch
            if (scrubbingActive) {
                return@launch
            }
            val current = mutableState.value
            val source = current.source ?: return@launch
            if (source.kind != MediaKind.VIDEO) return@launch
            pendingPreviewRecovery = false
            previewRecoveryAttempts++
            releasePlayer()
            mutableState.update {
                it.copy(playing = false, previewReady = false, previewError = null)
            }
            restoreVideoPreview(source)
        }
    }

    /** Manual recovery action shown next to a persistent preview error. */
    fun retryPreview() {
        val current = mutableState.value
        val source = current.source ?: return
        if (source.kind != MediaKind.VIDEO) return
        previewRecoveryJob?.cancel()
        previewRecoveryAttempts = 0
        pendingPreviewRecovery = false
        releasePlayer()
        mutableState.update {
            it.copy(playing = false, previewReady = false, previewError = null)
        }
        if (scrubbingActive) {
            pendingPreviewRecovery = true
        } else {
            restoreVideoPreview(source)
        }
    }

    private fun updateSelectedSegment(updated: TrimSegment, selectedId: String = updated.id) {
        val current = mutableState.value
        if (current.segments.none { it.id == updated.id }) return
        val segments = current.segments.map { if (it.id == updated.id) updated else it }
        commitSegments(
            segments = segments,
            selectedSegmentId = selectedId,
            playheadTimelineMs = current.playheadTimelineMs,
        )
    }

    private fun canvasTimeLimitMs(current: MediaTrimEditorState): Long =
        if (current.source?.kind == MediaKind.GIF) {
            current.project?.videoContentEndMs()?.coerceAtLeast(1L) ?: current.timelineDurationMs
        } else {
            current.timelineDurationMs
        }

    private fun commitCanvasItems(
        items: List<MediaCanvasItem>,
        selectedId: String?,
        recordHistory: Boolean,
        notice: String? = null,
    ) {
        val current = mutableState.value
        if (current.source == null) return
        val isGif = current.source.kind == MediaKind.GIF
        val contentEndMs = current.project?.videoContentEndMs() ?: 0L
        val safeItems = if (isGif) {
            items.mapNotNull { item ->
                if (item.startMs >= contentEndMs) {
                    null
                } else {
                    item.copy(endMs = item.endMs.coerceAtMost(contentEndMs))
                }
            }
        } else {
            items
        }
        pausePreview()
        repository.clearResult()
        if (recordHistory) pushCanvasHistory(current.canvasItems)
        val updatedProject = current.project
            ?.ensureCanvasTracks(createIfMissing = false)
            ?.copy(canvasItems = safeItems)
            ?.let { if (isGif) it.normalizeGifProject() else it }
            ?.ensureCanvasTracks(createIfMissing = false)
        val finalItems = updatedProject?.canvasItems ?: safeItems
        mutableState.update {
            it.copy(
                project = updatedProject ?: it.project,
                canvasItems = finalItems,
                selectedCanvasItemId = selectedId,
                canUndoCanvas = canvasUndoStack.isNotEmpty(),
                canRedoCanvas = if (recordHistory) false else it.canRedoCanvas,
                projectDirty = true,
                notice = notice ?: it.notice,
            )
        }
    }

    private fun pushCanvasHistory(previous: List<MediaCanvasItem>) {
        if (canvasUndoStack.lastOrNull() == previous) return
        canvasUndoStack.addLast(previous)
        while (canvasUndoStack.size > MAX_CANVAS_HISTORY) canvasUndoStack.removeFirst()
        canvasRedoStack.clear()
    }

    private fun applyCanvasHistory(items: List<MediaCanvasItem>) {
        val current = mutableState.value
        canvasBrushItemId = null
        val isGif = current.source?.kind == MediaKind.GIF
        val contentEndMs = current.project?.videoContentEndMs() ?: 0L
        val safeItems = if (isGif) {
            items.mapNotNull { item ->
                if (item.startMs >= contentEndMs) {
                    null
                } else {
                    item.copy(endMs = item.endMs.coerceAtMost(contentEndMs))
                }
            }
        } else {
            items
        }
        repository.clearResult()
        val updatedProject = current.project
            ?.ensureCanvasTracks(createIfMissing = false)
            ?.copy(canvasItems = safeItems)
            ?.let { if (isGif) it.normalizeGifProject() else it }
            ?.ensureCanvasTracks(createIfMissing = false)
        val finalItems = updatedProject?.canvasItems ?: safeItems
        mutableState.update {
            it.copy(
                project = updatedProject ?: it.project,
                canvasItems = finalItems,
                selectedCanvasItemId = it.selectedCanvasItemId?.takeIf { selectedId ->
                    finalItems.any { item -> item.id == selectedId }
                },
                canUndoCanvas = canvasUndoStack.isNotEmpty(),
                canRedoCanvas = canvasRedoStack.isNotEmpty(),
                projectDirty = true,
            )
        }
    }

    private fun commitSegments(
        segments: List<TrimSegment>,
        selectedSegmentId: String,
        playheadTimelineMs: Long,
        notice: String? = null,
    ) {
        val current = mutableState.value
        val source = current.source ?: return
        pausePreview()
        repository.clearResult()
        val clampedPlayhead = playheadTimelineMs.coerceIn(0L, segments.totalOutputDurationMs())
        mutableState.update {
            it.copy(
                segments = segments,
                selectedSegmentId = selectedSegmentId,
                playheadTimelineMs = clampedPlayhead,
                // Canvas items keep their original timing; preview/export clamp them to the
                // current timeline so a transient shrink (delete/undo) never destroys layers.
                composition = null,
                previewReady = false,
                notice = notice ?: it.notice,
                previewError = null,
                projectDirty = true,
            )
        }
        if (source.kind == MediaKind.VIDEO) schedulePreviewUpdate()
    }

    /** Export/preview projection only: never store the truncated result back into editor state. */
    private fun normalizeCanvasItems(
        items: List<MediaCanvasItem>,
        timelineDurationMs: Long,
    ): List<MediaCanvasItem> = items.mapNotNull { item ->
        if (item.startMs >= timelineDurationMs) {
            null
        } else {
            item.copy(endMs = item.endMs.coerceAtMost(timelineDurationMs))
        }
    }

    private fun updateProject(project: NleProject) {
        commitProject(project)
    }

    private fun commitProject(
        project: NleProject,
        historySnapshot: NleProject? = null,
        preserveCanvasItems: Boolean = true,
    ) {
        val current = mutableState.value
        val isGif = current.source?.kind == MediaKind.GIF
        val candidate = (if (isGif) project.normalizeGifProject() else project)
            .ensureCanvasTracks(createIfMissing = false)
        if (candidate == current.project) return
        val canvasItems = if (isGif || !preserveCanvasItems) {
            candidate.canvasItems
        } else {
            // Preserve live canvas drafts while adopting any track ids assigned by migration.
            current.canvasItems.map { item ->
                val trackId = candidate.canvasItems.firstOrNull { it.id == item.id }?.trackId
                if (trackId != null && item.trackId != trackId) item.copy(trackId = trackId) else item
            }
        }
        val updatedProject = candidate.copy(canvasItems = canvasItems)
        // Undoing a canvas-track deletion must restore the layers that were removed with the
        // track, so the history entry keeps the pre-edit layers in that case.
        val before = (historySnapshot ?: current.project)?.let { previous ->
            previous.copy(
                canvasItems = if (preserveCanvasItems) canvasItems else previous.canvasItems,
            )
        }
        if (before != null) pushProjectHistory(before)
        pausePreview()
        repository.clearResult()
        mutableState.update {
            it.copy(
                project = updatedProject,
                selectedClipIds = updatedProject.expandClipSelection(it.selectedClipIds)
                    .filterTo(mutableSetOf()) { id -> updatedProject.clip(id) != null },
                selectedTrackId = it.selectedTrackId?.takeIf { id -> updatedProject.track(id) != null },
                playheadTimelineMs = it.playheadTimelineMs.coerceIn(0L, updatedProject.durationMs),
                canvasItems = canvasItems,
                selectedCanvasItemId = it.selectedCanvasItemId?.takeIf { id ->
                    canvasItems.any { item -> item.id == id }
                },
                composition = null,
                previewReady = false,
                canUndoProject = projectUndoStack.isNotEmpty(),
                canRedoProject = false,
                previewError = null,
                projectDirty = true,
            )
        }
        schedulePreviewUpdate()
        prepareReversedVideoPreview(mutableState.value)
    }

    private fun pushProjectHistory(previous: NleProject) {
        if (projectUndoStack.lastOrNull() == previous) return
        projectUndoStack.addLast(previous)
        while (projectUndoStack.size > MAX_CANVAS_HISTORY) projectUndoStack.removeFirst()
        projectRedoStack.clear()
    }

    private fun applyProjectHistory(project: NleProject) {
        val ensured = project.ensureCanvasTracks(createIfMissing = false)
        val canvasItems = ensured.canvasItems
        repository.clearResult()
        mutableState.update {
            it.copy(
                project = ensured,
                selectedClipIds = ensured.expandClipSelection(it.selectedClipIds)
                    .filterTo(mutableSetOf()) { id -> ensured.clip(id) != null },
                selectedTrackId = it.selectedTrackId?.takeIf { id -> ensured.track(id) != null },
                playheadTimelineMs = it.playheadTimelineMs.coerceIn(0L, ensured.durationMs),
                canvasItems = canvasItems,
                selectedCanvasItemId = it.selectedCanvasItemId?.takeIf { id ->
                    canvasItems.any { item -> item.id == id }
                },
                composition = null,
                previewReady = false,
                canUndoProject = projectUndoStack.isNotEmpty(),
                canRedoProject = projectRedoStack.isNotEmpty(),
                previewError = null,
                projectDirty = true,
            )
        }
        schedulePreviewUpdate()
        prepareReversedVideoPreview(mutableState.value)
    }

    private fun buildProjectComposition(project: NleProject): Composition {
        val reversedUris = mutableState.value.reversedClipUris.mapValues { (_, uri) -> Uri.parse(uri) }
        return NleCompositionBuilder.build(
            project = project,
            sourceUris = project.sources.associate { source -> source.id to Uri.parse(source.uri) },
            canvasItems = emptyList(),
            reversedVideoUris = reversedUris.filterKeys { id ->
                project.clip(id)?.videoEnabled == true
            },
            reversedAudioUris = reversedUris.filterKeys { id ->
                project.clip(id)?.audioEnabled == true
            },
            transformProvider = NleVideoTransformProvider { mutableState.value.project },
        )
    }

    private fun buildComposition(
        source: MediaTrimSource,
        segments: List<TrimSegment>,
    ): Composition {
        val maximumFrameRate = source.fps?.roundToInt()?.coerceIn(1, 60) ?: 60
        return mediaTrimComposition(
            uri = Uri.parse(source.output.uri),
            segments = segments,
            sourceDurationMs = source.durationMs ?: currentDurationMs(),
            hasAudio = source.hasAudio,
            maximumFrameRate = maximumFrameRate,
        )
    }

    private fun currentDurationMs(): Long = mutableState.value.durationMs

    private fun schedulePreviewUpdate() {
        val currentPlayer = player ?: return
        previewUpdateJob?.cancel()
        previewUpdateJob = viewModelScope.launch {
            delay(120)
            ensurePreviewComposition(cancelPending = false)
        }
    }

    private fun ensurePreviewComposition(
        cancelPending: Boolean = true,
        onReady: () -> Unit = {},
    ) {
        val currentPlayer = player ?: return
        if (cancelPending) previewUpdateJob?.cancel()
        previewUpdateJob = viewModelScope.launch {
            val current = mutableState.value
            val source = current.source ?: return@launch
            try {
                val composition = withContext(Dispatchers.Default) {
                    current.project?.let(::buildProjectComposition)
                        ?: buildComposition(source, current.segments)
                }
                mutableState.update { it.copy(composition = composition, previewReady = false) }
                // A player created for one video sequence uses SingleInputVideoGraph, which
                // rejects a second video sequence. Recreate the player whenever the number of
                // populated video tracks crosses that boundary.
                val needsMultipleVideoGraph = current.project?.let { project ->
                    project.tracks.count { track ->
                        track.type == NleTrackType.VIDEO &&
                            project.clips.any { clip -> clip.trackId == track.id }
                    } > 1
                } ?: false
                if (needsMultipleVideoGraph != playerUsesMultiVideoPipeline) {
                    releasePlayer()
                    prepareVideo(source)
                    onReady()
                    return@launch
                }
                currentPlayer.setComposition(
                    composition,
                    mutableState.value.playheadTimelineMs.coerceIn(0L, mutableState.value.timelineDurationMs),
                )
                currentPlayer.prepare()
                previewRecoveryAttempts = 0
                pendingPreviewRecovery = false
                onReady()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(previewError = "无法更新预览：${error.message ?: "未知错误"}")
                }
            }
        }
    }

    private fun startPreviewMonitor() {
        previewJob?.cancel()
        val currentPlayer = player ?: return
        previewJob = viewModelScope.launch {
            while (isActive && currentPlayer.isPlaying) {
                val position = currentPlayer.currentPosition
                    .coerceIn(0L, mutableState.value.timelineDurationMs)
                mutableState.update { it.copy(playheadTimelineMs = position) }
                delay(16)
            }
        }
    }

    private fun startGifPreviewMonitor() {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            var previousElapsedMs = SystemClock.elapsedRealtime()
            while (isActive && mutableState.value.playing) {
                delay(33)
                val nowElapsedMs = SystemClock.elapsedRealtime()
                val elapsedMs = nowElapsedMs - previousElapsedMs
                previousElapsedMs = nowElapsedMs
                val current = mutableState.value
                val durationMs = current.timelineDurationMs
                if (durationMs <= 0L) break
                val next = current.playheadTimelineMs + elapsedMs
                mutableState.update {
                    it.copy(
                        playheadTimelineMs = if (next >= durationMs) next % durationMs else next,
                    )
                }
            }
        }
    }

    fun pausePreview() {
        previewJob?.cancel()
        player?.pause()
        mutableState.update { it.copy(playing = false) }
    }

    private fun releasePlayer() {
        val oldPlayer = player
        player = null
        playerUsesMultiVideoPipeline = false
        oldPlayer?.release()
    }

    private companion object {
        const val MAX_CANVAS_HISTORY = 50
        const val MAX_PREVIEW_RECOVERY_ATTEMPTS = 2
        const val PREVIEW_RECOVERY_DELAY_MS = 150L
        const val MULTI_VIDEO_SCRUB_SEEK_INTERVAL_MS = 40L
    }
}

/**
 * Frame-processor timeouts are transient in Media3's GL preview pipeline (especially while
 * scrubbing multi-video compositions), so the editor rebuilds the player instead of surfacing a
 * dead-end error. Permanent failures (missing files, unsupported codecs) are not auto-retried.
 */
internal fun isRecoverablePreviewError(errorCode: Int, cause: Throwable?): Boolean {
    if (
        errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED
    ) {
        return true
    }
    var current = cause
    while (current != null) {
        if (current is TimeoutException || current is VideoFrameProcessingException) return true
        current = current.cause
    }
    return false
}
