package dev.volumen.android.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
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
import kotlin.math.exp
import kotlin.math.ln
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
private const val NLE_WHEEL_SCROLL_FACTOR = 1.6f
private const val NLE_WHEEL_HEIGHT_DP = 20
private const val NLE_WHEEL_COMPACT_HEIGHT_DP = 16
private const val NLE_SNAP_THRESHOLD_DP = 8f

private val NleVideoClipColor = Color(0xFF65452F)
private val NleAudioClipColor = Color(0xFF28504A)
private val NleCanvasClipColor = Color(0xFF493A55)
private val NleVideoAccent = Color(0xFFE0A56E)
private val NleAudioAccent = Color(0xFF86C9B8)
private val NleCanvasAccent = Color(0xFFC7A6DD)
private val NlePlayheadColor = Color(0xFF5FE3FF)
private val NleDragGuideColor = Color(0xFFFFD54F)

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
    val snapResolution: NleSnapResolution? = null,
)

private data class NleTimelineRow(
    val key: String,
    val track: NleTrack,
    val canvas: Boolean = false,
    val canvasItems: List<MediaCanvasItem> = emptyList(),
)

private data class NleCanvasDraft(
    val itemId: String,
    val mode: NleClipDragMode,
    val startMs: Long,
    val endMs: Long,
)

private data class NleCanvasDragSession(
    val itemId: String,
    val mode: NleClipDragMode,
    val downContentX: Float,
    val downContentY: Float,
    val pointerDeltaPx: Float = 0f,
    val scrollDeltaPx: Float = 0f,
    val snapResolution: NleSnapResolution? = null,
)

private class NleScrollTracker {
    var pixelsPerMs: Float = 0f
    var viewportWidthPx: Int = 0
    var scrollPx: Float = 0f
    var initialCenterApplied: Boolean = true
}

/**
 * Anchor captured by a pinch gesture so the composition that applies the requested zoom can put
 * the same content time under the pinch centroid instead of falling back to playhead/center
 * anchoring. Compared by identity so a newer gesture is never cleared by an older SideEffect.
 */
private class NlePinchAnchor(
    val targetPixelsPerMs: Float,
    val anchorMs: Float,
    val anchorViewportX: Float,
)

/**
 * Maps pointer positions of a moving node back to root coordinates. Drag gestures attached to a
 * clip block must not read the node's local coordinates: the block follows the draft, so its own
 * movement is subtracted from every local delta and the drag advances at half speed / oscillates.
 */
private class NleRootCoordinates {
    var coordinates: LayoutCoordinates? = null

    fun toRoot(position: Offset): Offset = coordinates?.localToRoot(position) ?: position
}

private data class NleResolvedScroll(
    val scrollPx: Float,
    val centerRestored: Boolean,
)

/** Timeline edit callbacks grouped so the composable keeps a small, verifier-friendly signature. */
@Stable
internal data class NleTimelineActions(
    val onSelectClip: (String) -> Unit = {},
    val onSelectClipGroup: (String) -> Unit = {},
    val onSelectTrack: (String) -> Unit = {},
    val onSelectCanvasTrack: () -> Unit = {},
    val onMoveClips: (Set<String>, String, Long, String?) -> Unit = { _, _, _, _ -> },
    val onTrimClipStart: (String, Long) -> Unit = { _, _ -> },
    val onTrimClipEnd: (String, Long) -> Unit = { _, _ -> },
    val onSeek: (Long) -> Unit = {},
    val onSelectCanvasItem: (String) -> Unit = {},
    val onToggleTrackMuted: (String) -> Unit = {},
    val onToggleTrackHidden: (String) -> Unit = {},
    val onClearClipSelection: () -> Unit = {},
    val onDuplicateSelected: () -> Unit = {},
    val onUnlinkSelected: () -> Unit = {},
    val onDeleteSelected: () -> Unit = {},
    val onRequestSpeedPanel: () -> Unit = {},
    val onRequestReversePanel: () -> Unit = {},
    val onRequestPitchPanel: () -> Unit = {},
    val onRequestDurationPanel: () -> Unit = {},
    val onAddVideoTrack: () -> Unit = {},
    val onAddAudioTrack: () -> Unit = {},
    val onAddCanvasTrack: () -> Unit = {},
    val onRequestRenameTrack: (String) -> Unit = {},
    val onRequestDeleteTrack: (String) -> Unit = {},
    val onSplitSelected: () -> Unit = {},
    val onMoveSelectedClipBy: (Int) -> Unit = {},
    val onExportSelectedClip: () -> Unit = {},
    val onMoveCanvasItem: (String, Long) -> Unit = { _, _ -> },
    val onTrimCanvasItemStart: (String, Long) -> Unit = { _, _ -> },
    val onTrimCanvasItemEnd: (String, Long) -> Unit = { _, _ -> },
    val onRequestCanvasDurationPanel: (String) -> Unit = {},
    val onRequestCanvasStylePanel: (String) -> Unit = {},
    val onRequestCanvasTextEdit: (String) -> Unit = {},
    val onDeleteCanvasItem: (String) -> Unit = {},
)

