package dev.volumen.android.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.volumen.model.MediaKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

private const val NLE_TIMELINE_HEADER_WIDTH_DP = 96
private const val NLE_TIMELINE_RULER_HEIGHT_DP = 28
private const val NLE_TIMELINE_TRACK_HEIGHT_DP = 56
private const val NLE_TIMELINE_COMPACT_RULER_HEIGHT_DP = 24
private const val NLE_TIMELINE_COMPACT_TRACK_HEIGHT_DP = 48
private const val NLE_TIMELINE_COMPACT_CLIP_HEIGHT_DP = 40
private const val NLE_TIMELINE_COMPACT_CANVAS_ITEM_HEIGHT_DP = 36
private const val NLE_CANVAS_ROW_KEY = "__nle_canvas_layer__"

private val NleVideoClipColor = Color(0xFF65452F)
private val NleAudioClipColor = Color(0xFF28504A)
private val NleCanvasClipColor = Color(0xFF493A55)
private val NleVideoAccent = Color(0xFFE0A56E)
private val NleAudioAccent = Color(0xFF86C9B8)
private val NleCanvasAccent = Color(0xFFC7A6DD)

private enum class NleClipDragMode { MOVE, TRIM_START, TRIM_END }

private data class NleClipDraft(
    val clipId: String,
    val mode: NleClipDragMode,
    val startMs: Long,
    val endMs: Long,
)

