@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double? = null,
    val canvasItems: List<MediaCanvasItem> = emptyList(),
    val selectedCanvasItemId: String? = null,
    val canvasTool: MediaCanvasTool = MediaCanvasTool.SELECT,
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
) {
    val selectedSegment: TrimSegment?
        get() = segments.firstOrNull { it.id == selectedSegmentId }

    val timelineDurationMs: Long
        get() = segments.totalOutputDurationMs()

    val canSplitSelected: Boolean
        get() {
            val segment = selectedSegment ?: return false
            val position = trimTimelinePositionAt(segments, playheadTimelineMs) ?: return false
            return position.segment.id == segment.id &&
                position.sourcePositionMs - segment.sourceStartMs >= MEDIA_TRIM_MIN_SEGMENT_MS &&
                segment.sourceEndMs - position.sourcePositionMs >= MEDIA_TRIM_MIN_SEGMENT_MS
        }

    // Kept as convenient read-only aliases for callers that still display the selected range.
    val startPositionMs: Long
        get() = selectedSegment?.sourceStartMs ?: 0

    val endPositionMs: Long
        get() = selectedSegment?.sourceEndMs ?: 0

    val selectedCanvasItem: MediaCanvasItem?
        get() = canvasItems.firstOrNull { it.id == selectedCanvasItemId }
}