/** State restored when the timeline is composed again after rotation or window resizing. */
@Stable
internal data class NleTimelineRestore(
    val centerMs: Long = 0L,
    val restoreCenter: Boolean = false,
    val zoomRangeReady: Boolean = true,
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
    actions: NleTimelineActions,
    zoomMin: Float = 0.00001f,
    zoomMax: Float = 1f,
    onZoomChange: (Float) -> Unit = {},
    onFitZoom: () -> Unit = {},
    restore: NleTimelineRestore = NleTimelineRestore(),
    onCenterChanged: (Long) -> Unit = {},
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

    val rows = remember(project.tracks, state.canvasItems) {
        val video = project.tracks.filter { it.type == NleTrackType.VIDEO }.map {
            NleTimelineRow(key = it.id, track = it)
        }
        val audio = project.tracks.filter { it.type == NleTrackType.AUDIO }.map {
            NleTimelineRow(key = it.id, track = it)
        }
        val canvasTracks = project.canvasTracks()
        val defaultCanvasTrackId = canvasTracks.firstOrNull()?.id
        val canvas = canvasTracks.map { track ->
            NleTimelineRow(
                key = track.id,
                track = track,
                canvas = true,
                // Legacy items without a track id belong to the first canvas track; items on a
                // muted/hidden canvas track stay visible (dimmed) so they can be edited again.
                canvasItems = state.canvasItems.filter { item ->
                    (item.trackId ?: defaultCanvasTrackId) == track.id
                },
            )
        }
        video + canvas + audio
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
    var viewportWidthPx by remember { mutableStateOf(0) }
    val viewportWidthState = rememberUpdatedState(viewportWidthPx)
    val currentOnViewportWidthChanged by rememberUpdatedState(onViewportWidthChanged)
    val currentOnCenterChanged by rememberUpdatedState(onCenterChanged)
    val dragSessionState = remember { mutableStateOf<NleDragSession?>(null) }
    val dragSession = dragSessionState.value
    val canvasDragSessionState = remember { mutableStateOf<NleCanvasDragSession?>(null) }
    val canvasDragSession = canvasDragSessionState.value
    val playheadRootCoordinates = remember { NleRootCoordinates() }
    var dragTargetTrackId by remember { mutableStateOf<String?>(null) }
    var menuClipId by remember { mutableStateOf<String?>(null) }
    var menuCanvasItemId by remember { mutableStateOf<String?>(null) }
    var playheadSnapResolution by remember { mutableStateOf<NleSnapResolution?>(null) }
    var pinchAnchor by remember { mutableStateOf<NlePinchAnchor?>(null) }
    val canvasEnabled = enabled && state.editorMode == NleEditorMode.CANVAS
    val clipEnabled = enabled && state.editorMode == NleEditorMode.EDIT
    val isGif = state.source?.kind == MediaKind.GIF
    val canvasMaxEndMs = if (isGif) {
        project.videoContentEndMs().coerceAtLeast(1L)
    } else {
        contentDurationMs
    }

    val clipSnapCandidates = remember(
        project.clips,
        state.playheadTimelineMs,
        dragSession?.movingClipIds,
    ) {
        nleClipSnapCandidates(
            clips = project.clips,
            excludedClipIds = dragSession?.movingClipIds.orEmpty(),
            playheadMs = state.playheadTimelineMs,
        )
    }
    val playheadSnapCandidates = remember(project.clips) {
        nlePlayheadSnapCandidates(project.clips)
    }
    val canvasSnapCandidates = remember(
        project.clips,
        state.canvasItems,
        state.playheadTimelineMs,
        canvasDragSession?.itemId,
    ) {
        nleCanvasSnapCandidates(
            canvasItems = state.canvasItems,
            excludedItemId = canvasDragSession?.itemId,
            clips = project.clips,
            playheadMs = state.playheadTimelineMs,
        )
    }
    val currentOnSeek by rememberUpdatedState(actions.onSeek)
    val currentOnScrubbingChanged by rememberUpdatedState(onScrubbingChanged)
    val currentProject by rememberUpdatedState(project)
    val currentCanvasItems by rememberUpdatedState(state.canvasItems)
    val currentContentDurationMs by rememberUpdatedState(contentDurationMs)
    val currentCanvasMaxEndMs by rememberUpdatedState(canvasMaxEndMs)
    val currentPixelsPerMs by rememberUpdatedState(pixelsPerMs)
    val currentPlayheadMs by rememberUpdatedState(state.playheadTimelineMs)
    val currentSnappingEnabled by rememberUpdatedState(snappingEnabled)
    val currentOnZoomChange by rememberUpdatedState(onZoomChange)
    val currentZoomMin by rememberUpdatedState(zoomMin)
    val currentZoomMax by rememberUpdatedState(zoomMax)
    val currentDensity by rememberUpdatedState(density.density)
    val maxScrollPx = (contentWidthPx - viewportWidthPx).coerceAtLeast(0f)
    val initialPixelsPerMs = pixelsPerMs
    val initialScrollPx = scrollOffsetState.value
    val initialRestoreCenter = restore.restoreCenter
    val scrollTracker = remember {
        NleScrollTracker().apply {
            this.pixelsPerMs = initialPixelsPerMs
            scrollPx = initialScrollPx
            initialCenterApplied = !initialRestoreCenter
        }
    }
    val pendingPinchAnchor = pinchAnchor
    val zoomChangedFromTracker = scrollTracker.pixelsPerMs > 0f &&
        scrollTracker.pixelsPerMs != pixelsPerMs
    val appliedPinchAnchor = pendingPinchAnchor?.takeIf { anchor ->
        zoomChangedFromTracker &&
            viewportWidthPx > 0 &&
            abs(pixelsPerMs - anchor.targetPixelsPerMs) <=
            maxOf(1e-6f, abs(anchor.targetPixelsPerMs) * 1e-4f)
    }
    val pinchAnchorApplied = appliedPinchAnchor != null
    val resolvedScroll = if (appliedPinchAnchor != null) {
        // The pinch gesture changed the zoom: keep the content time that was under the pinch
        // centroid at that same viewport position instead of anchoring on the playhead/center.
        NleResolvedScroll(
            scrollPx = nleScrollForPinchAnchor(
                anchorMs = appliedPinchAnchor.anchorMs,
                anchorViewportX = appliedPinchAnchor.anchorViewportX,
                pixelsPerMs = pixelsPerMs,
                contentDurationMs = contentDurationMs,
                viewportWidthPx = viewportWidthPx,
                density = density.density,
            ),
            centerRestored = true,
        )
    } else {
        resolveNleScrollOffset(
            tracker = scrollTracker,
            stateScrollPx = scrollOffsetState.value,
            pixelsPerMs = pixelsPerMs,
            viewportWidthPx = viewportWidthPx,
            contentDurationMs = contentDurationMs,
            restore = restore,
            zoomMin = zoomMin,
            zoomMax = zoomMax,
            playheadMs = state.playheadTimelineMs,
            density = density.density,
        )
    }
    val scrollOffsetPx = resolvedScroll.scrollPx
    val currentScrollOffsetPx by rememberUpdatedState(scrollOffsetPx)
    val playheadViewportXPx = playheadContentPx - scrollOffsetPx
    val visibleStartMs = (scrollOffsetPx / density.density / pixelsPerMs).toLong()
    val visibleEndMs = ((scrollOffsetPx + viewportWidthPx) / density.density / pixelsPerMs)
        .toLong()
    SideEffect {
        scrollTracker.pixelsPerMs = pixelsPerMs
        scrollTracker.viewportWidthPx = viewportWidthPx
        scrollTracker.scrollPx = scrollOffsetPx
        if (resolvedScroll.centerRestored) {
            scrollTracker.initialCenterApplied = true
        }
        if (scrollOffsetState.value != scrollOffsetPx) {
            scrollOffsetState.value = scrollOffsetPx
        }
        if (viewportWidthPx > 0 && pixelsPerMs > 0f) {
            val centerMs = (
                (scrollOffsetPx + viewportWidthPx / 2f) /
                    (density.density * pixelsPerMs)
                ).roundToLong().coerceIn(0L, contentDurationMs)
            currentOnCenterChanged(centerMs)
        }
        // Drop the pinch anchor once its zoom has been applied, or when a different zoom change
        // landed instead (so a stale anchor can never override a later external zoom).
        if (pendingPinchAnchor != null &&
            pinchAnchor === pendingPinchAnchor &&
            (pinchAnchorApplied || zoomChangedFromTracker)
        ) {
            pinchAnchor = null
        }
    }

    fun dragDeltaMs(pointerDeltaPx: Float, scrollDeltaPx: Float): Long {
        val pxPerMs = currentPixelsPerMs
        if (pxPerMs <= 0f) return 0L
        return ((pointerDeltaPx + scrollDeltaPx) / density.density / pxPerMs).roundToLong()
    }

    fun snapThresholdMs(): Float {
        val pxPerMs = currentPixelsPerMs
        return if (currentSnappingEnabled && pxPerMs > 0f) {
            NLE_SNAP_THRESHOLD_DP / pxPerMs
        } else {
            0f
        }
    }

    fun clipSnapCandidatesFor(movingClipIds: Set<String>): List<Long> =
        nleClipSnapCandidates(currentProject.clips, movingClipIds, currentPlayheadMs)

    fun canvasSnapCandidatesFor(itemId: String): List<Long> =
        nleCanvasSnapCandidates(
            canvasItems = currentCanvasItems,
            excludedItemId = itemId,
            clips = currentProject.clips,
            playheadMs = currentPlayheadMs,
        )

    /**
     * Applies pointer/auto-scroll deltas and resolves the sticky snap target for this frame.
     * Storing the resolution in the session keeps composition free of side effects and makes the
     * committed position identical to the last previewed one.
     */
    fun resolveClipDragSession(
        session: NleDragSession,
        pointerDeltaPx: Float = session.pointerDeltaPx,
        scrollDeltaPx: Float = session.scrollDeltaPx,
        pointerContentY: Float = session.pointerContentY,
    ): NleDragSession {
        val updated = session.copy(
            pointerDeltaPx = pointerDeltaPx,
            scrollDeltaPx = scrollDeltaPx,
            pointerContentY = pointerContentY,
        )
        if (!currentSnappingEnabled || currentPixelsPerMs <= 0f) {
            return updated.copy(snapResolution = null)
        }
        val clip = currentProject.clip(session.clipId)
            ?: return updated.copy(snapResolution = null)
        val resolution = resolveNleClipDragSnap(
            clip = clip,
            mode = session.mode,
            deltaMs = dragDeltaMs(pointerDeltaPx, scrollDeltaPx),
            sourceDurationMs = currentProject.source(clip.sourceId)?.durationMs,
            contentDurationMs = currentContentDurationMs,
            candidates = clipSnapCandidatesFor(session.movingClipIds),
            thresholdMs = snapThresholdMs(),
            previous = session.snapResolution,
        )
        return updated.copy(snapResolution = resolution)
    }

    fun resolveCanvasDragSession(
        session: NleCanvasDragSession,
        pointerDeltaPx: Float = session.pointerDeltaPx,
        scrollDeltaPx: Float = session.scrollDeltaPx,
    ): NleCanvasDragSession {
        val updated = session.copy(pointerDeltaPx = pointerDeltaPx, scrollDeltaPx = scrollDeltaPx)
        if (!currentSnappingEnabled || currentPixelsPerMs <= 0f) {
            return updated.copy(snapResolution = null)
        }
        val item = currentCanvasItems.firstOrNull { it.id == session.itemId }
            ?: return updated.copy(snapResolution = null)
        val resolution = resolveNleCanvasDragSnap(
            item = item,
            mode = session.mode,
            deltaMs = dragDeltaMs(pointerDeltaPx, scrollDeltaPx),
            contentDurationMs = currentCanvasMaxEndMs,
            candidates = canvasSnapCandidatesFor(session.itemId),
            thresholdMs = snapThresholdMs(),
            previous = session.snapResolution,
        )
        return updated.copy(snapResolution = resolution)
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
                    scrollOffsetState.value +
                    session.scrollDeltaPx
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
                        dragSessionState.value = resolveClipDragSession(
                            session = session,
                            scrollDeltaPx = session.scrollDeltaPx + consumed,
                        )
                    }
                }
            }
            delay(16)
        }
    }

    LaunchedEffect(canvasDragSession != null) {
        if (canvasDragSession == null) return@LaunchedEffect
        val edge = with(density) { 48.dp.toPx() }
        val maxStep = with(density) { 18.dp.toPx() }
        while (isActive) {
            val session = canvasDragSessionState.value ?: break
            val width = viewportWidthState.value
            if (width > 0) {
                val pointerX = session.downContentX +
                    session.pointerDeltaPx -
                    scrollOffsetState.value +
                    session.scrollDeltaPx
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
                        canvasDragSessionState.value = resolveCanvasDragSession(
                            session = session,
                            scrollDeltaPx = session.scrollDeltaPx + consumed,
                        )
                    }
                }
            }
            delay(16)
        }
    }

    fun primaryDraftFor(session: NleDragSession): NleClipDraft? {
        val clip = currentProject.clip(session.clipId) ?: return null
        val deltaMs = dragDeltaMs(session.pointerDeltaPx, session.scrollDeltaPx)
        val candidates = clipSnapCandidatesFor(session.movingClipIds)
        val resolution = session.snapResolution?.takeIf {
            currentSnappingEnabled && it.targetMs in candidates
        }
        return previewClipDraft(
            clip = clip,
            mode = session.mode,
            deltaMs = deltaMs,
            sourceDurationMs = currentProject.source(clip.sourceId)?.durationMs,
            contentDurationMs = currentContentDurationMs,
            snapResolution = resolution,
        )
    }

    fun draftsFor(session: NleDragSession): Map<String, NleClipDraft> {
        val primary = currentProject.clip(session.clipId) ?: return emptyMap()
        val primaryDraft = primaryDraftFor(session) ?: return emptyMap()
        val deltaMs = when (session.mode) {
            NleClipDragMode.MOVE,
            NleClipDragMode.TRIM_START,
            -> primaryDraft.startMs - primary.timelineStartMs
            NleClipDragMode.TRIM_END -> primaryDraft.endMs - primary.timelineEndMs
        }
        return currentProject.clips
            .filter { it.id in session.movingClipIds }
            .associate { clip ->
                if (clip.id == primary.id) {
                    clip.id to primaryDraft
                } else {
                    val draft = when (session.mode) {
                        NleClipDragMode.MOVE -> {
                            val start = (clip.timelineStartMs + deltaMs)
                                .coerceIn(0L, currentContentDurationMs)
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

    fun primaryCanvasDraftFor(session: NleCanvasDragSession): NleCanvasDraft? {
        val item = currentCanvasItems.firstOrNull { it.id == session.itemId } ?: return null
        val deltaMs = dragDeltaMs(session.pointerDeltaPx, session.scrollDeltaPx)
        val candidates = canvasSnapCandidatesFor(session.itemId)
        val resolution = session.snapResolution?.takeIf {
            currentSnappingEnabled && it.targetMs in candidates
        }
        return previewCanvasDraft(
            item = item,
            mode = session.mode,
            deltaMs = deltaMs,
            contentDurationMs = currentCanvasMaxEndMs,
            snapResolution = resolution,
        )
    }

    fun targetTrackAt(contentY: Float, clipId: String): String? {
        val rowIndex = ((contentY - rulerHeightPx) / trackHeightPx).toInt()
        val row = rows.getOrNull(rowIndex) ?: return null
        val track = row.track
        if (track.type == NleTrackType.CANVAS) return null
        val clip = project.clip(clipId) ?: return null
        if (track.id == clip.trackId) return null
        val source = project.source(clip.sourceId) ?: return null
        val compatible = when (track.type) {
            NleTrackType.VIDEO -> clip.videoEnabled && source.hasVideo
            NleTrackType.AUDIO -> clip.audioEnabled && source.hasAudio
            NleTrackType.CANVAS -> false
        }
        return if (compatible) track.id else null
    }

    val dragDrafts: Map<String, NleClipDraft> = dragSession?.let(::draftsFor).orEmpty()
    val canvasDrafts: Map<String, NleCanvasDraft> = canvasDragSession
        ?.let(::primaryCanvasDraftFor)
        ?.let { draft -> mapOf(draft.itemId to draft) }
        .orEmpty()
    val selectedGroups = project.selectedClipGroups(state.selectedClipIds)
    val videoTrackCount = project.tracks.count { it.type == NleTrackType.VIDEO }
    val audioTrackCount = project.tracks.count { it.type == NleTrackType.AUDIO }
    // Unlinking only makes sense when the selection actually contains a linked group of 2+ clips.
    val canUnlink = selectedGroups.any { it.size > 1 }
    val sortedClips = project.clips.sortedBy { it.timelineStartMs }
    val singleSelectedClip = selectedGroups.singleOrNull()?.singleOrNull()
    val singleSelectedIndex = singleSelectedClip
        ?.let { clip -> sortedClips.indexOfFirst { it.id == clip.id } }
        ?: -1
    val clipMenuActions = nleClipMenuActions(
        isGif = isGif,
        canSplitSelected = state.canSplitSelected,
        selectedGroups = selectedGroups,
        singleSelectedClip = singleSelectedClip,
        singleSelectedIndex = singleSelectedIndex,
        sortedClips = sortedClips,
        canUnlink = canUnlink,
        actions = actions,
    )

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

            var dragging = false
            var tapped = false
            var cancelledByPinch = false
            var completed = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    // A parent pinch detector consumes the stream when a second finger lands.
                    // Leave the playhead untouched instead of seeking to the first finger.
                    if (change.isConsumed) {
                        cancelledByPinch = true
                        break
                    }
                    if (!change.pressed) {
                        tapped = !dragging
                        completed = true
                        change.consume()
                        break
                    }
                    if (!dragging) {
                        val dx = abs(change.position.x - down.position.x)
                        if (dx > viewConfiguration.touchSlop) {
                            dragging = true
                            currentOnScrubbingChanged(true)
                        } else if (abs(change.position.y - down.position.y) >
                            viewConfiguration.touchSlop
                        ) {
                            break
                        }
                    }
                    if (dragging) {
                        lastX = change.position.x
                        currentOnSeek(positionAt(change.position.x))
                        change.consume()
                    }
                }
            } finally {
                if (dragging) currentOnScrubbingChanged(false)
            }
            if (tapped) currentOnSeek(positionAt(down.position.x))
            if (!completed && !cancelledByPinch && dragging) {
                currentOnSeek(positionAt(lastX))
            }
        }
    }

    fun playheadDragModifier(): Modifier = Modifier
        .onGloballyPositioned { playheadRootCoordinates.coordinates = it }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                down.consume()
                val startMs = currentPlayheadMs
                // The handle moves with the playhead it controls, so track the pointer in root
                // coordinates; local deltas would subtract the handle's own displacement.
                val downRootX = playheadRootCoordinates.toRoot(down.position).x
                val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                    change.consume()
                } ?: return@awaitEachGesture
                var totalPx = playheadRootCoordinates.toRoot(drag.position).x - downRootX
                var snapResolution: NleSnapResolution? = null
                fun positionAt(deltaPx: Float): Long =
                    (startMs + deltaPx / density.density / currentPixelsPerMs)
                        .roundToLong()
                        .coerceIn(0L, currentContentDurationMs.coerceAtLeast(1L))
                fun applyPosition(deltaPx: Float) {
                    val rawMs = positionAt(deltaPx)
                    val resolution = if (currentSnappingEnabled && currentPixelsPerMs > 0f) {
                        resolveNlePlayheadSnap(
                            rawPlayheadMs = rawMs,
                            candidates = nlePlayheadSnapCandidates(currentProject.clips),
                            thresholdMs = snapThresholdMs(),
                            allowedRange = 0L..currentContentDurationMs.coerceAtLeast(1L),
                            previous = snapResolution,
                        )
                    } else {
                        null
                    }
                    snapResolution = resolution
                    playheadSnapResolution = resolution
                    currentOnSeek(nleSnappedPlayheadMs(rawMs, resolution))
                }
                currentOnScrubbingChanged(true)
                applyPosition(totalPx)
                var completed = false
                try {
                    horizontalDrag(drag.id) { change ->
                        totalPx = playheadRootCoordinates.toRoot(change.position).x - downRootX
                        applyPosition(totalPx)
                        change.consume()
                    }
                    completed = true
                } finally {
                    currentOnScrubbingChanged(false)
                    playheadSnapResolution = null
                    if (!completed) {
                        currentOnSeek(nleSnappedPlayheadMs(positionAt(totalPx), snapResolution))
                    }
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
                val selectionLabel = when {
                    state.editorMode == NleEditorMode.CANVAS &&
                        state.selectedCanvasItemId != null -> " · 已选 1"
                    state.selectedClipIds.isNotEmpty() -> " · 已选 ${state.selectedClipIds.size}"
                    else -> ""
                }
                val summary = if (state.editorMode == NleEditorMode.CANVAS) {
                    "画布 ${state.canvasItems.size} 层"
                } else {
                    "${project.clips.size} 片段"
                }
                val gifHint = if (isGif && state.editorMode == NleEditorMode.EDIT) {
                    " · 自动首尾相接"
                } else {
                    ""
                }
                Text(
                    "$summary$selectionLabel · " +
                        "${formatTrimTime(project.durationMs)}$gifHint",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (state.editorMode == NleEditorMode.CANVAS) {
            NleCanvasZoomBar(
                enabled = enabled,
                pixelsPerMs = pixelsPerMs,
                zoomMin = zoomMin,
                zoomMax = zoomMax,
                onZoomChange = onZoomChange,
                onFitZoom = onFitZoom,
            )
        }

        NleTimelineWheel(
            enabled = enabled,
            scrollOffsetPx = scrollOffsetPx,
            maxScrollPx = maxScrollPx,
            compact = compact,
            onScrollBy = { delta ->
                scrollOffsetState.value = (scrollOffsetState.value + delta)
                    .coerceIn(0f, maxScrollPx)
            },
        )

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
                        val track = row.track
                        NleTrackHeader(
                            track = track,
                            selected = state.selectedTrackId == track.id,
                            emphasized = row.canvas &&
                                state.editorMode == NleEditorMode.CANVAS &&
                                state.selectedTrackId == track.id,
                            enabled = enabled,
                            onSelect = { actions.onSelectTrack(track.id) },
                            onLongPress = { actions.onSelectTrack(track.id) },
                            menuActions = nleTrackMenuActions(
                                track = track,
                                isGif = isGif,
                                videoTrackCount = videoTrackCount,
                                audioTrackCount = audioTrackCount,
                                actions = actions,
                            ),
                            modifier = Modifier.height(trackHeight),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        // Clips must never paint over the pinned track headers or surrounding UI
                        // when a clip extends past the visible viewport at high zoom.
                        .clipToBounds()
                        .onSizeChanged {
                            viewportWidthPx = it.width
                            currentOnViewportWidthChanged((it.width / density.density).dp)
                        }
                        .testTag("nle-timeline-pinch")
                        .pointerInput(enabled, density.density) {
                            if (!enabled) return@pointerInput
                            var pinchBaseZoom = 0f
                            var pinchAnchorMs = 0f
                            var pinchLastZoom = 0f
                            detectNlePinchGestures(
                                onPinchStart = { centroidX ->
                                    pinchBaseZoom = currentPixelsPerMs
                                    pinchLastZoom = currentPixelsPerMs
                                    pinchAnchorMs = nleTimeAtViewportX(
                                        scrollOffsetPx = currentScrollOffsetPx,
                                        viewportX = centroidX,
                                        pixelsPerMs = pinchBaseZoom,
                                        density = currentDensity,
                                    )
                                    // A pinch takes over the gesture; dismiss any open context menu.
                                    menuClipId = null
                                    menuCanvasItemId = null
                                },
                                onPinchMove = { centroidX, spanRatio ->
                                    if (pinchBaseZoom > 0f) {
                                        val newZoom = nlePinchTargetZoom(
                                            basePixelsPerMs = pinchBaseZoom,
                                            spanRatio = spanRatio,
                                            zoomMin = currentZoomMin,
                                            zoomMax = currentZoomMax,
                                        )
                                        if (newZoom != pinchLastZoom) {
                                            pinchLastZoom = newZoom
                                            pinchAnchor = NlePinchAnchor(
                                                targetPixelsPerMs = newZoom,
                                                anchorMs = pinchAnchorMs,
                                                anchorViewportX = centroidX,
                                            )
                                            currentOnZoomChange(newZoom)
                                        }
                                    }
                                },
                                onPinchEnd = {
                                    val anchor = pinchAnchor
                                    if (anchor != null &&
                                        abs(currentPixelsPerMs - anchor.targetPixelsPerMs) <=
                                        maxOf(1e-6f, abs(anchor.targetPixelsPerMs) * 1e-4f)
                                    ) {
                                        pinchAnchor = null
                                    }
                                    pinchBaseZoom = 0f
                                },
                            )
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
                                scrollOffsetPx = scrollOffsetPx,
                                viewportWidthPx = viewportWidthPx,
                            )
                        }
                        rows.forEachIndexed { rowIndex, row ->
                            if (row.canvas) {
                                val track = row.track
                                NleCanvasTrackRow(
                                    track = track,
                                    items = row.canvasItems,
                                    selectedItemId = state.selectedCanvasItemId,
                                    drafts = canvasDrafts,
                                    menuItemId = menuCanvasItemId,
                                    enabled = canvasEnabled,
                                    dimmed = track.muted || track.hidden,
                                    emphasized = state.editorMode == NleEditorMode.CANVAS,
                                    pixelsPerMs = pixelsPerMs,
                                    rowIndex = rowIndex,
                                    rulerHeightPx = rulerHeightPx,
                                    rowHeightPx = trackHeightPx,
                                    visibleStartMs = visibleStartMs,
                                    visibleEndMs = visibleEndMs,
                                    viewportWidthPx = viewportWidthPx,
                                    scrollOffsetPx = scrollOffsetPx,
                                    onScrollBy = { delta ->
                                        scrollOffsetState.value = (
                                            scrollOffsetState.value + delta
                                            ).coerceIn(0f, maxScrollPx)
                                    },
                                    itemHeight = canvasItemHeight,
                                    onSelectItem = actions.onSelectCanvasItem,
                                    onSeek = actions.onSeek,
                                    onClearSelection = actions.onClearClipSelection,
                                    onMenuDismiss = { menuCanvasItemId = null },
                                    onLongPressItem = { item ->
                                        if (item.id != state.selectedCanvasItemId) {
                                            actions.onSelectCanvasItem(item.id)
                                        }
                                        menuCanvasItemId = item.id
                                    },
                                    onRequestDuration = { itemId ->
                                        menuCanvasItemId = null
                                        actions.onSelectCanvasItem(itemId)
                                        actions.onRequestCanvasDurationPanel(itemId)
                                    },
                                    onRequestTextEdit = { itemId ->
                                        menuCanvasItemId = null
                                        actions.onSelectCanvasItem(itemId)
                                        actions.onRequestCanvasTextEdit(itemId)
                                    },
                                    onRequestStyle = { itemId ->
                                        menuCanvasItemId = null
                                        actions.onSelectCanvasItem(itemId)
                                        actions.onRequestCanvasStylePanel(itemId)
                                    },
                                    onDeleteItem = { itemId ->
                                        menuCanvasItemId = null
                                        actions.onDeleteCanvasItem(itemId)
                                    },
                                    onDragStart = { itemId, mode, downContentX, downContentY ->
                                        val item = state.canvasItems.firstOrNull { it.id == itemId }
                                            ?: return@NleCanvasTrackRow
                                        if (itemId != state.selectedCanvasItemId) {
                                            actions.onSelectCanvasItem(itemId)
                                        }
                                        menuCanvasItemId = null
                                        canvasDragSessionState.value = resolveCanvasDragSession(
                                            NleCanvasDragSession(
                                                itemId = item.id,
                                                mode = mode,
                                                downContentX = downContentX,
                                                downContentY = downContentY,
                                            ),
                                        )
                                    },
                                    onDragMove = { totalDelta ->
                                        val session = canvasDragSessionState.value
                                        if (session != null) {
                                            canvasDragSessionState.value = resolveCanvasDragSession(
                                                session,
                                                pointerDeltaPx = totalDelta.x,
                                            )
                                        }
                                    },
                                    onDragEnd = { totalDelta ->
                                        val session = canvasDragSessionState.value
                                        if (session == null) return@NleCanvasTrackRow
                                        val finalSession = resolveCanvasDragSession(
                                            session,
                                            pointerDeltaPx = totalDelta.x,
                                        )
                                        val draft = primaryCanvasDraftFor(finalSession)
                                        canvasDragSessionState.value = null
                                        if (draft != null) {
                                            when (session.mode) {
                                                NleClipDragMode.MOVE -> actions.onMoveCanvasItem(
                                                    session.itemId,
                                                    draft.startMs,
                                                )
                                                NleClipDragMode.TRIM_START -> actions.onTrimCanvasItemStart(
                                                    session.itemId,
                                                    draft.startMs,
                                                )
                                                NleClipDragMode.TRIM_END -> actions.onTrimCanvasItemEnd(
                                                    session.itemId,
                                                    draft.endMs,
                                                )
                                            }
                                        }
                                    },
                                    onDragCancel = { canvasDragSessionState.value = null },
                                    modifier = Modifier
                                        .height(trackHeight)
                                        .testTag("nle-canvas-row-${track.id}"),
                                )
                            } else {
                                val track = row.track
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
                                    enabled = clipEnabled,
                                    pixelsPerMs = pixelsPerMs,
                                    clipHeight = clipHeight,
                                    rowIndex = rowIndex,
                                    rulerHeightPx = rulerHeightPx,
                                    rowHeightPx = trackHeightPx,
                                    visibleStartMs = visibleStartMs,
                                    visibleEndMs = visibleEndMs,
                                    viewportWidthPx = viewportWidthPx,
                                    scrollOffsetPx = scrollOffsetPx,
                                    onScrollBy = { delta ->
                                        scrollOffsetState.value = (
                                            scrollOffsetState.value + delta
                                            ).coerceIn(0f, maxScrollPx)
                                    },
                                    onClipTap = { clip -> actions.onSelectClip(clip.id) },
                                    onClipLongPress = { clip ->
                                        if (clip.id !in state.selectedClipIds) {
                                            actions.onSelectClipGroup(clip.id)
                                        }
                                        menuClipId = clip.id
                                    },
                                    onMenuDismiss = { menuClipId = null },
                                    onClearClipSelection = actions.onClearClipSelection,
                                    onDragStart = { clipId, mode, downContentX, downContentY ->
                                        val clip = project.clip(clipId) ?: return@NleClipTrackRow
                                        val wasSelected = clipId in state.selectedClipIds
                                        if (!wasSelected) actions.onSelectClipGroup(clipId)
                                        val movingIds = when {
                                            mode != NleClipDragMode.MOVE ->
                                                project.expandClipSelection(setOf(clipId))
                                            wasSelected ->
                                                project.expandClipSelection(state.selectedClipIds)
                                            else ->
                                                project.expandClipSelection(setOf(clipId))
                                        }
                                        dragSessionState.value = resolveClipDragSession(
                                            NleDragSession(
                                                clipId = clip.id,
                                                mode = mode,
                                                movingClipIds = movingIds,
                                                downContentX = downContentX,
                                                downContentY = downContentY,
                                            ),
                                        )
                                        dragTargetTrackId = null
                                    },
                                    onDragMove = { totalDelta ->
                                        val session = dragSessionState.value
                                        if (session == null) {
                                            dragTargetTrackId = null
                                        } else {
                                            val updated = resolveClipDragSession(
                                                session,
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
                                        val finalSession = resolveClipDragSession(
                                            session,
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
                                                        (currentProject.clip(session.clipId)
                                                            ?.timelineStartMs ?: 0L)
                                                    if (deltaMs != 0L || targetTrack != null) {
                                                        actions.onMoveClips(
                                                            session.movingClipIds,
                                                            session.clipId,
                                                            deltaMs,
                                                            targetTrack,
                                                        )
                                                    }
                                                }
                                                NleClipDragMode.TRIM_START -> actions.onTrimClipStart(
                                                    session.clipId,
                                                    primaryDraft.startMs,
                                                )
                                                NleClipDragMode.TRIM_END -> actions.onTrimClipEnd(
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
                        val clipGuideResolution = dragSession?.snapResolution?.takeIf {
                            snappingEnabled && it.targetMs in clipSnapCandidates
                        }
                        val canvasGuideResolution = canvasDragSession?.snapResolution?.takeIf {
                            snappingEnabled && it.targetMs in canvasSnapCandidates
                        }
                        val playheadGuideResolution = playheadSnapResolution?.takeIf {
                            snappingEnabled && it.targetMs in playheadSnapCandidates
                        }
                        val isItemDragging = dragSession != null || canvasDragSession != null ||
                            playheadGuideResolution != null
                        val dragGuideX = when {
                            dragSession != null -> {
                                val pointerX = dragSession.downContentX +
                                    dragSession.pointerDeltaPx +
                                    dragSession.scrollDeltaPx -
                                    scrollOffsetPx
                                clipGuideResolution?.let {
                                    it.targetMs * pixelsPerMs * density.density - scrollOffsetPx
                                } ?: pointerX
                            }
                            canvasDragSession != null -> {
                                val pointerX = canvasDragSession.downContentX +
                                    canvasDragSession.pointerDeltaPx +
                                    canvasDragSession.scrollDeltaPx -
                                    scrollOffsetPx
                                canvasGuideResolution?.let {
                                    it.targetMs * pixelsPerMs * density.density - scrollOffsetPx
                                } ?: pointerX
                            }
                            playheadGuideResolution != null ->
                                playheadGuideResolution.targetMs * pixelsPerMs * density.density -
                                    scrollOffsetPx
                            else -> null
                        }
                        if (dragGuideX != null && viewportWidthPx > 0) {
                            Canvas(
                                modifier = Modifier
                                    .matchParentSize()
                                    .zIndex(5f)
                                    .testTag("nle-drag-guide"),
                            ) {
                                val x = dragGuideX.coerceIn(0f, size.width)
                                drawLine(
                                    color = NleDragGuideColor,
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    // A playhead snap guide sits exactly under the cyan playhead
                                    // line, so draw a wider band to keep the target visible.
                                    strokeWidth = if (playheadGuideResolution != null) {
                                        6.dp.toPx()
                                    } else {
                                        2.dp.toPx()
                                    },
                                )
                                drawCircle(
                                    color = NleDragGuideColor,
                                    radius = 4.dp.toPx(),
                                    center = Offset(x, 4.dp.toPx()),
                                )
                            }
                        }
                        val playheadHalfWidthPx = with(density) { 14.dp.toPx() }
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        playheadViewportXPx.roundToInt() -
                                            playheadHalfWidthPx.roundToInt(),
                                        0,
                                    )
                                }
                                .width(28.dp)
                                // The parent Box is measured with unbounded height inside the
                                // vertical scroll, so fillMaxHeight would collapse to the handle
                                // height and hide the playhead line. Match the known content height
                                // explicitly so the line spans every track.
                                .height(contentHeight)
                                .zIndex(6f)
                                .testTag("nle-playhead")
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    // When idle the playhead line itself is the yellow guide; while
                                    // dragging, the guide follows the finger and the playhead turns
                                    // cyan so both references stay visible.
                                    .background(
                                        if (isItemDragging) NlePlayheadColor else NleDragGuideColor,
                                    ),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .width(28.dp)
                                    .height(rulerHeight)
                                    .testTag("nle-playhead-handle")
                                    .then(playheadDragModifier()),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(16.dp)
                                        .height(20.dp)
                                        .clip(
                                            RoundedCornerShape(
                                                bottomStart = 5.dp,
                                                bottomEnd = 5.dp,
                                            ),
                                        )
                                        .background(NlePlayheadColor),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(6.dp)
                                            .height(2.dp)
                                            .background(Color(0xFF06232B)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Track header menu. Canvas tracks can always be added/renamed/deleted (including the last
 * canvas track, and empty tracks are never removed automatically). Mute/hide are disabled in GIF
 * mode because the GIF project model ignores those flags, while GIF video tracks keep their
 * rename/add-canvas actions.
 */
private fun nleTrackMenuActions(
    track: NleTrack,
    isGif: Boolean,
    videoTrackCount: Int,
    audioTrackCount: Int,
    actions: NleTimelineActions,
): List<NleMenuAction> = buildList {
    if (track.type == NleTrackType.CANVAS) {
        add(
            NleMenuAction(
                label = "新增画布轨",
                onClick = actions.onAddCanvasTrack,
            ),
        )
        add(
            NleMenuAction(
                label = if (track.muted) "取消静音轨道" else "静音轨道",
                enabled = !isGif,
                onClick = { actions.onToggleTrackMuted(track.id) },
            ),
        )
        add(
            NleMenuAction(
                label = if (track.hidden) "显示轨道" else "隐藏轨道",
                enabled = !isGif,
                onClick = { actions.onToggleTrackHidden(track.id) },
            ),
        )
        add(
            NleMenuAction(
                label = "重命名轨道",
                onClick = { actions.onRequestRenameTrack(track.id) },
            ),
        )
        add(
            NleMenuAction(
                label = "删除轨道",
                destructive = true,
                onClick = { actions.onRequestDeleteTrack(track.id) },
            ),
        )
        return@buildList
    }
    if (isGif) {
        add(
            NleMenuAction(
                label = "重命名轨道",
                onClick = { actions.onRequestRenameTrack(track.id) },
            ),
        )
        add(
            NleMenuAction(
                label = "新增画布轨",
                onClick = actions.onAddCanvasTrack,
            ),
        )
        return@buildList
    }
    add(
        NleMenuAction(
            label = "新增视频轨",
            enabled = videoTrackCount < NLE_MAX_TRACKS_PER_TYPE,
            onClick = actions.onAddVideoTrack,
        ),
    )
    add(
        NleMenuAction(
            label = "新增音频轨",
            enabled = audioTrackCount < NLE_MAX_TRACKS_PER_TYPE,
            onClick = actions.onAddAudioTrack,
        ),
    )
    add(
        NleMenuAction(
            label = "新增画布轨",
            onClick = actions.onAddCanvasTrack,
        ),
    )
    add(
        NleMenuAction(
            label = if (track.muted) "取消静音轨道" else "静音轨道",
            onClick = { actions.onToggleTrackMuted(track.id) },
        ),
    )
    if (track.type == NleTrackType.VIDEO) {
        add(
            NleMenuAction(
                label = if (track.hidden) "显示轨道" else "隐藏轨道",
                onClick = { actions.onToggleTrackHidden(track.id) },
            ),
        )
    }
    add(
        NleMenuAction(
            label = "重命名轨道",
            onClick = { actions.onRequestRenameTrack(track.id) },
        ),
    )
    add(
        NleMenuAction(
            label = "删除轨道",
            enabled = !(track.type == NleTrackType.VIDEO && videoTrackCount <= 1),
            destructive = true,
            onClick = { actions.onRequestDeleteTrack(track.id) },
        ),
    )
}

private fun nleClipMenuActions(
    isGif: Boolean,
    canSplitSelected: Boolean,
    selectedGroups: List<List<NleClip>>,
    singleSelectedClip: NleClip?,
    singleSelectedIndex: Int,
    sortedClips: List<NleClip>,
    canUnlink: Boolean,
    actions: NleTimelineActions,
): List<NleMenuAction> = buildList {
    if (isGif) {
        add(
            NleMenuAction(
                label = "在播放头分割",
                enabled = canSplitSelected,
                onClick = actions.onSplitSelected,
            ),
        )
    }
    add(
        NleMenuAction(
            label = "复制",
            enabled = selectedGroups.isNotEmpty(),
            onClick = actions.onDuplicateSelected,
        ),
    )
    if (isGif) {
        add(
            NleMenuAction(
                label = "前移",
                enabled = singleSelectedClip != null && singleSelectedIndex > 0,
                onClick = { actions.onMoveSelectedClipBy(-1) },
            ),
        )
        add(
            NleMenuAction(
                label = "后移",
                enabled = singleSelectedClip != null &&
                    singleSelectedIndex >= 0 &&
                    singleSelectedIndex < sortedClips.lastIndex,
                onClick = { actions.onMoveSelectedClipBy(1) },
            ),
        )
    } else {
        add(
            NleMenuAction(
                label = "取消链接",
                enabled = canUnlink,
                onClick = actions.onUnlinkSelected,
            ),
        )
    }
    add(
        NleMenuAction(
            label = "变速…",
            enabled = selectedGroups.isNotEmpty(),
            onClick = actions.onRequestSpeedPanel,
        ),
    )
    if (!isGif) {
        add(
            NleMenuAction(
                label = "倒放…",
                enabled = selectedGroups.isNotEmpty(),
                onClick = actions.onRequestReversePanel,
            ),
        )
        if (selectedGroups.any { group -> group.any(NleClip::audioEnabled) }) {
            add(
                NleMenuAction(
                    label = "音调…",
                    enabled = true,
                    onClick = actions.onRequestPitchPanel,
                ),
            )
        }
    }
    add(
        NleMenuAction(
            label = "时长调整…",
            enabled = selectedGroups.size == 1,
            onClick = actions.onRequestDurationPanel,
        ),
    )
    if (isGif) {
        add(
            NleMenuAction(
                label = "导出此片段",
                enabled = singleSelectedClip != null,
                onClick = actions.onExportSelectedClip,
            ),
        )
    }
    add(
        NleMenuAction(
            label = "删除",
            enabled = selectedGroups.isNotEmpty(),
            destructive = true,
            onClick = actions.onDeleteSelected,
        ),
    )
}

@Composable
private fun NleTimelineWheel(
    enabled: Boolean,
    scrollOffsetPx: Float,
    maxScrollPx: Float,
    compact: Boolean,
    onScrollBy: (Float) -> Unit,
) {
    val density = LocalDensity.current
    val canScroll = enabled && maxScrollPx > 0.5f
    val currentOnScrollBy by rememberUpdatedState(onScrollBy)
    val wheelHeight = (if (compact) NLE_WHEEL_COMPACT_HEIGHT_DP else NLE_WHEEL_HEIGHT_DP).dp
    val wheelShape = RoundedCornerShape(50)
    val tickColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(wheelHeight)
            .clip(wheelShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
                wheelShape,
            )
            .alpha(if (canScroll) 1f else 0.55f)
            .pointerInput(enabled, maxScrollPx) {
                if (!enabled || maxScrollPx <= 0f) return@pointerInput
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    // Any point on the bar can start a drag; dragging left advances the timeline.
                    currentOnScrollBy(-dragAmount.x * NLE_WHEEL_SCROLL_FACTOR)
                }
            }
            .testTag("nle-timeline-wheel")
            .semantics { contentDescription = "时间轴滚轮" },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val gap = with(density) { 10.dp.toPx() }
            val tickHeight = size.height * 0.42f
            // The texture moves left with the finger (one tick gap per finger travel gap) so the
            // wheel visibly follows the drag instead of only nudging with the scroll offset.
            val shift = nleWheelTickShiftPx(scrollOffsetPx, gap)
            var x = shift
            while (x < size.width + gap) {
                drawLine(
                    color = tickColor,
                    start = Offset(x, size.height / 2f - tickHeight / 2f),
                    end = Offset(x, size.height / 2f + tickHeight / 2f),
                    strokeWidth = 1.dp.toPx(),
                )
                x += gap
            }
        }
    }
}

/** Horizontal offset of the wheel's tick pattern for a given timeline scroll position. */
internal fun nleWheelTickShiftPx(scrollOffsetPx: Float, gapPx: Float): Float {
    if (gapPx <= 0f) return 0f
    val fingerTravelPx = scrollOffsetPx / NLE_WHEEL_SCROLL_FACTOR
    return -(fingerTravelPx % gapPx)
}

@Composable
private fun NleCanvasZoomBar(
    enabled: Boolean,
    pixelsPerMs: Float,
    zoomMin: Float,
    zoomMax: Float,
    onZoomChange: (Float) -> Unit,
    onFitZoom: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .testTag("nle-canvas-zoom"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.ZoomIn,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val safeMin = zoomMin.coerceAtLeast(0.000001f)
        val safeMax = maxOf(zoomMax, safeMin * 1.001f)
        val sliderMin = ln(safeMin)
        val sliderMax = ln(safeMax)
        Slider(
            value = ln(pixelsPerMs.coerceIn(safeMin, safeMax)),
            onValueChange = { value -> onZoomChange(exp(value).coerceIn(safeMin, safeMax)) },
            valueRange = sliderMin..sliderMax,
            enabled = enabled,
            modifier = Modifier.weight(1f).height(36.dp).testTag("nle-canvas-zoom-slider"),
        )
        IconButton(
            onClick = onFitZoom,
            enabled = enabled,
            modifier = Modifier.size(36.dp).testTag("nle-canvas-fit-timeline"),
        ) {
            Icon(
                Icons.Default.FitScreen,
                contentDescription = "适应时间轴",
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            "${(pixelsPerMs * 1_000f).roundToInt()}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(32.dp),
        )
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
        NleTrackType.CANVAS -> NleCanvasAccent
    }
    val background = when {
        emphasized -> MaterialTheme.colorScheme.primaryContainer
        selected -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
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
        if (track.type == NleTrackType.CANVAS) {
            Icon(
                Icons.Default.Brush,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
        }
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
            val typeLabel = when (track.type) {
                NleTrackType.VIDEO -> "视频"
                NleTrackType.AUDIO -> "音频"
                NleTrackType.CANVAS -> "画布"
            }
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
    viewportWidthPx: Int,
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
    val currentEnabled by rememberUpdatedState(enabled)
    val rowColor = when {
        isDropTarget -> MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)
        emphasized -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f)
        audio -> Color(0xFF162825)
        else -> Color(0xFF241B16)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectNleBackgroundGestures(
                    onTap = { if (currentEnabled) currentOnClear() },
                    onScroll = { currentOnScroll(it) },
                )
            }
            // Expose the highlighted drop target so cross-track drags can be asserted in tests.
            .testTag(if (isDropTarget) "nle-track-drop-target" else "nle-track-row-${track.id}")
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
                    dimmed = track.muted || track.hidden || !enabled,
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
                    viewportWidthPx = viewportWidthPx,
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
    viewportWidthPx: Int,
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
    val viewportStartPx = scrollOffsetPx
    val viewportEndPx = viewportStartPx + viewportWidthPx
    val displayStartPx = displayStartMs * pixelsPerMs * density.density
    val displayEndPx = displayEndMs * pixelsPerMs * density.density
    val startVisible = displayStartPx >= viewportStartPx - 0.5f
    val endVisible = displayEndPx <= viewportEndPx + 0.5f
    // Render exactly the visible slice of the clip. Keeping the block inside the viewport avoids
    // Compose clamping an oversized width (which made long zoomed clips end early) and negative
    // offsets that could paint over the pinned headers.
    val blockStartPx = maxOf(displayStartPx, viewportStartPx)
    val blockEndPx = minOf(displayEndPx, viewportEndPx)
    if (blockEndPx <= blockStartPx) return
    val blockWidthPx = blockEndPx - blockStartPx
    val blockWidth = ((blockEndPx - blockStartPx) / density.density).coerceAtLeast(2f).dp
    val blockOffset = ((blockStartPx - viewportStartPx) / density.density).dp
    val accent = if (audio) NleAudioAccent else NleVideoAccent
    val container = if (audio) NleAudioClipColor else NleVideoClipColor
    val corner = 8.dp
    val clipShape = RoundedCornerShape(
        topStart = if (startVisible) corner else 0.dp,
        bottomStart = if (startVisible) corner else 0.dp,
        topEnd = if (endVisible) corner else 0.dp,
        bottomEnd = if (endVisible) corner else 0.dp,
    )
    val clipHeightPx = with(density) { clipHeight.toPx() }
    val contentStartPx = blockStartPx
    val contentTopPx = rulerHeightPx +
        rowIndex * rowHeightPx +
        (rowHeightPx - clipHeightPx) / 2f
    val handleWidth = if (blockWidth >= 72.dp) 20.dp else 14.dp
    val handleWidthPx = with(density) { handleWidth.toPx() }
    val currentContentStartPx by rememberUpdatedState(contentStartPx)
    val currentContentTopPx by rememberUpdatedState(contentTopPx)
    val currentSelected by rememberUpdatedState(selected)
    val currentStartVisible by rememberUpdatedState(startVisible)
    val currentEndVisible by rememberUpdatedState(endVisible)
    val currentHandleWidthPx by rememberUpdatedState(handleWidthPx)
    val currentBlockWidthPx by rememberUpdatedState(blockWidthPx)
    val rootCoordinates = remember { NleRootCoordinates() }

    fun itemGestureModifier(): Modifier = Modifier
        .onGloballyPositioned { rootCoordinates.coordinates = it }
        .pointerInput(
            clip.id,
            enabled,
            pixelsPerMs,
            clip.timelineStartMs,
            clip.timelineEndMs,
            rowIndex,
        ) {
            if (!enabled) return@pointerInput
            detectNleItemGestures(
                onTap = { currentOnTap() },
                onLongPress = { currentOnLongPress() },
                onDragStart = { down, initialDelta ->
                    val mode = resolveNleItemDragMode(
                        down = down,
                        initialDelta = initialDelta,
                        selected = currentSelected,
                        startVisible = currentStartVisible,
                        endVisible = currentEndVisible,
                        handleWidthPx = currentHandleWidthPx,
                        blockWidthPx = currentBlockWidthPx,
                    )
                    currentOnDragStart(
                        mode,
                        currentContentStartPx + down.x,
                        currentContentTopPx + down.y,
                    )
                },
                onDrag = { currentOnDragMove(it) },
                onDragEnd = { currentOnDragEnd(it) },
                onDragCancel = { currentOnDragCancel() },
                toRoot = rootCoordinates::toRoot,
            )
        }

    Box(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .offset(x = blockOffset)
            .width(blockWidth)
            .height(clipHeight)
            .alpha(if (dimmed) 0.52f else 1f)
            .clip(clipShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else container)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else accent.copy(alpha = 0.5f),
                shape = clipShape,
            )
            .testTag("nle-clip-${clip.id}")
            .then(itemGestureModifier()),
    ) {
        if (clip.keyframes.isNotEmpty()) {
            val keyframeColor = if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                accent
            }
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .testTag("nle-clip-keyframes-${clip.id}"),
            ) {
                drawNleKeyframeMarkers(
                    keyframeTimesMs = clip.keyframes.map { it.timeMs },
                    displayStartMs = displayStartMs,
                    blockStartPx = blockStartPx,
                    pixelsPerMs = pixelsPerMs,
                    density = density.density,
                    color = keyframeColor,
                )
            }
        }
        Row(modifier = Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 4.dp)) {
            Column(
                modifier = Modifier.weight(1f),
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
        if (selected && blockWidth >= 36.dp) {
            if (startVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(handleWidth)
                        .fillMaxHeight()
                        .testTag("nle-clip-trim-start-${clip.id}"),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)),
                    )
                }
            }
            if (endVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(handleWidth)
                        .fillMaxHeight()
                        .testTag("nle-clip-trim-end-${clip.id}"),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)),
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
    track: NleTrack,
    items: List<MediaCanvasItem>,
    selectedItemId: String?,
    drafts: Map<String, NleCanvasDraft>,
    menuItemId: String?,
    enabled: Boolean,
    dimmed: Boolean,
    emphasized: Boolean,
    pixelsPerMs: Float,
    rowIndex: Int,
    rulerHeightPx: Float,
    rowHeightPx: Float,
    visibleStartMs: Long,
    visibleEndMs: Long,
    viewportWidthPx: Int,
    scrollOffsetPx: Float,
    onScrollBy: (Float) -> Unit,
    itemHeight: Dp,
    onSelectItem: (String) -> Unit,
    onSeek: (Long) -> Unit,
    onClearSelection: () -> Unit,
    onMenuDismiss: () -> Unit,
    onLongPressItem: (MediaCanvasItem) -> Unit,
    onRequestDuration: (String) -> Unit,
    onRequestTextEdit: (String) -> Unit,
    onRequestStyle: (String) -> Unit,
    onDeleteItem: (String) -> Unit,
    onDragStart: (String, NleClipDragMode, Float, Float) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnClear by rememberUpdatedState(onClearSelection)
    val currentOnScroll by rememberUpdatedState(onScrollBy)
    val currentEnabled by rememberUpdatedState(enabled)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectNleBackgroundGestures(
                    onTap = { if (currentEnabled) currentOnClear() },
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
            (item.endMs >= visibleStartMs - 1_000L && item.startMs <= visibleEndMs + 1_000L) ||
                item.id in drafts
        }
        visibleItems.forEach { item ->
            key(item.id) {
                val draft = drafts[item.id]
                NleCanvasBlock(
                    item = item,
                    displayStartMs = draft?.startMs ?: item.startMs,
                    displayEndMs = draft?.endMs ?: item.endMs,
                    selected = item.id == selectedItemId,
                    enabled = enabled,
                    dimmed = dimmed,
                    pixelsPerMs = pixelsPerMs,
                    itemHeight = itemHeight,
                    menuExpanded = menuItemId == item.id,
                    rowIndex = rowIndex,
                    rulerHeightPx = rulerHeightPx,
                    rowHeightPx = rowHeightPx,
                    visibleStartMs = visibleStartMs,
                    visibleEndMs = visibleEndMs,
                    viewportWidthPx = viewportWidthPx,
                    scrollOffsetPx = scrollOffsetPx,
                    onTap = {
                        onSelectItem(item.id)
                        onSeek(item.startMs)
                    },
                    onLongPress = { onLongPressItem(item) },
                    onMenuDismiss = onMenuDismiss,
                    onRequestDuration = { onRequestDuration(item.id) },
                    onRequestTextEdit = { onRequestTextEdit(item.id) },
                    onRequestStyle = { onRequestStyle(item.id) },
                    onDelete = { onDeleteItem(item.id) },
                    onDragStart = { mode, contentX, contentY ->
                        onDragStart(item.id, mode, contentX, contentY)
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
private fun BoxScope.NleCanvasBlock(
    item: MediaCanvasItem,
    displayStartMs: Long,
    displayEndMs: Long,
    selected: Boolean,
    enabled: Boolean,
    dimmed: Boolean,
    pixelsPerMs: Float,
    itemHeight: Dp,
    menuExpanded: Boolean,
    rowIndex: Int,
    rulerHeightPx: Float,
    rowHeightPx: Float,
    visibleStartMs: Long,
    visibleEndMs: Long,
    viewportWidthPx: Int,
    scrollOffsetPx: Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onMenuDismiss: () -> Unit,
    onRequestDuration: () -> Unit,
    onRequestTextEdit: () -> Unit,
    onRequestStyle: () -> Unit,
    onDelete: () -> Unit,
    onDragStart: (NleClipDragMode, Float, Float) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
    onDragCancel: () -> Unit,
) {
    val density = LocalDensity.current
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragMove by rememberUpdatedState(onDragMove)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    val durationMs = (displayEndMs - displayStartMs).coerceAtLeast(1L)
    val viewportStartPx = scrollOffsetPx
    val viewportEndPx = viewportStartPx + viewportWidthPx
    val displayStartPx = displayStartMs * pixelsPerMs * density.density
    val displayEndPx = displayEndMs * pixelsPerMs * density.density
    val startVisible = displayStartPx >= viewportStartPx - 0.5f
    val endVisible = displayEndPx <= viewportEndPx + 0.5f
    val blockStartPx = maxOf(displayStartPx, viewportStartPx)
    val blockEndPx = minOf(displayEndPx, viewportEndPx)
    if (blockEndPx <= blockStartPx) return
    val blockWidthPx = blockEndPx - blockStartPx
    val blockWidth = ((blockEndPx - blockStartPx) / density.density).coerceAtLeast(2f).dp
    val blockOffset = ((blockStartPx - viewportStartPx) / density.density).dp
    val corner = 8.dp
    val blockShape = RoundedCornerShape(
        topStart = if (startVisible) corner else 0.dp,
        bottomStart = if (startVisible) corner else 0.dp,
        topEnd = if (endVisible) corner else 0.dp,
        bottomEnd = if (endVisible) corner else 0.dp,
    )
    val itemHeightPx = with(density) { itemHeight.toPx() }
    val contentStartPx = blockStartPx
    val contentTopPx = rulerHeightPx +
        rowIndex * rowHeightPx +
        (rowHeightPx - itemHeightPx) / 2f
    val handleWidth = if (blockWidth >= 72.dp) 20.dp else 14.dp
    val handleWidthPx = with(density) { handleWidth.toPx() }
    val currentContentStartPx by rememberUpdatedState(contentStartPx)
    val currentContentTopPx by rememberUpdatedState(contentTopPx)
    val currentSelected by rememberUpdatedState(selected)
    val currentStartVisible by rememberUpdatedState(startVisible)
    val currentEndVisible by rememberUpdatedState(endVisible)
    val currentHandleWidthPx by rememberUpdatedState(handleWidthPx)
    val currentBlockWidthPx by rememberUpdatedState(blockWidthPx)
    val rootCoordinates = remember { NleRootCoordinates() }

    fun itemGestureModifier(): Modifier = Modifier
        .onGloballyPositioned { rootCoordinates.coordinates = it }
        .pointerInput(
            item.id,
            enabled,
            pixelsPerMs,
            item.startMs,
            item.endMs,
            rowIndex,
        ) {
            if (!enabled) return@pointerInput
            detectNleItemGestures(
                onTap = { currentOnTap() },
                onLongPress = { currentOnLongPress() },
                onDragStart = { down, initialDelta ->
                    val mode = resolveNleItemDragMode(
                        down = down,
                        initialDelta = initialDelta,
                        selected = currentSelected,
                        startVisible = currentStartVisible,
                        endVisible = currentEndVisible,
                        handleWidthPx = currentHandleWidthPx,
                        blockWidthPx = currentBlockWidthPx,
                    )
                    currentOnDragStart(
                        mode,
                        currentContentStartPx + down.x,
                        currentContentTopPx + down.y,
                    )
                },
                onDrag = { currentOnDragMove(it) },
                onDragEnd = { currentOnDragEnd(it) },
                onDragCancel = { currentOnDragCancel() },
                toRoot = rootCoordinates::toRoot,
            )
        }

    Box(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .offset(x = blockOffset)
            .width(blockWidth)
            .height(itemHeight)
            .alpha(if (dimmed || !enabled) 0.52f else 1f)
            .clip(blockShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else NleCanvasClipColor)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else NleCanvasAccent,
                shape = blockShape,
            )
            .testTag("nle-canvas-${item.id}")
            .then(itemGestureModifier()),
    ) {
        if (item.keyframes.isNotEmpty()) {
            val keyframeColor = if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                NleCanvasAccent
            }
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .testTag("nle-canvas-keyframes-${item.id}"),
            ) {
                drawNleKeyframeMarkers(
                    keyframeTimesMs = item.keyframes.map { it.timeMs },
                    displayStartMs = displayStartMs,
                    blockStartPx = blockStartPx,
                    pixelsPerMs = pixelsPerMs,
                    density = density.density,
                    color = keyframeColor,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(item.color)),
            )
            Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                Text(
                    nleCanvasTypeLabel(item.type),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                )
                if (blockWidth >= 72.dp) {
                    Text(
                        formatTrimTime(durationMs),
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
        if (enabled && selected && blockWidth >= 36.dp) {
            if (startVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(handleWidth)
                        .fillMaxHeight()
                        .testTag("nle-canvas-trim-start-${item.id}"),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)),
                    )
                }
            }
            if (endVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(handleWidth)
                        .fillMaxHeight()
                        .testTag("nle-canvas-trim-end-${item.id}"),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = onMenuDismiss,
            modifier = Modifier.testTag("nle-canvas-menu-${item.id}"),
        ) {
            Text(
                "画布 · ${nleCanvasTypeLabel(item.type)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
            DropdownMenuItem(
                text = { Text("精确调整时长") },
                onClick = {
                    onMenuDismiss()
                    onRequestDuration()
                },
            )
            if (item.type == MediaCanvasType.TEXT) {
                DropdownMenuItem(
                    text = { Text("编辑文字") },
                    onClick = {
                        onMenuDismiss()
                        onRequestTextEdit()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("调整样式") },
                onClick = {
                    onMenuDismiss()
                    onRequestStyle()
                },
            )
            DropdownMenuItem(
                text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                onClick = {
                    onMenuDismiss()
                    onDelete()
                },
            )
        }
    }
}

/**
 * Resolves the scroll offset synchronously during composition. Updating it only in a
 * LaunchedEffect made the timeline paint one frame at the new zoom with the old scroll offset,
 * which showed up as playhead/clip flicker while dragging the zoom slider.
 */
private fun resolveNleScrollOffset(
    tracker: NleScrollTracker,
    stateScrollPx: Float,
    pixelsPerMs: Float,
    viewportWidthPx: Int,
    contentDurationMs: Long,
    restore: NleTimelineRestore,
    zoomMin: Float,
    zoomMax: Float,
    playheadMs: Long,
    density: Float,
): NleResolvedScroll {
    if (viewportWidthPx <= 0 || pixelsPerMs <= 0f || density <= 0f) {
        return NleResolvedScroll(stateScrollPx, centerRestored = !restore.restoreCenter)
    }
    val maxScroll = (
        contentDurationMs.coerceAtLeast(1L) * pixelsPerMs * density - viewportWidthPx
        ).coerceAtLeast(0f)
    val restoreCenterNow = restore.restoreCenter &&
        !tracker.initialCenterApplied &&
        restore.zoomRangeReady &&
        pixelsPerMs in zoomMin..zoomMax
    val target = when {
        restoreCenterNow -> (
            restore.centerMs * pixelsPerMs * density - viewportWidthPx / 2f
            ).coerceIn(0f, maxScroll)
        tracker.viewportWidthPx > 0 && tracker.viewportWidthPx != viewportWidthPx ->
            nleScrollForViewportResize(
                oldScrollOffsetPx = tracker.scrollPx,
                oldViewportWidthPx = tracker.viewportWidthPx,
                newViewportWidthPx = viewportWidthPx,
                oldPixelsPerMs = tracker.pixelsPerMs,
                newPixelsPerMs = pixelsPerMs,
                contentDurationMs = contentDurationMs,
                density = density,
            )
        tracker.pixelsPerMs > 0f && tracker.pixelsPerMs != pixelsPerMs -> nleScrollForZoom(
            oldPixelsPerMs = tracker.pixelsPerMs,
            newPixelsPerMs = pixelsPerMs,
            scrollOffsetPx = tracker.scrollPx,
            viewportWidthPx = viewportWidthPx,
            playheadMs = playheadMs,
            contentDurationMs = contentDurationMs,
            density = density,
        )
        else -> stateScrollPx
    }
    return NleResolvedScroll(
        scrollPx = target.coerceIn(0f, maxScroll),
        centerRestored = restoreCenterNow || !restore.restoreCenter,
    )
}

private fun previewCanvasDraft(
    item: MediaCanvasItem,
    mode: NleClipDragMode,
    deltaMs: Long,
    contentDurationMs: Long,
    snapResolution: NleSnapResolution?,
): NleCanvasDraft {
    val durationMs = (item.endMs - item.startMs).coerceAtLeast(1L)
    return when (mode) {
        NleClipDragMode.MOVE -> {
            val rawStartMs = item.startMs + deltaMs
            val snappedStartMs = nleSnappedMoveStartMs(rawStartMs, durationMs, snapResolution)
            val allowed = nleCanvasMoveAllowedStartRange(contentDurationMs, durationMs)
            val start = snappedStartMs.coerceIn(allowed.first, allowed.last)
            NleCanvasDraft(item.id, mode, start, start + durationMs)
        }
        NleClipDragMode.TRIM_START -> {
            val allowed = nleCanvasTrimStartAllowedRange(item)
            val start = nleSnappedEdgeMs(item.startMs + deltaMs, snapResolution)
                .coerceIn(allowed.first, allowed.last)
            NleCanvasDraft(item.id, mode, start, item.endMs)
        }
        NleClipDragMode.TRIM_END -> {
            val allowed = nleCanvasTrimEndAllowedRange(item, contentDurationMs)
            val end = nleSnappedEdgeMs(item.endMs + deltaMs, snapResolution)
                .coerceIn(allowed.first, allowed.last)
            NleCanvasDraft(item.id, mode, item.startMs, end)
        }
    }
}

private fun previewClipDraft(
    clip: NleClip,
    mode: NleClipDragMode,
    deltaMs: Long,
    sourceDurationMs: Long?,
    contentDurationMs: Long,
    snapResolution: NleSnapResolution?,
): NleClipDraft {
    val durationMs = clip.outputDurationMs.coerceAtLeast(1L)
    return when (mode) {
        NleClipDragMode.MOVE -> {
            val rawStartMs = clip.timelineStartMs + deltaMs
            val snappedStartMs = nleSnappedMoveStartMs(rawStartMs, durationMs, snapResolution)
            // A move may extend the project; unlike trimming, it is not limited by the
            // current timeline end or by the source duration.
            val allowed = nleClipMoveAllowedStartRange(contentDurationMs)
            val start = snappedStartMs.coerceIn(allowed.first, allowed.last)
            NleClipDraft(clip.id, mode, start, start + durationMs)
        }
        NleClipDragMode.TRIM_START -> {
            val allowed = nleClipTrimStartAllowedRange(clip)
            val start = nleSnappedEdgeMs(clip.timelineStartMs + deltaMs, snapResolution)
                .coerceIn(allowed.first, allowed.last)
            NleClipDraft(clip.id, mode, start, clip.timelineEndMs)
        }
        NleClipDragMode.TRIM_END -> {
            val allowed = nleClipTrimEndAllowedRange(clip, sourceDurationMs, contentDurationMs)
            val end = nleSnappedEdgeMs(clip.timelineEndMs + deltaMs, snapResolution)
                .coerceIn(allowed.first, allowed.last)
            NleClipDraft(clip.id, mode, clip.timelineStartMs, end)
        }
    }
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
    MediaCanvasType.CURVE -> "曲线"
    MediaCanvasType.ARROW -> "箭头"
    MediaCanvasType.TEXT -> "文字"
}

/**
 * Draws small diamonds for keyframe markers. [displayStartMs] follows the drag preview so the
 * markers stay attached to the block while it is moved.
 */
private fun DrawScope.drawNleKeyframeMarkers(
    keyframeTimesMs: List<Long>,
    displayStartMs: Long,
    blockStartPx: Float,
    pixelsPerMs: Float,
    density: Float,
    color: Color,
) {
    if (keyframeTimesMs.isEmpty()) return
    val radius = 4.dp.toPx()
    val centerY = size.height / 2f
    keyframeTimesMs.forEach { localMs ->
        val absoluteMs = displayStartMs + localMs
        val x = absoluteMs * pixelsPerMs * density - blockStartPx
        if (x < -radius || x > size.width + radius) return@forEach
        val diamond = Path().apply {
            moveTo(x, centerY - radius)
            lineTo(x + radius, centerY)
            lineTo(x, centerY + radius)
            lineTo(x - radius, centerY)
            close()
        }
        drawPath(diamond, color)
    }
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
private suspend fun PointerInputScope.detectNleItemGestures(
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: (down: Offset, initialDelta: Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
    onDragCancel: () -> Unit,
    toRoot: (Offset) -> Offset,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val pointerId = down.id
        val slop = viewConfiguration.touchSlop
        // Start dragging a little earlier than the long-press slop so slow cross-track drags do
        // not lose the race against the long-press timeout and open the context menu instead.
        val dragStartSlop = slop * 0.65f
        var total = Offset.Zero
        // Clip and canvas blocks move with the draft. Track the pointer in root coordinates so the
        // block's own displacement is never subtracted from the gesture delta.
        var last = toRoot(down.position)
        val result = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == pointerId }
                if (change == null || change.isConsumed) return@withTimeoutOrNull -1
                if (!change.pressed) {
                    change.consume()
                    return@withTimeoutOrNull 0
                }
                val rootPosition = toRoot(change.position)
                val delta = rootPosition - last
                last = rootPosition
                total += delta
                if (total.getDistance() > dragStartSlop) {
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
                onDragStart(down.position, total)
                onDrag(total)
                var completed = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        // A parent pinch detector consumes the stream when a second finger lands;
                        // cancel the drag instead of fighting over the same pointer.
                        if (change.isConsumed) break
                        if (!change.pressed) {
                            completed = true
                            change.consume()
                            break
                        }
                        val rootPosition = toRoot(change.position)
                        val delta = rootPosition - last
                        last = rootPosition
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

/**
 * Chooses move vs. trim at drag start. The whole block owns the pointer gesture so trim handles
 * never swallow taps or long presses. A vertical drag from an edge still moves the clip so it can
 * be dropped on another track; only a horizontal drag starting in a visible handle trims.
 */
private fun resolveNleItemDragMode(
    down: Offset,
    initialDelta: Offset,
    selected: Boolean,
    startVisible: Boolean,
    endVisible: Boolean,
    handleWidthPx: Float,
    blockWidthPx: Float,
): NleClipDragMode {
    if (!selected) return NleClipDragMode.MOVE
    if (abs(initialDelta.x) < abs(initialDelta.y)) return NleClipDragMode.MOVE
    if (startVisible && down.x <= handleWidthPx) return NleClipDragMode.TRIM_START
    if (endVisible && down.x >= blockWidthPx - handleWidthPx) return NleClipDragMode.TRIM_END
    return NleClipDragMode.MOVE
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

/**
 * Two-finger pinch detector for the timeline viewport. It observes events in the Initial pass and
 * only consumes once a second pointer lands, so a pinch takes over clip drags, trims, playhead
 * drags, long presses and background scroll while single-finger gestures stay untouched. After the
 * pinch ends, events are consumed until every finger is up so lifting the fingers cannot trigger a
 * tap, selection change or seek.
 */
private suspend fun PointerInputScope.detectNlePinchGestures(
    onPinchStart: (centroidX: Float) -> Unit,
    onPinchMove: (centroidX: Float, spanRatio: Float) -> Unit,
    onPinchEnd: () -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var consuming = false
        var pinching = false
        var baseSpanPx = 0f
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (consuming) event.changes.forEach { it.consume() }
            if (pressed.isEmpty()) {
                if (pinching) onPinchEnd()
                break
            }
            if (pressed.size >= 2) {
                val centroidX = nlePointerCentroidX(pressed)
                val spanPx = nlePointerSpanPx(pressed)
                if (!pinching) {
                    pinching = true
                    consuming = true
                    baseSpanPx = spanPx
                    event.changes.forEach { it.consume() }
                    onPinchStart(centroidX)
                } else {
                    val ratio = if (baseSpanPx > 0f) spanPx / baseSpanPx else 1f
                    onPinchMove(centroidX, ratio)
                }
            } else if (pinching) {
                // One finger lifted: stop zooming but keep swallowing the remaining pointer so
                // it cannot turn into a tap or drag.
                pinching = false
                onPinchEnd()
            }
        }
    }
}

private fun nlePointerCentroidX(changes: List<PointerInputChange>): Float =
    changes.sumOf { it.position.x.toDouble() }.toFloat() / changes.size

private fun nlePointerSpanPx(changes: List<PointerInputChange>): Float {
    var span = 0f
    for (first in changes.indices) {
        for (second in first + 1 until changes.size) {
            val distance = (changes[first].position - changes[second].position).getDistance()
            if (distance > span) span = distance
        }
    }
    return span
}

/** Clamps a pinch zoom result to the ViewModel's supported zoom range. */
internal fun nlePinchTargetZoom(
    basePixelsPerMs: Float,
    spanRatio: Float,
    zoomMin: Float,
    zoomMax: Float,
): Float {
    if (basePixelsPerMs <= 0f || !basePixelsPerMs.isFinite()) return basePixelsPerMs
    val safeMin = zoomMin.coerceAtLeast(0.000001f)
    val safeMax = maxOf(zoomMax, safeMin * 1.001f)
    val ratio = if (spanRatio.isFinite() && spanRatio > 0f) spanRatio else 1f
    return (basePixelsPerMs * ratio).coerceIn(safeMin, safeMax)
}

/** Timeline time currently shown at [viewportX] for the given zoom and scroll offset. */
internal fun nleTimeAtViewportX(
    scrollOffsetPx: Float,
    viewportX: Float,
    pixelsPerMs: Float,
    density: Float,
): Float {
    if (pixelsPerMs <= 0f || density <= 0f) return 0f
    return (scrollOffsetPx + viewportX) / (pixelsPerMs * density)
}

/**
 * Scroll offset that keeps [anchorMs] under [anchorViewportX] at [pixelsPerMs], clamped to the
 * scrollable range so the viewport never exposes empty space before 0 or past the content end.
 */
internal fun nleScrollForPinchAnchor(
    anchorMs: Float,
    anchorViewportX: Float,
    pixelsPerMs: Float,
    contentDurationMs: Long,
    viewportWidthPx: Int,
    density: Float,
): Float {
    if (pixelsPerMs <= 0f || density <= 0f || viewportWidthPx <= 0) return 0f
    val maxScroll = (
        contentDurationMs.coerceAtLeast(1L) * pixelsPerMs * density - viewportWidthPx
        ).coerceAtLeast(0f)
    return (anchorMs * pixelsPerMs * density - anchorViewportX).coerceIn(0f, maxScroll)
}