private data class NleMenuAction(
    val label: String,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

private data class NleDragSession(
    val clipId: String,
    val mode: NleClipDragMode,
    val movingClipIds: Set<String>,
    val downContentX: Float,
    val downContentY: Float,
    val pointerDeltaPx: Float = 0f,
    val scrollDeltaPx: Float = 0f,
    val pointerContentY: Float = downContentY,
)

private data class NleTimelineRow(
    val key: String,
    val track: NleTrack? = null,
    val canvas: Boolean = false,
)

/**
 * Multi-track timeline. Track headers stay pinned while all ruler, clip and playhead content
 * shares one horizontal scroll. Clip edits are previewed locally and committed only when the
 * drag ends, so a rejected overlap naturally snaps back to the ViewModel value. [compact] trims
 * the title row and row heights so the timeline keeps a usable height in landscape.
 */
@Composable
internal fun NleTimeline(
    state: MediaTrimEditorState,
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    onSelectClip: (String) -> Unit,
    onSelectClipGroup: (String) -> Unit,
    onSelectTrack: (String) -> Unit,
    onMoveClips: (Set<String>, String, Long, String?) -> Unit,
    onTrimClipStart: (String, Long) -> Unit,
    onTrimClipEnd: (String, Long) -> Unit,
    onSeek: (Long) -> Unit,
    onSelectCanvasItem: (String) -> Unit,
    onToggleTrackMuted: (String) -> Unit,
    onToggleTrackHidden: (String) -> Unit,
    onClearClipSelection: () -> Unit,
    onDuplicateSelected: () -> Unit,
    onUnlinkSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onRequestSpeedPanel: () -> Unit,
    onRequestTrimPanel: () -> Unit,
    onAddVideoTrack: () -> Unit,
    onAddAudioTrack: () -> Unit,
    onRequestRenameTrack: (String) -> Unit,
    onRequestDeleteTrack: (String) -> Unit,
    onSplitSelected: () -> Unit = {},
    onMoveSelectedClipBy: (Int) -> Unit = {},
    onExportSelectedClip: () -> Unit = {},
    onScrubbingChanged: (Boolean) -> Unit = {},
    onViewportWidthChanged: (Dp) -> Unit = {},
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val project = state.project
    if (project == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .testTag("nle-timeline"),
            contentAlignment = Alignment.Center,
        ) {
            Text("时间轴尚未就绪", style = MaterialTheme.typography.bodySmall)
        }
        return
    }

    val rows = remember(project.tracks) {
        val video = project.tracks.filter { it.type == NleTrackType.VIDEO }.map {
            NleTimelineRow(key = it.id, track = it)
        }
        val audio = project.tracks.filter { it.type == NleTrackType.AUDIO }.map {
            NleTimelineRow(key = it.id, track = it)
        }
        video + NleTimelineRow(key = NLE_CANVAS_ROW_KEY, canvas = true) + audio
    }
    val verticalScrollState = rememberScrollState()
    val density = LocalDensity.current
    val contentDurationMs = maxOf(state.timelineDurationMs, 10_000L)
    val contentWidthPx = contentDurationMs * pixelsPerMs * density.density
    val rulerHeight = (if (compact) {
        NLE_TIMELINE_COMPACT_RULER_HEIGHT_DP
    } else {
        NLE_TIMELINE_RULER_HEIGHT_DP
    }).dp
    val trackHeight = (if (compact) {
        NLE_TIMELINE_COMPACT_TRACK_HEIGHT_DP
    } else {
        NLE_TIMELINE_TRACK_HEIGHT_DP
    }).dp
    val clipHeight = (if (compact) {
        NLE_TIMELINE_COMPACT_CLIP_HEIGHT_DP
    } else {
        NLE_TIMELINE_TRACK_HEIGHT_DP - 10
    }).dp
    val canvasItemHeight = (if (compact) {
        NLE_TIMELINE_COMPACT_CANVAS_ITEM_HEIGHT_DP
    } else {
        42
    }).dp
    val contentHeight = rulerHeight + trackHeight * rows.size
    val rulerHeightPx = with(density) { rulerHeight.toPx() }
    val trackHeightPx = with(density) { trackHeight.toPx() }
    val scrollOffsetState = rememberSaveable { mutableStateOf(0f) }
    val playheadContentPx = state.playheadTimelineMs * pixelsPerMs * density.density
    val playheadViewportXPx = playheadContentPx - scrollOffsetState.value
    var viewportWidthPx by remember { mutableStateOf(0) }
    val viewportWidthState = rememberUpdatedState(viewportWidthPx)
    val currentOnViewportWidthChanged by rememberUpdatedState(onViewportWidthChanged)
    val dragSessionState = remember { mutableStateOf<NleDragSession?>(null) }
    val dragSession = dragSessionState.value
    var dragTargetTrackId by remember { mutableStateOf<String?>(null) }
    var menuClipId by remember { mutableStateOf<String?>(null) }

    val snapCandidates = remember(project.clips, state.playheadTimelineMs) {
        buildList {
            add(state.playheadTimelineMs)
            project.clips.forEach { clip ->
                add(clip.timelineStartMs)
                add(clip.timelineEndMs)
            }
        }
    }
    val currentSnapCandidates by rememberUpdatedState(snapCandidates)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnScrubbingChanged by rememberUpdatedState(onScrubbingChanged)
    val currentContentDurationMs by rememberUpdatedState(contentDurationMs)
    val currentPixelsPerMs by rememberUpdatedState(pixelsPerMs)
    val currentPlayheadMs by rememberUpdatedState(state.playheadTimelineMs)
    val maxScrollPx = (contentWidthPx - viewportWidthPx).coerceAtLeast(0f)
    val visibleStartMs = (scrollOffsetState.value / density.density / pixelsPerMs).toLong()
    val visibleEndMs = ((scrollOffsetState.value + viewportWidthPx) / density.density / pixelsPerMs)
        .toLong()

    LaunchedEffect(contentWidthPx, viewportWidthPx) {
        scrollOffsetState.value = scrollOffsetState.value.coerceIn(0f, maxScrollPx)
    }

    LaunchedEffect(project.clips) {
        val session = dragSessionState.value ?: return@LaunchedEffect
        if (project.clip(session.clipId) == null) {
            dragSessionState.value = null
            dragTargetTrackId = null
        }
    }

    LaunchedEffect(dragSession != null) {
        if (dragSession == null) return@LaunchedEffect
        val edge = with(density) { 48.dp.toPx() }
        val maxStep = with(density) { 18.dp.toPx() }
        while (isActive) {
            val session = dragSessionState.value ?: break
            val width = viewportWidthState.value
            if (width > 0) {
                val pointerX = session.downContentX +
                    session.pointerDeltaPx -
                    scrollOffsetState.value
                val leftDistance = pointerX
                val rightDistance = width - pointerX
                val step = when {
                    leftDistance < edge ->
                        -maxStep * ((edge - leftDistance) / edge).coerceIn(0f, 1f)
                    rightDistance < edge ->
                        maxStep * ((edge - rightDistance) / edge).coerceIn(0f, 1f)
                    else -> 0f
                }
                if (step != 0f) {
                    val target = (scrollOffsetState.value + step).coerceIn(0f, maxScrollPx)
                    val consumed = target - scrollOffsetState.value
                    if (consumed != 0f) {
                        scrollOffsetState.value = target
                        dragSessionState.value = session.copy(
                            scrollDeltaPx = session.scrollDeltaPx + consumed,
                        )
                    }
                }
            }
            delay(16)
        }
    }

    var previousPixelsPerMs by remember { mutableStateOf(pixelsPerMs) }
    LaunchedEffect(pixelsPerMs) {
        val old = previousPixelsPerMs
        previousPixelsPerMs = pixelsPerMs
        if (old <= 0f || old == pixelsPerMs) return@LaunchedEffect
        val width = viewportWidthState.value
        if (width <= 0) return@LaunchedEffect
        val oldWidth = contentDurationMs * old * density.density
        val newWidth = contentDurationMs * pixelsPerMs * density.density
        if (oldWidth <= 0f) return@LaunchedEffect
        val center = scrollOffsetState.value + width / 2f
        val ratio = (center / oldWidth).coerceIn(0f, 1f)
        val target = (ratio * newWidth - width / 2f)
            .coerceIn(0f, (newWidth - width).coerceAtLeast(0f))
        scrollOffsetState.value = target
    }

    fun primaryDraftFor(session: NleDragSession): NleClipDraft? {
        val clip = project.clip(session.clipId) ?: return null
        val deltaMs = ((session.pointerDeltaPx + session.scrollDeltaPx) /
            density.density / pixelsPerMs).roundToLong()
        return previewClipDraft(
            clip = clip,
            mode = session.mode,
            deltaMs = deltaMs,
            sourceDurationMs = project.source(clip.sourceId)?.durationMs,
            contentDurationMs = contentDurationMs,
            snapCandidates = if (snappingEnabled) currentSnapCandidates else emptyList(),
            snapThresholdMs = if (snappingEnabled) 8f / pixelsPerMs else 0f,
        )
    }

    fun draftsFor(session: NleDragSession): Map<String, NleClipDraft> {
        val primary = project.clip(session.clipId) ?: return emptyMap()
        val primaryDraft = primaryDraftFor(session) ?: return emptyMap()
        val deltaMs = when (session.mode) {
            NleClipDragMode.MOVE,
            NleClipDragMode.TRIM_START,
            -> primaryDraft.startMs - primary.timelineStartMs
            NleClipDragMode.TRIM_END -> primaryDraft.endMs - primary.timelineEndMs
        }
        return project.clips
            .filter { it.id in session.movingClipIds }
            .associate { clip ->
                if (clip.id == primary.id) {
                    clip.id to primaryDraft
                } else {
                    val draft = when (session.mode) {
                        NleClipDragMode.MOVE -> {
                            val start = (clip.timelineStartMs + deltaMs)
                                .coerceIn(0L, contentDurationMs)
                            NleClipDraft(clip.id, session.mode, start, start + clip.outputDurationMs)
                        }
                        NleClipDragMode.TRIM_START -> {
                            val start = (clip.timelineStartMs + deltaMs)
                                .coerceIn(
                                    0L,
                                    (clip.timelineEndMs - NLE_MIN_CLIP_DURATION_MS)
                                        .coerceAtLeast(0L),
                                )
                            NleClipDraft(clip.id, session.mode, start, clip.timelineEndMs)
                        }
                        NleClipDragMode.TRIM_END -> {
                            val end = (clip.timelineEndMs + deltaMs)
                                .coerceAtLeast(clip.timelineStartMs + NLE_MIN_CLIP_DURATION_MS)
                            NleClipDraft(clip.id, session.mode, clip.timelineStartMs, end)
                        }
                    }
                    clip.id to draft
                }
            }
    }

    fun targetTrackAt(contentY: Float, clipId: String): String? {
        val rowIndex = ((contentY - rulerHeightPx) / trackHeightPx).toInt()
        val row = rows.getOrNull(rowIndex) ?: return null
        val track = row.track ?: return null
        val clip = project.clip(clipId) ?: return null
        if (track.id == clip.trackId) return null
        val source = project.source(clip.sourceId) ?: return null
        val compatible = when (track.type) {
            NleTrackType.VIDEO -> clip.videoEnabled && source.hasVideo
            NleTrackType.AUDIO -> clip.audioEnabled && source.hasAudio
        }
        return if (compatible) track.id else null
    }

    val dragDrafts: Map<String, NleClipDraft> = dragSession?.let(::draftsFor).orEmpty()
    val selectedGroups = project.selectedClipGroups(state.selectedClipIds)
    val videoTrackCount = project.tracks.count { it.type == NleTrackType.VIDEO }
    val audioTrackCount = project.tracks.count { it.type == NleTrackType.AUDIO }
    val canUnlink = project.clips.any { it.id in state.selectedClipIds && it.linkGroupId != null }
    val isGif = state.source?.kind == MediaKind.GIF
    val sortedClips = project.clips.sortedBy { it.timelineStartMs }
    val singleSelectedClip = selectedGroups.singleOrNull()?.singleOrNull()
    val singleSelectedIndex = singleSelectedClip
        ?.let { clip -> sortedClips.indexOfFirst { it.id == clip.id } }
        ?: -1
    val clipMenuActions = buildList {
        if (isGif) {
            add(
                NleMenuAction(
                    label = "在播放头分割",
                    enabled = state.canSplitSelected,
                    onClick = onSplitSelected,
                ),
            )
        }
        add(
            NleMenuAction(
                label = "复制",
                enabled = selectedGroups.isNotEmpty(),
                onClick = onDuplicateSelected,
            ),
        )
        if (isGif) {
            add(
                NleMenuAction(
                    label = "前移",
                    enabled = singleSelectedClip != null && singleSelectedIndex > 0,
                    onClick = { onMoveSelectedClipBy(-1) },
                ),
            )
            add(
                NleMenuAction(
                    label = "后移",
                    enabled = singleSelectedClip != null &&
                        singleSelectedIndex >= 0 &&
                        singleSelectedIndex < sortedClips.lastIndex,
                    onClick = { onMoveSelectedClipBy(1) },
                ),
            )
        } else {
            add(
                NleMenuAction(
                    label = "取消链接",
                    enabled = canUnlink,
                    onClick = onUnlinkSelected,
                ),
            )
        }
        add(
            NleMenuAction(
                label = "变速…",
                enabled = selectedGroups.isNotEmpty(),
                onClick = onRequestSpeedPanel,
            ),
        )
        add(
            NleMenuAction(
                label = "精确裁剪…",
                enabled = selectedGroups.size == 1,
                onClick = onRequestTrimPanel,
            ),
        )
        if (isGif) {
            add(
                NleMenuAction(
                    label = "导出此片段",
                    enabled = singleSelectedClip != null,
                    onClick = onExportSelectedClip,
                ),
            )
        }
        add(
            NleMenuAction(
                label = "删除",
                enabled = selectedGroups.isNotEmpty(),
                destructive = true,
                onClick = onDeleteSelected,
            ),
        )
    }

    fun scrubModifier(originXPx: () -> Float): Modifier = Modifier.pointerInput(
        enabled,
    ) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            down.consume()
            val originPx = originXPx()
            var lastX = down.position.x
            fun positionAt(x: Float): Long = ((x + originPx) / density.density / currentPixelsPerMs)
                .roundToLong()
                .coerceIn(0L, currentContentDurationMs.coerceAtLeast(1L))

            currentOnScrubbingChanged(true)
            currentOnSeek(positionAt(down.position.x))
            var completed = false
            try {
                val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    change.consume()
                }
                if (drag != null) {
                    horizontalDrag(drag.id) { change ->
                        lastX = change.position.x
                        currentOnSeek(positionAt(change.position.x))
                        change.consume()
                    }
                }
                completed = true
            } finally {
                currentOnScrubbingChanged(false)
                if (!completed) currentOnSeek(positionAt(lastX))
            }
        }
    }

    fun playheadDragModifier(): Modifier = Modifier.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            down.consume()
            val startMs = currentPlayheadMs
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                change.consume()
            } ?: return@awaitEachGesture
            var totalPx = drag.position.x - down.position.x
            fun positionAt(deltaPx: Float): Long =
                (startMs + deltaPx / density.density / currentPixelsPerMs)
                    .roundToLong()
                    .coerceIn(0L, currentContentDurationMs.coerceAtLeast(1L))
            currentOnScrubbingChanged(true)
            currentOnSeek(positionAt(totalPx))
            var completed = false
            try {
                horizontalDrag(drag.id) { change ->
                    totalPx += change.positionChange().x
                    currentOnSeek(positionAt(totalPx))
                    change.consume()
                }
                completed = true
            } finally {
                currentOnScrubbingChanged(false)
                if (!completed) currentOnSeek(positionAt(totalPx))
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .testTag("nle-timeline")
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!compact) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("时间轴", style = MaterialTheme.typography.titleSmall)
                val selectionLabel = if (state.selectedClipIds.isEmpty()) {
                    ""
                } else {
                    " · 已选 ${state.selectedClipIds.size}"
                }
                val gifHint = if (isGif) " · 自动首尾相接" else ""
                Text(
                    "${project.clips.size} 片段$selectionLabel · " +
                        "${formatTrimTime(project.durationMs)}$gifHint",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            Row(modifier = Modifier.fillMaxSize().verticalScroll(verticalScrollState)) {
                Column(
                    modifier = Modifier
                        .width(NLE_TIMELINE_HEADER_WIDTH_DP.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(rulerHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "轨道",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    rows.forEach { row ->
                        if (row.canvas) {
                            NleCanvasTrackHeader(
                                itemCount = state.canvasItems.size,
                                selected = state.selectedCanvasItemId != null,
                                emphasized = state.editorMode == NleEditorMode.CANVAS,
                                modifier = Modifier.height(trackHeight),
                            )
                        } else {
                            val track = requireNotNull(row.track)
                            NleTrackHeader(
                                track = track,
                                selected = state.selectedTrackId == track.id,
                                emphasized = false,
                                enabled = enabled,
                                onSelect = { onSelectTrack(track.id) },
                                onLongPress = { onSelectTrack(track.id) },
                                menuActions = buildList {
                                    if (isGif) {
                                        add(
                                            NleMenuAction(
                                                label = "重命名轨道",
                                                onClick = { onRequestRenameTrack(track.id) },
                                            ),
                                        )
                                    } else {
                                        add(
                                            NleMenuAction(
                                                label = "新增视频轨",
                                                enabled = videoTrackCount < NLE_MAX_TRACKS_PER_TYPE,
                                                onClick = onAddVideoTrack,
                                            ),
                                        )
                                        add(
                                            NleMenuAction(
                                                label = "新增音频轨",
                                                enabled = audioTrackCount < NLE_MAX_TRACKS_PER_TYPE,
                                                onClick = onAddAudioTrack,
                                            ),
                                        )
                                        add(
                                            NleMenuAction(
                                                label = if (track.muted) "取消静音轨道" else "静音轨道",
                                                onClick = { onToggleTrackMuted(track.id) },
                                            ),
                                        )
                                        if (track.type == NleTrackType.VIDEO) {
                                            add(
                                                NleMenuAction(
                                                    label = if (track.hidden) "显示轨道" else "隐藏轨道",
                                                    onClick = { onToggleTrackHidden(track.id) },
                                                ),
                                            )
                                        }
                                        add(
                                            NleMenuAction(
                                                label = "重命名轨道",
                                                onClick = { onRequestRenameTrack(track.id) },
                                            ),
                                        )
                                        add(
                                            NleMenuAction(
                                                label = "删除轨道",
                                                enabled = !(track.type == NleTrackType.VIDEO &&
                                                    videoTrackCount <= 1),
                                                destructive = true,
                                                onClick = { onRequestDeleteTrack(track.id) },
                                            ),
                                        )
                                    }
                                },
                                modifier = Modifier.height(trackHeight),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .onSizeChanged {
                            viewportWidthPx = it.width
                            currentOnViewportWidthChanged((it.width / density.density).dp)
                        },
                ) {
                    Column(modifier = Modifier.fillMaxWidth().height(contentHeight)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rulerHeight)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .testTag("nle-ruler")
                                .then(scrubModifier { scrollOffsetState.value }),
                        ) {
                            NleRuler(
                                durationMs = contentDurationMs,
                                pixelsPerMs = pixelsPerMs,
                                scrollOffsetPx = scrollOffsetState.value,
                                viewportWidthPx = viewportWidthPx,
                            )
                        }
                        rows.forEachIndexed { rowIndex, row ->
                            if (row.canvas) {
                                NleCanvasTrackRow(
                                    items = state.canvasItems,
                                    selectedItemId = state.selectedCanvasItemId,
                                    emphasized = state.editorMode == NleEditorMode.CANVAS,
                                    pixelsPerMs = pixelsPerMs,
                                    onSelectItem = onSelectCanvasItem,
                                    onClearClipSelection = onClearClipSelection,
                                    visibleStartMs = visibleStartMs,
                                    visibleEndMs = visibleEndMs,
                                    scrollOffsetPx = scrollOffsetState.value,
                                    onScrollBy = { delta ->
                                        scrollOffsetState.value = (
                                            scrollOffsetState.value + delta
                                            ).coerceIn(0f, maxScrollPx)
                                    },
                                    itemHeight = canvasItemHeight,
                                    modifier = Modifier.height(trackHeight),
                                )
                            } else {
                                val track = requireNotNull(row.track)
                                NleClipTrackRow(
                                    track = track,
                                    clips = project.clips.filter { it.trackId == track.id },
                                    project = project,
                                    selectedClipIds = state.selectedClipIds,
                                    drafts = dragDrafts,
                                    menuClipId = menuClipId,
                                    menuActions = clipMenuActions,
                                    targetTrackId = dragTargetTrackId,
                                    emphasized = false,
                                    enabled = enabled,
                                    pixelsPerMs = pixelsPerMs,
                                    clipHeight = clipHeight,
                                    rowIndex = rowIndex,
                                    rulerHeightPx = rulerHeightPx,
                                    rowHeightPx = trackHeightPx,
                                    visibleStartMs = visibleStartMs,
                                    visibleEndMs = visibleEndMs,
                                    scrollOffsetPx = scrollOffsetState.value,
                                    onScrollBy = { delta ->
                                        scrollOffsetState.value = (
                                            scrollOffsetState.value + delta
                                            ).coerceIn(0f, maxScrollPx)
                                    },
                                    onClipTap = { clip -> onSelectClip(clip.id) },
                                    onClipLongPress = { clip ->
                                        if (clip.id !in state.selectedClipIds) {
                                            onSelectClipGroup(clip.id)
                                        }
                                        menuClipId = clip.id
                                    },
                                    onMenuDismiss = { menuClipId = null },
                                    onClearClipSelection = onClearClipSelection,
                                    onDragStart = { clipId, mode, downContentX, downContentY ->
                                        val clip = project.clip(clipId) ?: return@NleClipTrackRow
                                        val wasSelected = clipId in state.selectedClipIds
                                        if (!wasSelected) onSelectClipGroup(clipId)
                                        val movingIds = when {
                                            mode != NleClipDragMode.MOVE ->
                                                project.expandClipSelection(setOf(clipId))
                                            wasSelected ->
                                                project.expandClipSelection(state.selectedClipIds)
                                            else ->
                                                project.expandClipSelection(setOf(clipId))
                                        }
                                        dragSessionState.value = NleDragSession(
                                            clipId = clip.id,
                                            mode = mode,
                                            movingClipIds = movingIds,
                                            downContentX = downContentX,
                                            downContentY = downContentY,
                                        )
                                        dragTargetTrackId = null
                                    },
                                    onDragMove = { totalDelta ->
                                        val session = dragSessionState.value
                                        if (session == null) {
                                            dragTargetTrackId = null
                                        } else {
                                            val updated = session.copy(
                                                pointerDeltaPx = totalDelta.x,
                                                pointerContentY = session.downContentY + totalDelta.y,
                                            )
                                            dragSessionState.value = updated
                                            dragTargetTrackId = if (session.mode == NleClipDragMode.MOVE) {
                                                targetTrackAt(updated.pointerContentY, session.clipId)
                                            } else {
                                                null
                                            }
                                        }
                                    },
                                    onDragEnd = { totalDelta ->
                                        val session = dragSessionState.value
                                        if (session == null) {
                                            dragTargetTrackId = null
                                            return@NleClipTrackRow
                                        }
                                        val finalSession = session.copy(
                                            pointerDeltaPx = totalDelta.x,
                                            pointerContentY = session.downContentY + totalDelta.y,
                                        )
                                        val primaryDraft = primaryDraftFor(finalSession)
                                        val targetTrack = if (session.mode == NleClipDragMode.MOVE) {
                                            targetTrackAt(
                                                finalSession.pointerContentY,
                                                session.clipId,
                                            )
                                        } else {
                                            null
                                        }
                                        dragSessionState.value = null
                                        dragTargetTrackId = null
                                        if (primaryDraft != null) {
                                            when (session.mode) {
                                                NleClipDragMode.MOVE -> {
                                                    val deltaMs = primaryDraft.startMs -
                                                        (project.clip(session.clipId)
                                                            ?.timelineStartMs ?: 0L)
                                                    if (deltaMs != 0L || targetTrack != null) {
                                                        onMoveClips(
                                                            session.movingClipIds,
                                                            session.clipId,
                                                            deltaMs,
                                                            targetTrack,
                                                        )
                                                    }
                                                }
                                                NleClipDragMode.TRIM_START -> onTrimClipStart(
                                                    session.clipId,
                                                    primaryDraft.startMs,
                                                )
                                                NleClipDragMode.TRIM_END -> onTrimClipEnd(
                                                    session.clipId,
                                                    primaryDraft.endMs,
                                                )
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        dragSessionState.value = null
                                        dragTargetTrackId = null
                                    },
                                    modifier = Modifier.height(trackHeight),
                                )
                            }
                        }
                    }

                    if (rows.isNotEmpty()) {
                        val dragGuideX = dragSession?.let { session ->
                            (session.downContentX + session.pointerDeltaPx) -
                                scrollOffsetState.value
                        }
                        if (dragGuideX != null) {
                            Canvas(modifier = Modifier.fillMaxSize().zIndex(3f)) {
                                drawLine(
                                    color = Color(0xFF8BD3FF),
                                    start = Offset(dragGuideX, 0f),
                                    end = Offset(dragGuideX, size.height),
                                    strokeWidth = 2f,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(playheadViewportXPx.roundToInt() - 14, 0)
                                }
                                .width(28.dp)
                                .fillMaxHeight()
                                .zIndex(4f)
                                .testTag("nle-playhead")
                                .then(playheadDragModifier()),
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .width(16.dp)
                                    .height(20.dp)
                                    .clip(RoundedCornerShape(bottomStart = 5.dp, bottomEnd = 5.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(6.dp)
                                        .height(2.dp)
                                        .background(MaterialTheme.colorScheme.onPrimary),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NleRuler(
    durationMs: Long,
    pixelsPerMs: Float,
    scrollOffsetPx: Float,
    viewportWidthPx: Int,
) {
    val density = LocalDensity.current
    val minimumLabelSpacingPx = with(density) { 76.dp.toPx() } * density.fontScale
    val tickIntervalMs = listOf(
        100L, 200L, 500L, 1_000L, 2_000L, 5_000L,
        10_000L, 15_000L, 30_000L, 60_000L, 300_000L,
    ).firstOrNull { it * pixelsPerMs * density.density >= minimumLabelSpacingPx } ?: 600_000L
    val lineColor = MaterialTheme.colorScheme.outlineVariant.toArgb()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val labelPaint = remember(density, labelColor) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = labelColor
            textSize = with(density) { 10.sp.toPx() }
        }
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        val labelBaseline = labelPaint.textSize
        val majorTickStart = labelPaint.textSize + 2f
        val minorTickStart = labelPaint.textSize + 6f
        val majorEvery = if (tickIntervalMs < 1_000L) 5 else 1
        val tickCount = (durationMs / tickIntervalMs).toInt().coerceAtLeast(1)
        val pxPerTick = tickIntervalMs * pixelsPerMs * density.density
        val visibleStartPx = scrollOffsetPx
        val visibleEndPx = visibleStartPx + viewportWidthPx.toFloat()
        val firstIndex = if (pxPerTick > 0f) {
            (visibleStartPx / pxPerTick).toInt().coerceAtLeast(0)
        } else {
            0
        }
        val lastIndex = if (pxPerTick > 0f) {
            (visibleEndPx / pxPerTick).toInt().coerceAtMost(tickCount)
        } else {
            tickCount
        }
        for (index in firstIndex..lastIndex) {
            val timeMs = index.toLong() * tickIntervalMs
            val x = timeMs * pixelsPerMs * density.density - scrollOffsetPx
            if (x < -200f || x > size.width + 200f) continue
            val major = index % majorEvery == 0
            drawLine(
                color = Color(lineColor),
                start = Offset(x, if (major) majorTickStart else minorTickStart),
                end = Offset(x, size.height),
                strokeWidth = 1f,
            )
            if (major) {
                drawContext.canvas.nativeCanvas.drawText(
                    formatNleRulerTime(timeMs),
                    x + 4f,
                    labelBaseline,
                    labelPaint,
                )
            }
        }
    }
}

@Composable
private fun NleTrackHeader(
    track: NleTrack,
    selected: Boolean,
    emphasized: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onLongPress: () -> Unit,
    menuActions: List<NleMenuAction>,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val accent = when (track.type) {
        NleTrackType.VIDEO -> NleVideoAccent
        NleTrackType.AUDIO -> NleAudioAccent
    }
    val background = when {
        emphasized -> MaterialTheme.colorScheme.primaryContainer
        selected -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(background)
            .border(
                width = if (selected || emphasized) 1.5.dp else 0.5.dp,
                color = if (selected || emphasized) accent else MaterialTheme.colorScheme.outlineVariant,
            )
            .testTag("nle-track-${track.id}")
            .combinedClickable(
                enabled = enabled,
                onClick = onSelect,
                onLongClick = {
                    onLongPress()
                    menuExpanded = true
                },
            )
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(start = 5.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                track.name,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
            )
            val status = buildList {
                if (track.muted) add("静音")
                if (track.hidden) add("隐藏")
            }
            val typeLabel = if (track.type == NleTrackType.VIDEO) "视频" else "音频"
            Text(
                if (status.isEmpty()) typeLabel else "$typeLabel · ${status.joinToString("/")}",
                style = MaterialTheme.typography.labelSmall,
                color = if (status.isEmpty()) accent else MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.testTag("nle-track-menu-${track.id}"),
        ) {
            menuActions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    enabled = action.enabled,
                    onClick = {
                        menuExpanded = false
                        action.onClick()
                    },
                )
            }
        }
    }
}

@Composable
private fun NleCanvasTrackHeader(
    itemCount: Int,
    selected: Boolean,
    emphasized: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                if (emphasized) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .border(
                width = if (selected || emphasized) 1.5.dp else 0.5.dp,
                color = if (selected || emphasized) NleCanvasAccent else MaterialTheme.colorScheme.outlineVariant,
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.Brush,
            contentDescription = null,
            tint = NleCanvasAccent,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f).padding(start = 5.dp)) {
            Text("画布", style = MaterialTheme.typography.labelSmall, maxLines = 1)
            Text(
                "$itemCount 层",
                style = MaterialTheme.typography.labelSmall,
                color = NleCanvasAccent,
            )
        }
    }
}

@Composable
private fun NleClipTrackRow(
    track: NleTrack,
    clips: List<NleClip>,
    project: NleProject,
    selectedClipIds: Set<String>,
    drafts: Map<String, NleClipDraft>,
    menuClipId: String?,
    menuActions: List<NleMenuAction>,
    targetTrackId: String?,
    emphasized: Boolean,
    enabled: Boolean,
    pixelsPerMs: Float,
    clipHeight: Dp,
    rowIndex: Int,
    rulerHeightPx: Float,
    rowHeightPx: Float,
    visibleStartMs: Long,
    visibleEndMs: Long,
    scrollOffsetPx: Float,
    onScrollBy: (Float) -> Unit,
    onClipTap: (NleClip) -> Unit,
    onClipLongPress: (NleClip) -> Unit,
    onMenuDismiss: () -> Unit,
    onClearClipSelection: () -> Unit,
    onDragStart: (String, NleClipDragMode, Float, Float) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val audio = track.type == NleTrackType.AUDIO
    val isDropTarget = targetTrackId == track.id
    val currentOnClear by rememberUpdatedState(onClearClipSelection)
    val currentOnScroll by rememberUpdatedState(onScrollBy)
    val rowColor = when {
        isDropTarget -> MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
        emphasized -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f)
        audio -> Color(0xFF162825)
        else -> Color(0xFF241B16)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectNleBackgroundGestures(
                    onTap = { currentOnClear() },
                    onScroll = { currentOnScroll(it) },
                )
            }
            .background(rowColor)
            .border(
                width = if (isDropTarget) 2.dp else if (emphasized) 1.dp else 0.5.dp,
                color = when {
                    isDropTarget -> MaterialTheme.colorScheme.primary
                    emphasized -> NleAudioAccent.copy(alpha = 0.55f)
                    else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                },
            ),
    ) {
        if (clips.isEmpty()) {
            Text(
                if (audio) "空音频轨" else "空视频轨",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp),
            )
        }
        val visibleClips = clips.filter { clip ->
            (clip.timelineEndMs >= visibleStartMs - 1_000L &&
                clip.timelineStartMs <= visibleEndMs + 1_000L) ||
                clip.id in drafts
        }
        visibleClips.forEach { clip ->
            key(clip.id) {
                val clipDraft = drafts[clip.id]
                NleClipBlock(
                    clip = clip,
                    displayStartMs = clipDraft?.startMs ?: clip.timelineStartMs,
                    displayEndMs = clipDraft?.endMs ?: clip.timelineEndMs,
                    sourceName = project.source(clip.sourceId)?.name.orEmpty().ifBlank { "媒体片段" },
                    audio = audio,
                    selected = clip.id in selectedClipIds,
                    selectedCount = selectedClipIds.size,
                    dimmed = track.muted || track.hidden,
                    enabled = enabled,
                    pixelsPerMs = pixelsPerMs,
                    clipHeight = clipHeight,
                    menuExpanded = menuClipId == clip.id,
                    menuActions = menuActions,
                    onMenuDismiss = onMenuDismiss,
                    rowIndex = rowIndex,
                    rulerHeightPx = rulerHeightPx,
                    rowHeightPx = rowHeightPx,
                    visibleStartMs = visibleStartMs,
                    visibleEndMs = visibleEndMs,
                    scrollOffsetPx = scrollOffsetPx,
                    onTap = { onClipTap(clip) },
                    onLongPress = { onClipLongPress(clip) },
                    onDragStart = { mode, contentX, contentY ->
                        onDragStart(clip.id, mode, contentX, contentY)
                    },
                    onDragMove = onDragMove,
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragCancel,
                )
            }
        }
    }
}

@Composable
private fun BoxScope.NleClipBlock(
    clip: NleClip,
    displayStartMs: Long,
    displayEndMs: Long,
    sourceName: String,
    audio: Boolean,
    selected: Boolean,
    selectedCount: Int,
    dimmed: Boolean,
    enabled: Boolean,
    pixelsPerMs: Float,
    clipHeight: Dp,
    menuExpanded: Boolean,
    menuActions: List<NleMenuAction>,
    onMenuDismiss: () -> Unit,
    rowIndex: Int,
    rulerHeightPx: Float,
    rowHeightPx: Float,
    visibleStartMs: Long,
    visibleEndMs: Long,
    scrollOffsetPx: Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: (NleClipDragMode, Float, Float) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
    onDragCancel: () -> Unit,
) {
    val density = LocalDensity.current
    val detailLineHeight = (32f * density.fontScale + 8f).dp
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragMove by rememberUpdatedState(onDragMove)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    val durationMs = (displayEndMs - displayStartMs).coerceAtLeast(1L)
    val blockStartMs = maxOf(displayStartMs, visibleStartMs - 500L)
    val blockEndMs = minOf(displayEndMs, visibleEndMs + 500L)
    if (blockEndMs <= blockStartMs) return
    val visibleDurationMs = blockEndMs - blockStartMs
    val blockWidth = (visibleDurationMs * pixelsPerMs).coerceAtLeast(28f).dp
    val blockOffset = (blockStartMs * pixelsPerMs - scrollOffsetPx / density.density).dp
    val accent = if (audio) NleAudioAccent else NleVideoAccent
    val container = if (audio) NleAudioClipColor else NleVideoClipColor
    val clipHeightPx = with(density) { clipHeight.toPx() }
    val contentStartPx = blockStartMs * pixelsPerMs * density.density
    val contentTopPx = rulerHeightPx +
        rowIndex * rowHeightPx +
        (rowHeightPx - clipHeightPx) / 2f
    val handleWidth = if (blockWidth >= 72.dp) 20.dp else 14.dp
    val handleWidthPx = with(density) { handleWidth.toPx() }
    val currentContentStartPx by rememberUpdatedState(contentStartPx)
    val currentContentTopPx by rememberUpdatedState(contentTopPx)
    val endHandleOffsetPx = (
        (displayEndMs - blockStartMs) * pixelsPerMs * density.density - handleWidthPx
        ).coerceAtLeast(0f)
    val currentEndHandleOffsetPx by rememberUpdatedState(endHandleOffsetPx)

    fun gestureModifier(
        mode: NleClipDragMode,
    ): Modifier = Modifier.pointerInput(
        clip.id,
        mode,
        enabled,
        pixelsPerMs,
        clip.timelineStartMs,
        clip.timelineEndMs,
        rowIndex,
    ) {
        if (!enabled) return@pointerInput
        val start: (Offset) -> Unit = { down ->
            val handleOffsetPx = if (mode == NleClipDragMode.TRIM_END) {
                currentEndHandleOffsetPx
            } else {
                0f
            }
            currentOnDragStart(
                mode,
                currentContentStartPx + handleOffsetPx + down.x,
                currentContentTopPx + down.y,
            )
        }
        if (mode == NleClipDragMode.MOVE) {
            detectNleClipGestures(
                onTap = { currentOnTap() },
                onLongPress = { currentOnLongPress() },
                onDragStart = start,
                onDrag = { currentOnDragMove(it) },
                onDragEnd = { currentOnDragEnd(it) },
                onDragCancel = { currentOnDragCancel() },
            )
        } else {
            detectNleHorizontalDragGestures(
                onStart = start,
                onDrag = { currentOnDragMove(it) },
                onEnd = { currentOnDragEnd(it) },
                onCancel = { currentOnDragCancel() },
            )
        }
    }

    Box(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .offset(x = blockOffset)
            .width(blockWidth)
            .height(clipHeight)
            .alpha(if (dimmed) 0.52f else 1f)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else container)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else accent.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp),
            )
            .testTag("nle-clip-${clip.id}")
            .then(gestureModifier(NleClipDragMode.MOVE)),
    ) {
        Row(modifier = Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 4.dp)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (selected) MaterialTheme.colorScheme.onPrimary else accent),
            )
            Column(
                modifier = Modifier.weight(1f).padding(start = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    sourceName,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                )
                if (blockWidth >= 70.dp && clipHeight >= detailLineHeight) {
                    Text(
                        "${formatTrimTime(durationMs)} · ${formatNleTimelineSpeed(clip.speed)}",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                        } else {
                            accent
                        },
                    )
                }
            }
        }
        if (blockWidth >= 36.dp) {
            if (displayStartMs >= blockStartMs) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(handleWidth)
                        .fillMaxHeight()
                        .then(gestureModifier(NleClipDragMode.TRIM_START)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .background(
                                if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f)
                                else accent.copy(alpha = 0.8f),
                            ),
                    )
                }
            }
            if (displayEndMs <= blockEndMs) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(handleWidth)
                        .fillMaxHeight()
                        .then(gestureModifier(NleClipDragMode.TRIM_END)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .background(
                                if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f)
                                else accent.copy(alpha = 0.8f),
                            ),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = onMenuDismiss,
            modifier = Modifier.testTag("nle-clip-menu-${clip.id}"),
        ) {
            Text(
                "已选 $selectedCount 项",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
            menuActions.forEach { action ->
                DropdownMenuItem(
                    text = {
                        Text(
                            action.label,
                            color = if (action.destructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    },
                    enabled = action.enabled,
                    onClick = {
                        onMenuDismiss()
                        action.onClick()
                    },
                )
            }
        }
    }
}

@Composable
private fun NleCanvasTrackRow(
    items: List<MediaCanvasItem>,
    selectedItemId: String?,
    emphasized: Boolean,
    pixelsPerMs: Float,
    onSelectItem: (String) -> Unit,
    onClearClipSelection: () -> Unit,
    visibleStartMs: Long,
    visibleEndMs: Long,
    scrollOffsetPx: Float,
    onScrollBy: (Float) -> Unit,
    itemHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val detailLineHeight = (32f * density.fontScale).dp
    val currentOnClear by rememberUpdatedState(onClearClipSelection)
    val currentOnScroll by rememberUpdatedState(onScrollBy)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectNleBackgroundGestures(
                    onTap = { currentOnClear() },
                    onScroll = { currentOnScroll(it) },
                )
            }
            .background(
                if (emphasized) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
                else Color(0xFF241E29),
            )
            .border(
                width = if (emphasized) 1.dp else 0.5.dp,
                color = if (emphasized) NleCanvasAccent.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
    ) {
        if (items.isEmpty()) {
            Text(
                "画布合成层 · 在预览上绘制",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp),
            )
        }
        val visibleItems = items.filter { item ->
            item.endMs >= visibleStartMs - 1_000L && item.startMs <= visibleEndMs + 1_000L
        }
        visibleItems.forEach { item ->
            key(item.id) {
                val selected = item.id == selectedItemId
                val displayStartMs = maxOf(item.startMs, visibleStartMs - 500L)
                val displayEndMs = minOf(item.endMs, visibleEndMs + 500L)
                val width = ((displayEndMs - displayStartMs) * pixelsPerMs)
                    .coerceAtLeast(42f)
                    .dp
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(
                            x = (displayStartMs * pixelsPerMs - scrollOffsetPx / density.density).dp,
                        )
                        .width(width)
                        .height(itemHeight),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary else NleCanvasClipColor,
                            )
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else NleCanvasAccent,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .clickable { onSelectItem(item.id) }
                            .testTag("nle-canvas-${item.id}")
                            .padding(horizontal = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(20.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color(item.color.toULong() shl 32)),
                        )
                        Column(modifier = Modifier.weight(1f).padding(start = 5.dp)) {
                            Text(
                                nleCanvasTypeLabel(item.type),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                            )
                            if (width >= 72.dp && itemHeight >= detailLineHeight) {
                                Text(
                                    formatTrimTime(item.endMs - item.startMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                                    } else {
                                        NleCanvasAccent
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun previewClipDraft(
    clip: NleClip,
    mode: NleClipDragMode,
    deltaMs: Long,
    sourceDurationMs: Long?,
    contentDurationMs: Long,
    snapCandidates: List<Long>,
    snapThresholdMs: Float,
): NleClipDraft {
    val durationMs = clip.outputDurationMs.coerceAtLeast(1L)
    val minimumDurationMs = NLE_MIN_CLIP_DURATION_MS
    return when (mode) {
        NleClipDragMode.MOVE -> {
            val rawStart = clip.timelineStartMs + deltaMs
            val rawEnd = rawStart + durationMs
            val snappedStart = snapNleTime(rawStart, snapCandidates, snapThresholdMs)
            val snappedEnd = snapNleTime(rawEnd, snapCandidates, snapThresholdMs)
            val useStart = abs(snappedStart - rawStart) <= abs(snappedEnd - rawEnd)
            val adjustedStart = if (useStart) snappedStart else snappedEnd - durationMs
            // A move may extend the project; unlike trimming, it is not limited by the
            // current timeline end or by the source duration.
            val start = adjustedStart.coerceIn(0L, contentDurationMs)
            NleClipDraft(clip.id, mode, start, start + durationMs)
        }
        NleClipDragMode.TRIM_START -> {
            val rawStart = snapNleTime(
                clip.timelineStartMs + deltaMs,
                snapCandidates,
                snapThresholdMs,
            )
            val start = rawStart.coerceIn(0L, clip.timelineEndMs - minimumDurationMs)
            NleClipDraft(clip.id, mode, start, clip.timelineEndMs)
        }
        NleClipDragMode.TRIM_END -> {
            val maximumEnd = if (sourceDurationMs != null) {
                val availableSourceMs = (sourceDurationMs - clip.sourceStartMs).coerceAtLeast(0L)
                val maximumOutputMs = (availableSourceMs.toDouble() / clip.speed).toLong()
                minOf(contentDurationMs, clip.timelineStartMs + maximumOutputMs)
            } else {
                contentDurationMs
            }
            val rawEnd = snapNleTime(
                clip.timelineEndMs + deltaMs,
                snapCandidates,
                snapThresholdMs,
            )
            val end = rawEnd.coerceIn(
                clip.timelineStartMs + minimumDurationMs,
                maxOf(clip.timelineStartMs + minimumDurationMs, maximumEnd),
            )
            NleClipDraft(clip.id, mode, clip.timelineStartMs, end)
        }
    }
}

private fun snapNleTime(positionMs: Long, candidates: List<Long>, thresholdMs: Float): Long {
    if (candidates.isEmpty() || thresholdMs <= 0f) return positionMs
    var snapped = positionMs
    var bestDistance = thresholdMs.toDouble()
    candidates.forEach { candidate ->
        val distance = abs(candidate - positionMs).toDouble()
        if (distance <= bestDistance) {
            bestDistance = distance
            snapped = candidate
        }
    }
    return snapped
}

private fun formatNleRulerTime(timeMs: Long): String {
    val totalSeconds = timeMs / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return if (minutes > 0L) {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    } else {
        String.format(Locale.US, "%ds", seconds)
    }
}

private fun nleCanvasTypeLabel(type: MediaCanvasType): String = when (type) {
    MediaCanvasType.STROKE -> "画笔"
    MediaCanvasType.RECTANGLE -> "矩形"
    MediaCanvasType.ELLIPSE -> "椭圆"
    MediaCanvasType.TEXT -> "文字"
}

private fun formatNleTimelineSpeed(speed: Float): String {
    val hundredths = (speed * 100).roundToInt()
    return if (hundredths % 100 == 0) {
        "${hundredths / 100}×"
    } else if (hundredths % 10 == 0) {
        String.format(Locale.US, "%.1f×", speed)
    } else {
        String.format(Locale.US, "%.2f×", speed)
    }
}

/**
 * Tap toggles selection, long press opens the selection menu and a drag moves the selection.
 * Keeping all three in one gesture loop avoids clickable/drag detectors fighting over the same
 * pointer stream.
 */
private suspend fun PointerInputScope.detectNleClipGestures(
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
    onDragCancel: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val pointerId = down.id
        val slop = viewConfiguration.touchSlop
        var total = Offset.Zero
        var last = down.position
        val result = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == pointerId }
                if (change == null || change.isConsumed) return@withTimeoutOrNull -1
                if (!change.pressed) {
                    change.consume()
                    return@withTimeoutOrNull 0
                }
                val delta = change.position - last
                last = change.position
                total += delta
                if (total.getDistance() > slop) {
                    change.consume()
                    return@withTimeoutOrNull 1
                }
                change.consume()
            }
            -1
        }
        when (result) {
            null -> {
                onLongPress()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                    change.consume()
                    if (!change.pressed) break
                }
            }
            0 -> onTap()
            1 -> {
                onDragStart(down.position)
                onDrag(total)
                var completed = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            completed = true
                            change.consume()
                            break
                        }
                        val delta = change.position - last
                        last = change.position
                        total += delta
                        onDrag(total)
                        change.consume()
                    }
                } finally {
                    if (completed) onDragEnd(total) else onDragCancel()
                }
            }
            else -> Unit
        }
    }
}

