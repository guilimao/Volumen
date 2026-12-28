package dev.volumen.android.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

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
    onSelectTrack: (String) -> Unit,
    onMoveClip: (String, Long) -> Unit,
    onTrimClipStart: (String, Long) -> Unit,
    onTrimClipEnd: (String, Long) -> Unit,
    onSeek: (Long) -> Unit,
    onSelectCanvasItem: (String) -> Unit,
    onToggleTrackMuted: (String) -> Unit,
    onToggleTrackHidden: (String) -> Unit,
    onScrubbingChanged: (Boolean) -> Unit = {},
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
    val horizontalScrollState = rememberScrollState()
    val verticalScrollState = rememberScrollState()
    val density = LocalDensity.current
    val contentDurationMs = maxOf(state.timelineDurationMs, 10_000L)
    val contentWidth = (contentDurationMs * pixelsPerMs).coerceAtLeast(1f).dp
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
    var draft by remember { mutableStateOf<NleClipDraft?>(null) }
    var scrubbedPlayheadMs by remember { mutableStateOf<Long?>(null) }
    val displayedPlayheadMs = scrubbedPlayheadMs ?: state.playheadTimelineMs
    val playheadXPx = displayedPlayheadMs * pixelsPerMs * density.density
    val currentPlayheadXPx by rememberUpdatedState(playheadXPx)

    LaunchedEffect(project.clips) {
        val dragged = draft ?: return@LaunchedEffect
        if (project.clip(dragged.clipId) == null) draft = null
    }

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

    fun scrubModifier(originXPx: () -> Float): Modifier = Modifier.pointerInput(
        pixelsPerMs,
        state.timelineDurationMs,
        enabled,
    ) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            down.consume()
            val originPx = originXPx()
            var lastX = down.position.x
            fun positionAt(x: Float): Long = ((x + originPx) / density.density / pixelsPerMs)
                .roundToLong()
                .coerceIn(0L, state.timelineDurationMs.coerceAtLeast(1L))

            scrubbedPlayheadMs = positionAt(down.position.x)
            currentOnScrubbingChanged(true)
            currentOnSeek(requireNotNull(scrubbedPlayheadMs))
            var completed = false
            try {
                val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    change.consume()
                }
                if (drag != null) {
                    horizontalDrag(drag.id) { change ->
                        lastX = change.position.x
                        scrubbedPlayheadMs = positionAt(change.position.x)
                        currentOnSeek(requireNotNull(scrubbedPlayheadMs))
                        change.consume()
                    }
                }
                completed = true
            } finally {
                currentOnScrubbingChanged(false)
                scrubbedPlayheadMs = null
                if (!completed) currentOnSeek(positionAt(lastX))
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
                Text(
                    "${project.clips.size} 片段 · ${formatTrimTime(project.durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                emphasized = state.editorMode == NleEditorMode.AUDIO &&
                                    track.type == NleTrackType.AUDIO,
                                enabled = enabled,
                                onSelect = { onSelectTrack(track.id) },
                                onToggleMuted = { onToggleTrackMuted(track.id) },
                                onToggleHidden = { onToggleTrackHidden(track.id) },
                                modifier = Modifier.height(trackHeight),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(horizontalScrollState),
                ) {
                    Column(modifier = Modifier.width(contentWidth).height(contentHeight)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rulerHeight)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .testTag("nle-ruler")
                                .then(scrubModifier { 0f }),
                        ) {
                            NleRuler(
                                durationMs = contentDurationMs,
                                pixelsPerMs = pixelsPerMs,
                            )
                        }
                        rows.forEach { row ->
                            if (row.canvas) {
                                NleCanvasTrackRow(
                                    items = state.canvasItems,
                                    selectedItemId = state.selectedCanvasItemId,
                                    emphasized = state.editorMode == NleEditorMode.CANVAS,
                                    pixelsPerMs = pixelsPerMs,
                                    onSelectItem = onSelectCanvasItem,
                                    itemHeight = canvasItemHeight,
                                    modifier = Modifier.height(trackHeight),
                                )
                            } else {
                                val track = requireNotNull(row.track)
                                NleClipTrackRow(
                                    track = track,
                                    clips = project.clips.filter { it.trackId == track.id },
                                    project = project,
                                    selectedClipId = state.selectedClipId,
                                    draft = draft,
                                    emphasized = state.editorMode == NleEditorMode.AUDIO &&
                                        track.type == NleTrackType.AUDIO,
                                    enabled = enabled,
                                    snappingEnabled = snappingEnabled,
                                    pixelsPerMs = pixelsPerMs,
                                    contentDurationMs = contentDurationMs,
                                    snapCandidates = currentSnapCandidates,
                                    clipHeight = clipHeight,
                                    onSelect = { clip ->
                                        onSelectTrack(clip.trackId)
                                        onSelectClip(clip.id)
                                    },
                                    onDragStart = { clipId, mode ->
                                        val clip = project.clip(clipId) ?: return@NleClipTrackRow
                                        onSelectTrack(clip.trackId)
                                        onSelectClip(clip.id)
                                        draft = NleClipDraft(
                                            clipId = clip.id,
                                            mode = mode,
                                            startMs = clip.timelineStartMs,
                                            endMs = clip.timelineEndMs,
                                        )
                                    },
                                    onDragPreview = { draft = it },
                                    onDragCommit = { committed ->
                                        draft = null
                                        when (committed.mode) {
                                            NleClipDragMode.MOVE -> onMoveClip(
                                                committed.clipId,
                                                committed.startMs,
                                            )
                                            NleClipDragMode.TRIM_START -> onTrimClipStart(
                                                committed.clipId,
                                                committed.startMs,
                                            )
                                            NleClipDragMode.TRIM_END -> onTrimClipEnd(
                                                committed.clipId,
                                                committed.endMs,
                                            )
                                        }
                                    },
                                    onDragCancel = { draft = null },
                                    modifier = Modifier.height(trackHeight),
                                )
                            }
                        }
                    }

                    if (rows.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(playheadXPx.roundToInt() - 14, 0) }
                                .width(28.dp)
                                .fillMaxHeight()
                                .zIndex(4f)
                                .testTag("nle-playhead")
                                .then(
                                    scrubModifier {
                                        currentPlayheadXPx - with(density) { 14.dp.toPx() }
                                    },
                                ),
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
private fun NleRuler(durationMs: Long, pixelsPerMs: Float) {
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
        val tickCount = (durationMs / tickIntervalMs).toInt().coerceAtLeast(1)
        val majorEvery = if (tickIntervalMs < 1_000L) 5 else 1
        for (index in 0..tickCount) {
            val timeMs = index.toLong() * tickIntervalMs
            val x = timeMs * pixelsPerMs * density.density
            if (x > size.width + 1f) break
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
    onToggleMuted: () -> Unit,
    onToggleHidden: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            .clickable(enabled = enabled, onClick = onSelect)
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
            Text(
                if (track.type == NleTrackType.VIDEO) "视频" else "音频",
                style = MaterialTheme.typography.labelSmall,
                color = accent,
            )
        }
        val activeTint = if (emphasized) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
        IconButton(
            onClick = onToggleMuted,
            enabled = enabled,
            modifier = Modifier.size(38.dp),
            colors = IconButtonDefaults.iconButtonColors(
                contentColor = if (track.muted) MaterialTheme.colorScheme.primary else activeTint,
            ),
        ) {
            Icon(
                if (track.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                contentDescription = if (track.muted) "取消静音 ${track.name}" else "静音 ${track.name}",
                modifier = Modifier.size(18.dp),
            )
        }
        if (track.type == NleTrackType.VIDEO) {
            IconButton(
                onClick = onToggleHidden,
                enabled = enabled,
                modifier = Modifier.size(38.dp),
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = if (track.hidden) MaterialTheme.colorScheme.primary else activeTint,
                ),
            ) {
                Icon(
                    if (track.hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (track.hidden) "显示 ${track.name}" else "隐藏 ${track.name}",
                    modifier = Modifier.size(18.dp),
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
    selectedClipId: String?,
    draft: NleClipDraft?,
    emphasized: Boolean,
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    contentDurationMs: Long,
    snapCandidates: List<Long>,
    clipHeight: Dp,
    onSelect: (NleClip) -> Unit,
    onDragStart: (String, NleClipDragMode) -> Unit,
    onDragPreview: (NleClipDraft) -> Unit,
    onDragCommit: (NleClipDraft) -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val audio = track.type == NleTrackType.AUDIO
    val rowColor = when {
        emphasized -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f)
        audio -> Color(0xFF162825)
        else -> Color(0xFF241B16)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(rowColor)
            .border(
                width = if (emphasized) 1.dp else 0.5.dp,
                color = if (emphasized) NleAudioAccent.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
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
        clips.forEach { clip ->
            key(clip.id) {
                val clipDraft = draft?.takeIf { it.clipId == clip.id }
                NleClipBlock(
                    clip = clip,
                    displayStartMs = clipDraft?.startMs ?: clip.timelineStartMs,
                    displayEndMs = clipDraft?.endMs ?: clip.timelineEndMs,
                    sourceName = project.source(clip.sourceId)?.name.orEmpty().ifBlank { "媒体片段" },
                    sourceDurationMs = project.source(clip.sourceId)?.durationMs,
                    audio = audio,
                    selected = selectedClipId == clip.id,
                    dimmed = track.muted || track.hidden,
                    enabled = enabled,
                    snappingEnabled = snappingEnabled,
                    pixelsPerMs = pixelsPerMs,
                    contentDurationMs = contentDurationMs,
                    snapCandidates = snapCandidates,
                    clipHeight = clipHeight,
                    onSelect = { onSelect(clip) },
                    onDragStart = { mode -> onDragStart(clip.id, mode) },
                    onDragPreview = onDragPreview,
                    onDragCommit = onDragCommit,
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
    sourceDurationMs: Long?,
    audio: Boolean,
    selected: Boolean,
    dimmed: Boolean,
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    contentDurationMs: Long,
    snapCandidates: List<Long>,
    clipHeight: Dp,
    onSelect: () -> Unit,
    onDragStart: (NleClipDragMode) -> Unit,
    onDragPreview: (NleClipDraft) -> Unit,
    onDragCommit: (NleClipDraft) -> Unit,
    onDragCancel: () -> Unit,
) {
    val density = LocalDensity.current
    val detailLineHeight = (32f * density.fontScale + 8f).dp
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragPreview by rememberUpdatedState(onDragPreview)
    val currentOnDragCommit by rememberUpdatedState(onDragCommit)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    val currentSnapCandidates by rememberUpdatedState(snapCandidates)
    val currentContentDurationMs by rememberUpdatedState(contentDurationMs)
    val snapThresholdMs = 8f / pixelsPerMs
    val durationMs = (displayEndMs - displayStartMs).coerceAtLeast(1L)
    val blockWidth = (durationMs * pixelsPerMs).coerceAtLeast(28f).dp
    val accent = if (audio) NleAudioAccent else NleVideoAccent
    val container = if (audio) NleAudioClipColor else NleVideoClipColor

    fun dragModifier(mode: NleClipDragMode): Modifier = Modifier.pointerInput(
        clip.id,
        clip.timelineStartMs,
        clip.timelineEndMs,
        mode,
        enabled,
        pixelsPerMs,
        snappingEnabled,
    ) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            down.consume()
            currentOnSelect()
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                change.consume()
            } ?: return@awaitEachGesture
            var totalDragPx = 0f
            var completed = false
            currentOnDragStart(mode)
            try {
                horizontalDrag(drag.id) { change ->
                    totalDragPx += change.positionChange().x
                    val deltaMs = (totalDragPx / density.density / pixelsPerMs).roundToLong()
                    val preview = previewClipDraft(
                        clip = clip,
                        mode = mode,
                        deltaMs = deltaMs,
                        sourceDurationMs = sourceDurationMs,
                        contentDurationMs = currentContentDurationMs,
                        snapCandidates = if (snappingEnabled) currentSnapCandidates else emptyList(),
                        snapThresholdMs = snapThresholdMs,
                    )
                    currentOnDragPreview(preview)
                    change.consume()
                }
                currentOnDragCommit(
                    previewClipDraft(
                        clip = clip,
                        mode = mode,
                        deltaMs = (totalDragPx / density.density / pixelsPerMs).roundToLong(),
                        sourceDurationMs = sourceDurationMs,
                        contentDurationMs = currentContentDurationMs,
                        snapCandidates = if (snappingEnabled) currentSnapCandidates else emptyList(),
                        snapThresholdMs = snapThresholdMs,
                    ),
                )
                completed = true
            } finally {
                if (!completed) currentOnDragCancel()
            }
        }
    }

    Box(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .offset(x = (displayStartMs * pixelsPerMs).dp)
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
            .then(dragModifier(NleClipDragMode.MOVE)),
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
            val handleWidth = if (blockWidth >= 72.dp) 20.dp else 14.dp
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(handleWidth)
                    .fillMaxHeight()
                    .then(dragModifier(NleClipDragMode.TRIM_START)),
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
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(handleWidth)
                    .fillMaxHeight()
                    .then(dragModifier(NleClipDragMode.TRIM_END)),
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
}

@Composable
private fun NleCanvasTrackRow(
    items: List<MediaCanvasItem>,
    selectedItemId: String?,
    emphasized: Boolean,
    pixelsPerMs: Float,
    onSelectItem: (String) -> Unit,
    itemHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val detailLineHeight = (32f * density.fontScale).dp
    Box(
        modifier = modifier
            .fillMaxWidth()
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
        items.forEach { item ->
            key(item.id) {
                val selected = item.id == selectedItemId
                val width = ((item.endMs - item.startMs) * pixelsPerMs).coerceAtLeast(42f).dp
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = (item.startMs * pixelsPerMs).dp)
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