@HiltViewModel
class MediaTrimViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: MediaTrimRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MediaTrimEditorState())
    val state = mutableState.asStateFlow()
    val exportState = repository.state

    private var player: CompositionPlayer? = null
    private var loadJob: Job? = null
    private var previewJob: Job? = null
    private var previewUpdateJob: Job? = null
    private var sourceTask: DownloadTask? = null
    private val canvasUndoStack = ArrayDeque<List<MediaCanvasItem>>()
    private val canvasRedoStack = ArrayDeque<List<MediaCanvasItem>>()
    private var canvasEditSnapshot: List<MediaCanvasItem>? = null

    val previewPlayer: CompositionPlayer?
        get() = player

    fun load(task: DownloadTask, output: DownloadOutput) {
        loadJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        releasePlayer()
        canvasUndoStack.clear()
        canvasRedoStack.clear()
        canvasEditSnapshot = null
        sourceTask = task
        repository.clearResult()
        mutableState.value = MediaTrimEditorState()
        loadJob = viewModelScope.launch {
            try {
                val source = repository.inspectSource(task, output)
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
                mutableState.value = MediaTrimEditorState(
                    loading = false,
                    ready = true,
                    source = source,
                    durationMs = durationMs,
                    segments = listOf(initialSegment),
                    selectedSegmentId = initialSegment.id,
                    width = source.width,
                    height = source.height,
                    fps = source.fps,
                    composition = if (source.kind == MediaKind.VIDEO) {
                        buildComposition(source, listOf(initialSegment))
                    } else {
                        null
                    },
                )
                if (source.kind == MediaKind.VIDEO) prepareVideo(source)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.value = mutableState.value.copy(
                    loading = false,
                    error = error.message ?: "无法读取媒体",
                )
            }
        }
    }

    fun selectSegment(segmentId: String) {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
        if (current.segments.none { it.id == segmentId }) return
        mutableState.update { it.copy(selectedSegmentId = segmentId, notice = null) }
    }

    fun setCanvasTool(tool: MediaCanvasTool) {
        if (repository.state.value.running) return
        mutableState.update { it.copy(canvasTool = tool, notice = null) }
    }

    fun setCanvasColor(color: Int) {
        if (repository.state.value.running) return
        mutableState.update { it.copy(canvasColor = color) }
    }

    fun setCanvasStrokeWidth(width: Float) {
        if (repository.state.value.running) return
        val safeWidth = width.coerceIn(0.001f, 0.1f)
        mutableState.update { it.copy(canvasStrokeWidth = safeWidth) }
    }

    fun selectCanvasItem(itemId: String?) {
        val current = mutableState.value
        if (itemId != null && current.canvasItems.none { it.id == itemId }) return
        mutableState.update { it.copy(selectedCanvasItemId = itemId) }
    }

    fun addCanvasItem(item: MediaCanvasItem) {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
        val safeStart = item.startMs.coerceIn(0L, (current.timelineDurationMs - 1L).coerceAtLeast(0L))
        val safeItem = item.copy(
            startMs = safeStart,
            endMs = item.endMs.coerceIn(safeStart + 1L, current.timelineDurationMs),
        )
        if (safeItem.startMs >= safeItem.endMs) return
        commitCanvasItems(
            items = current.canvasItems + safeItem,
            selectedId = safeItem.id,
            recordHistory = true,
        )
    }

    fun updateCanvasItem(item: MediaCanvasItem) {
        val current = mutableState.value
        if (current.canvasItems.none { it.id == item.id }) return
        commitCanvasItems(
            items = current.canvasItems.map { if (it.id == item.id) item else it },
            selectedId = item.id,
            recordHistory = true,
        )
    }

    fun beginCanvasEdit() {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
        if (canvasEditSnapshot == null) {
            canvasEditSnapshot = current.canvasItems
            pausePreview()
        }
    }

    fun updateCanvasItemDraft(item: MediaCanvasItem) {
        val current = mutableState.value
        if (current.canvasItems.none { it.id == item.id }) return
        mutableState.update {
            it.copy(
                canvasItems = it.canvasItems.map { existing -> if (existing.id == item.id) item else existing },
                selectedCanvasItemId = item.id,
            )
        }
    }

    fun endCanvasEdit() {
        val before = canvasEditSnapshot ?: return
        canvasEditSnapshot = null
        if (before != mutableState.value.canvasItems) {
            pushCanvasHistory(before)
            mutableState.update {
                it.copy(
                    canUndoCanvas = canvasUndoStack.isNotEmpty(),
                    canRedoCanvas = false,
                )
            }
        }
    }

    fun deleteCanvasItem(itemId: String) {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
        if (current.canvasItems.none { it.id == itemId }) return
        commitCanvasItems(
            items = current.canvasItems.filterNot { it.id == itemId },
            selectedId = null,
            recordHistory = true,
            notice = "已删除画布元素",
        )
    }

    fun undoCanvas() {
        if (repository.state.value.running) return
        val previous = canvasUndoStack.removeLastOrNull() ?: return
        canvasRedoStack.addLast(mutableState.value.canvasItems)
        applyCanvasHistory(previous)
    }

    fun redoCanvas() {
        if (repository.state.value.running) return
        val next = canvasRedoStack.removeLastOrNull() ?: return
        canvasUndoStack.addLast(mutableState.value.canvasItems)
        applyCanvasHistory(next)
    }

    fun onSelectedStartChange(position: Float) {
        val current = mutableState.value
        val segment = current.selectedSegment ?: return
        if (!current.ready || repository.state.value.running) return
        val start = position.roundToLong()
            .coerceIn(0L, segment.sourceEndMs - MEDIA_TRIM_MIN_SEGMENT_MS)
        updateSelectedSegment(segment.copy(sourceStartMs = start))
    }

    fun onSelectedEndChange(position: Float) {
        val current = mutableState.value
        val segment = current.selectedSegment ?: return
        if (!current.ready || repository.state.value.running) return
        val end = position.roundToLong()
            .coerceIn(segment.sourceStartMs + MEDIA_TRIM_MIN_SEGMENT_MS, current.durationMs)
        updateSelectedSegment(segment.copy(sourceEndMs = end))
    }

    fun setSegmentSpeed(segmentId: String, speed: Float) {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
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
        if (!current.ready || repository.state.value.running) return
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
        if (!current.ready || repository.state.value.running) return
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
        if (!current.ready || repository.state.value.running) return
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
        if (!current.ready || repository.state.value.running) return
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
        player?.seekTo(position)
    }

    fun onPreviewPositionChange(position: Float) {
        seekToTimelinePosition(position.roundToLong())
    }

    fun onScrubbingChanged(scrubbing: Boolean) {
        player?.setScrubbingModeEnabled(scrubbing)
    }

    fun previewFromStart() {
        val current = mutableState.value
        if (!current.ready || repository.state.value.running) return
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
        if (!current.ready || repository.state.value.running) return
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
        if (!current.ready || repository.state.value.running) return
        val task = sourceTask ?: return
        pausePreview()
        repository.start(
            task,
            source.output,
            MediaTrimRequest(
                current.segments,
                canvasItems = normalizeCanvasItems(current.canvasItems, current.timelineDurationMs),
            ),
        )
    }

    fun exportSegment(segmentId: String) {
        endCanvasEdit()
        val current = mutableState.value
        val source = current.source ?: return
        if (!current.ready || repository.state.value.running) return
        val segment = current.segments.firstOrNull { it.id == segmentId } ?: return
        val task = sourceTask ?: return
        pausePreview()
        val outputStartMs = current.segments.outputStartMs(segment.id) ?: 0L
        val outputEndMs = outputStartMs + segment.outputDurationMs
        val canvasItems = current.canvasItems
            .filter { it.endMs > outputStartMs && it.startMs < outputEndMs }
            .map { item ->
                item.copy(
                    startMs = (item.startMs - outputStartMs).coerceAtLeast(0L),
                    endMs = (item.endMs - outputStartMs).coerceAtMost(segment.outputDurationMs),
                )
            }
        repository.start(
            task,
            source.output,
            MediaTrimRequest(
                segments = listOf(segment),
                exportKind = MediaTrimExportKind.CLIP,
                canvasItems = canvasItems,
            ),
        )
    }

    fun cancelExport() {
        repository.cancel()
    }

    fun clearNotice() {
        mutableState.update { it.copy(notice = null) }
    }

    fun close() {
        loadJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        releasePlayer()
        canvasUndoStack.clear()
        canvasRedoStack.clear()
        canvasEditSnapshot = null
    }

    override fun onCleared() {
        loadJob?.cancel()
        previewJob?.cancel()
        previewUpdateJob?.cancel()
        releasePlayer()
        super.onCleared()
    }

    private fun prepareVideo(source: MediaTrimSource) {
        val composition = mutableState.value.composition ?: return
        val newPlayer = CompositionPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true)
            .experimentalSetEnableReplayableCache(true)
            .build()
        player = newPlayer
        newPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> mutableState.update { it.copy(previewReady = true) }
                    Player.STATE_ENDED -> mutableState.update {
                        it.copy(playing = false, playheadTimelineMs = it.timelineDurationMs)
                    }
                    else -> mutableState.update { it.copy(previewReady = false) }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    mutableState.update { it.copy(width = videoSize.width, height = videoSize.height) }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                mutableState.update { it.copy(playing = isPlaying) }
                if (isPlaying) startPreviewMonitor() else previewJob?.cancel()
            }

            override fun onPlayerError(error: PlaybackException) {
                previewJob?.cancel()
                mutableState.update {
                    it.copy(
                        playing = false,
                        previewReady = false,
                        previewError = "无法预览此视频：${error.errorCodeName}",
                    )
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

    private fun commitCanvasItems(
        items: List<MediaCanvasItem>,
        selectedId: String?,
        recordHistory: Boolean,
        notice: String? = null,
    ) {
        val current = mutableState.value
        val source = current.source ?: return
        if (items.any { it.endMs > current.timelineDurationMs }) return
        pausePreview()
        repository.clearResult()
        if (recordHistory) pushCanvasHistory(current.canvasItems)
        mutableState.update {
            it.copy(
                canvasItems = items,
                selectedCanvasItemId = selectedId,
                canUndoCanvas = canvasUndoStack.isNotEmpty(),
                canRedoCanvas = if (recordHistory) false else it.canRedoCanvas,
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
        val normalizedItems = normalizeCanvasItems(items, current.timelineDurationMs)
        repository.clearResult()
        mutableState.update {
            it.copy(
                canvasItems = normalizedItems,
                selectedCanvasItemId = it.selectedCanvasItemId?.takeIf { selectedId ->
                    normalizedItems.any { item -> item.id == selectedId }
                },
                canUndoCanvas = canvasUndoStack.isNotEmpty(),
                canRedoCanvas = canvasRedoStack.isNotEmpty(),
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
        val timelineDurationMs = segments.totalOutputDurationMs()
        val canvasItems = normalizeCanvasItems(current.canvasItems, timelineDurationMs)
        val timelineDurationChanged = timelineDurationMs != current.timelineDurationMs
        if (timelineDurationChanged) {
            canvasUndoStack.clear()
            canvasRedoStack.clear()
        }
        mutableState.update {
            it.copy(
                segments = segments,
                selectedSegmentId = selectedSegmentId,
                playheadTimelineMs = clampedPlayhead,
                canvasItems = canvasItems,
                selectedCanvasItemId = it.selectedCanvasItemId?.takeIf { selectedId ->
                    canvasItems.any { item -> item.id == selectedId }
                },
                canUndoCanvas = if (timelineDurationChanged) false else it.canUndoCanvas,
                canRedoCanvas = if (timelineDurationChanged) false else it.canRedoCanvas,
                composition = null,
                previewReady = false,
                notice = notice ?: it.notice,
                previewError = null,
            )
        }
        if (source.kind == MediaKind.VIDEO) schedulePreviewUpdate()
    }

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
                    buildComposition(source, current.segments)
                }
                mutableState.update { it.copy(composition = composition, previewReady = false) }
                currentPlayer.setComposition(
                    composition,
                    mutableState.value.playheadTimelineMs.coerceIn(0L, mutableState.value.timelineDurationMs),
                )
                currentPlayer.prepare()
                onReady()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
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

    private fun pausePreview() {
        previewJob?.cancel()
        player?.pause()
        mutableState.update { it.copy(playing = false) }
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

    private companion object {
        const val MAX_CANVAS_HISTORY = 50
    }
}