private suspend fun PointerInputScope.detectNleHorizontalDragGestures(
    onStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onEnd: (Offset) -> Unit,
    onCancel: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
            change.consume()
        } ?: return@awaitEachGesture
        var total = drag.position - down.position
        onStart(down.position)
        onDrag(total)
        var completed = false
        try {
            horizontalDrag(drag.id) { change ->
                total += change.positionChange()
                onDrag(total)
                change.consume()
            }
            completed = true
        } finally {
            if (completed) onEnd(total) else onCancel()
        }
    }
}

/**
 * Handles taps on empty track space and horizontal panning. Events consumed by a clip or trim
 * handle are ignored, so child gestures keep priority.
 */
private suspend fun PointerInputScope.detectNleBackgroundGestures(
    onTap: () -> Unit,
    onScroll: (Float) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        var last = down.position
        var total = Offset.Zero
        var dragging = false
        var completedTap = false
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                completedTap = !dragging && !change.isConsumed
                break
            }
            val delta = change.position - last
            last = change.position
            total += delta
            if (change.isConsumed) break
            if (!dragging &&
                abs(total.x) > viewConfiguration.touchSlop &&
                abs(total.x) > abs(total.y)
            ) {
                dragging = true
            }
            if (dragging) {
                onScroll(-delta.x)
                change.consume()
            } else if (abs(total.y) > viewConfiguration.touchSlop) {
                break
            }
        }
        if (completedTap) onTap()
    }
}
