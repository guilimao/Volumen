package dev.volumen.android.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.volumen.model.MediaKind
import kotlin.math.abs
import kotlin.math.roundToInt

// Local copies of the editor palette so this file can be composed outside NleEditorScreen
// (for example in Compose previews/tests) with the same visual result.
private val NlePreviewPrimary = Color(0xFFE5B47E)
private val NlePreviewOnPrimary = Color(0xFF2B1A0D)
private val NlePreviewSurfaceHighest = Color(0xFF30251E)
private val NlePreviewSnapGuide = Color(0xFF9BC7B8)

private const val NLE_PREVIEW_MIN_TRANSFORM_SIZE = 0.05f
private val NLE_PREVIEW_HANDLE_VISUAL_SIZE = 30.dp
// The touch target is deliberately larger than the 30dp visual circle: at the frame edge the
// visual handle is clamped 15dp inside the corner, so a 30dp hit radius still leaves >=44dp of
// usable target inside the preview while keeping the handle easy to grab from slightly outside.
private val NLE_PREVIEW_HANDLE_TOUCH_SIZE = 60.dp
private val NLE_PREVIEW_HANDLE_HIT_RADIUS = 30.dp
private val NLE_PREVIEW_BOX_HIT_SLOP = 4.dp
private val NLE_PREVIEW_SNAP_DISTANCE = 8.dp

/** What a pointer-down on the video transform overlay starts. */
internal enum class NleVideoTransformHit { NONE, MOVE, RESIZE }

/** Screen-space placement of the bottom-right resize handle for one transform. */
internal data class NlePreviewHandleLayout(
    val visualLeftPx: Float,
    val visualTopPx: Float,
    val visualSizePx: Float,
    val center: Offset,
)

internal fun nlePreviewHandleLayout(
    transform: NleTransform,
    layerWidth: Float,
    layerHeight: Float,
    visualSizePx: Float,
): NlePreviewHandleLayout {
    val rectLeft = transform.x * layerWidth
    val rectTop = transform.y * layerHeight
    val rectWidth = (transform.width * layerWidth).coerceAtLeast(1f)
    val rectHeight = (transform.height * layerHeight).coerceAtLeast(1f)
    // The visual handle is kept fully inside the preview so it stays visible at the frame edge.
    val left = (rectLeft + rectWidth - visualSizePx / 2f)
        .coerceIn(0f, (layerWidth - visualSizePx).coerceAtLeast(0f))
    val top = (rectTop + rectHeight - visualSizePx / 2f)
        .coerceIn(0f, (layerHeight - visualSizePx).coerceAtLeast(0f))
    return NlePreviewHandleLayout(
        visualLeftPx = left,
        visualTopPx = top,
        visualSizePx = visualSizePx,
        center = Offset(left + visualSizePx / 2f, top + visualSizePx / 2f),
    )
}

/**
 * Hit testing for direct manipulation. The handle gets a generous circular touch target (the
 * visual circle is smaller) so a slightly imprecise press still resizes, while anywhere inside the
 * rectangle away from that target starts a move.
 */
internal fun nleVideoTransformHitTest(
    touch: Offset,
    transform: NleTransform,
    layerWidth: Float,
    layerHeight: Float,
    handleVisualSizePx: Float,
    handleHitRadiusPx: Float,
    boxSlopPx: Float = 0f,
): NleVideoTransformHit {
    if (layerWidth <= 0f || layerHeight <= 0f) return NleVideoTransformHit.NONE
    val rectLeft = transform.x * layerWidth
    val rectTop = transform.y * layerHeight
    val rectRight = rectLeft + transform.width * layerWidth
    val rectBottom = rectTop + transform.height * layerHeight
    val handle = nlePreviewHandleLayout(transform, layerWidth, layerHeight, handleVisualSizePx)
    if ((touch - handle.center).getDistance() <= handleHitRadiusPx) {
        return NleVideoTransformHit.RESIZE
    }
    val insideBox = touch.x >= rectLeft - boxSlopPx &&
        touch.x <= rectRight + boxSlopPx &&
        touch.y >= rectTop - boxSlopPx &&
        touch.y <= rectBottom + boxSlopPx
    return if (insideBox) NleVideoTransformHit.MOVE else NleVideoTransformHit.NONE
}

/** Normalized snap lines (project frame, other layers' edges and centers) for transform edits. */
internal data class NleTransformSnapTargets(
    val x: List<Float>,
    val y: List<Float>,
)

/** A snap line to draw while a transform edit is snapped to [position] on one axis. */
internal data class NleTransformSnapGuide(
    val vertical: Boolean,
    val position: Float,
)

internal data class NleTransformSnapResult(
    val transform: NleTransform,
    val guides: List<NleTransformSnapGuide>,
)

private fun MutableSet<Float>.addTransformEdges(
    yTargets: MutableSet<Float>,
    transform: NleTransform,
    includeCenters: Boolean,
) {
    add(transform.x)
    add(transform.x + transform.width)
    yTargets.add(transform.y)
    yTargets.add(transform.y + transform.height)
    if (includeCenters) {
        add(transform.x + transform.width / 2f)
        yTargets.add(transform.y + transform.height / 2f)
    }
}

/**
 * Collects the displayed rectangle edges of every other video layer at the current playhead,
 * plus the project frame boundaries and (optionally) center lines. The selected clip itself is
 * excluded so it never snaps to its own rectangle.
 */
internal fun nleTransformSnapTargets(
    state: MediaTrimEditorState,
    excludeClipId: String?,
    includeCenters: Boolean = true,
): NleTransformSnapTargets {
    val xTargets = linkedSetOf(0f, 1f)
    val yTargets = linkedSetOf(0f, 1f)
    if (includeCenters) {
        xTargets += 0.5f
        yTargets += 0.5f
    }
    val project = state.project
    if (project == null) {
        return NleTransformSnapTargets(xTargets.toList(), yTargets.toList())
    }
    val projectWidth = project.width.takeIf { it > 0 } ?: state.width
    val projectHeight = project.height.takeIf { it > 0 } ?: state.height
    val playheadMs = state.playheadTimelineMs
    for (clip in project.clips) {
        if (clip.id == excludeClipId) continue
        if (!clip.videoEnabled) continue
        val track = project.track(clip.trackId) ?: continue
        if (track.type != NleTrackType.VIDEO || track.hidden) continue
        if (playheadMs < clip.timelineStartMs || playheadMs >= clip.timelineEndMs) continue
        val source = project.source(clip.sourceId)
        val resolved = clip.resolvedVideoTransform(
            projectWidth = projectWidth,
            projectHeight = projectHeight,
            sourceWidth = source?.width ?: 0,
            sourceHeight = source?.height ?: 0,
            localMs = (playheadMs - clip.timelineStartMs).coerceAtLeast(0L),
        )
        xTargets.addTransformEdges(yTargets, resolved, includeCenters)
    }
    for (item in project.visibleCanvasItems(state.canvasItems)) {
        if (!item.isActiveAt(playheadMs)) continue
        val resolved = item.resolvedAt(playheadMs).geometryTransform()
        xTargets.addTransformEdges(yTargets, resolved, includeCenters)
    }
    return NleTransformSnapTargets(xTargets.toList(), yTargets.toList())
}

/**
 * Snaps the moving right/bottom edges produced by a bottom-right resize to the nearest target
 * within the given normalized thresholds. The top-left origin stays fixed.
 */
internal fun nleSnapTransformResize(
    start: NleTransform,
    requestedWidth: Float,
    requestedHeight: Float,
    targets: NleTransformSnapTargets,
    thresholdX: Float,
    thresholdY: Float,
    snapWidth: Boolean = true,
    snapHeight: Boolean = true,
): NleTransformSnapResult {
    val minSize = NLE_PREVIEW_MIN_TRANSFORM_SIZE
    val maxWidth = (1f - start.x).coerceAtLeast(minSize)
    val maxHeight = (1f - start.y).coerceAtLeast(minSize)
    val rawWidth = requestedWidth.coerceIn(minSize, maxWidth)
    val rawHeight = requestedHeight.coerceIn(minSize, maxHeight)
    var width = rawWidth
    var height = rawHeight
    val guides = mutableListOf<NleTransformSnapGuide>()
    if (snapWidth && thresholdX > 0f) {
        val right = start.x + rawWidth
        val candidate = targets.x
            .filter { it >= start.x + minSize && it <= 1f }
            .minByOrNull { abs(it - right) }
        if (candidate != null && abs(candidate - right) <= thresholdX) {
            width = (candidate - start.x).coerceIn(minSize, maxWidth)
            guides += NleTransformSnapGuide(vertical = true, position = candidate)
        }
    }
    if (snapHeight && thresholdY > 0f) {
        val bottom = start.y + rawHeight
        val candidate = targets.y
            .filter { it >= start.y + minSize && it <= 1f }
            .minByOrNull { abs(it - bottom) }
        if (candidate != null && abs(candidate - bottom) <= thresholdY) {
            height = (candidate - start.y).coerceIn(minSize, maxHeight)
            guides += NleTransformSnapGuide(vertical = false, position = candidate)
        }
    }
    return NleTransformSnapResult(
        transform = NleTransform(
            x = start.x,
            y = start.y,
            width = width,
            height = height,
        ).clampedToFrame(),
        guides = guides,
    )
}

/**
 * Snaps a position change: either the leading or the trailing edge of the moving axis can land
 * on a target, whichever needs the smaller movement.
 */
internal fun nleSnapTransformPosition(
    start: NleTransform,
    requestedX: Float,
    requestedY: Float,
    targets: NleTransformSnapTargets,
    thresholdX: Float,
    thresholdY: Float,
    snapX: Boolean = true,
    snapY: Boolean = true,
): NleTransformSnapResult {
    val maxX = (1f - start.width).coerceAtLeast(0f)
    val maxY = (1f - start.height).coerceAtLeast(0f)
    val rawX = requestedX.coerceIn(0f, maxX)
    val rawY = requestedY.coerceIn(0f, maxY)
    var x = rawX
    var y = rawY
    val guides = mutableListOf<NleTransformSnapGuide>()
    if (snapX && thresholdX > 0f) {
        val candidates = mutableListOf<Pair<Float, Float>>()
        for (target in targets.x) {
            if (target in 0f..maxX) candidates += target to target
            val trailingX = target - start.width
            if (trailingX in 0f..maxX) candidates += target to trailingX
        }
        val best = candidates.minByOrNull { abs(it.second - rawX) }
        if (best != null && abs(best.second - rawX) <= thresholdX) {
            x = best.second
            guides += NleTransformSnapGuide(vertical = true, position = best.first)
        }
    }
    if (snapY && thresholdY > 0f) {
        val candidates = mutableListOf<Pair<Float, Float>>()
        for (target in targets.y) {
            if (target in 0f..maxY) candidates += target to target
            val trailingY = target - start.height
            if (trailingY in 0f..maxY) candidates += target to trailingY
        }
        val best = candidates.minByOrNull { abs(it.second - rawY) }
        if (best != null && abs(best.second - rawY) <= thresholdY) {
            y = best.second
            guides += NleTransformSnapGuide(vertical = false, position = best.first)
        }
    }
    return NleTransformSnapResult(
        transform = NleTransform(
            x = x,
            y = y,
            width = start.width,
            height = start.height,
        ).clampedToFrame(),
        guides = guides,
    )
}

/** Aspect ratio presets offered by the video object's long-press menu. */
internal enum class NleAspectRatioOption(
    val label: String,
    val tag: String,
    val ratio: Float?,
) {
    ORIGINAL("原始", "original", null),
    SQUARE("1:1", "1-1", 1f),
    LANDSCAPE_16_9("16:9", "16-9", 16f / 9f),
    PORTRAIT_9_16("9:16", "9-16", 9f / 16f),
    STANDARD_4_3("4:3", "4-3", 4f / 3f),
    PORTRAIT_3_4("3:4", "3-4", 3f / 4f),
}

/**
 * Reshapes the selected clip to [option]'s pixel aspect ratio while keeping the larger displayed
 * dimension and preserving the rectangle's center where it fits. The result always stays inside
 * the project frame. [NleAspectRatioOption.ORIGINAL] restores the source media's aspect ratio.
 */
internal fun nleTransformForAspectRatio(
    current: NleTransform,
    option: NleAspectRatioOption,
    projectWidth: Int,
    projectHeight: Int,
    sourceWidth: Int,
    sourceHeight: Int,
): NleTransform {
    val safeCurrent = current.clampedToFrame()
    val pw = projectWidth.takeIf { it > 0 } ?: return safeCurrent
    val ph = projectHeight.takeIf { it > 0 } ?: return safeCurrent
    val targetRatio = when (option) {
        NleAspectRatioOption.ORIGINAL -> if (sourceWidth > 0 && sourceHeight > 0) {
            sourceWidth.toFloat() / sourceHeight.toFloat()
        } else {
            pw.toFloat() / ph.toFloat()
        }
        else -> option.ratio ?: return safeCurrent
    }
    if (!targetRatio.isFinite() || targetRatio <= 0f) return safeCurrent
    // Normalized width / height that yields [targetRatio] in pixels.
    val normalizedRatio = targetRatio * ph.toFloat() / pw.toFloat()
    if (!normalizedRatio.isFinite() || normalizedRatio <= 0f) return safeCurrent
    val pixelWidth = safeCurrent.width * pw
    val pixelHeight = safeCurrent.height * ph
    var width: Float
    var height: Float
    if (pixelWidth >= pixelHeight) {
        width = safeCurrent.width
        height = width / normalizedRatio
    } else {
        height = safeCurrent.height
        width = height * normalizedRatio
    }
    val fitScale = minOf(1f, 1f / width, 1f / height)
    if (fitScale < 1f) {
        width *= fitScale
        height *= fitScale
    }
    val minSize = NleTransform.MIN_TRANSFORM_SIZE
    width = width.coerceIn(minSize, 1f)
    height = height.coerceIn(minSize, 1f)
    val centerX = safeCurrent.x + safeCurrent.width / 2f
    val centerY = safeCurrent.y + safeCurrent.height / 2f
    val x = (centerX - width / 2f).coerceIn(0f, 1f - width)
    val y = (centerY - height / 2f).coerceIn(0f, 1f - height)
    return NleTransform(x = x, y = y, width = width, height = height).clampedToFrame()
}

private enum class NlePreviewMenuPage { CONTEXT, ASPECT, SIZE }

/**
 * Draws the selected video clip's resolved rectangle over the preview and lets the user move it,
 * resize it from the bottom-right handle, or long-press it for the clip context menu.
 *
 * Pointer input lives on a stationary full-size layer that only consumes touches starting inside
 * the rectangle or the handle's (larger) touch target, so the rest of the preview keeps its
 * normal gestures. Resizing snaps the moving edges to the frame, other layers and center lines.
 */
@Composable
internal fun NleVideoTransformOverlay(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onBeginEdit: () -> Unit,
    onUpdateTransform: (NleTransform) -> Unit,
    onEndEdit: () -> Unit,
    modifier: Modifier = Modifier,
    onResetTransform: () -> Unit = {},
) {
    // GIF clips do not carry video transforms through preview/export.
    if (state.source?.kind == MediaKind.GIF) return
    val clip = state.selectedVideoClip ?: return
    val project = state.project ?: return
    val projectWidth = project.width.takeIf { it > 0 } ?: state.width
    val projectHeight = project.height.takeIf { it > 0 } ?: state.height
    val source = project.source(clip.sourceId)
    val localMs = (state.playheadTimelineMs - clip.timelineStartMs).coerceAtLeast(0L)
    val transform = clip.resolvedVideoTransform(
        projectWidth = projectWidth,
        projectHeight = projectHeight,
        sourceWidth = source?.width ?: 0,
        sourceHeight = source?.height ?: 0,
        localMs = localMs,
    )
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val currentTransform by rememberUpdatedState(transform)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnBegin by rememberUpdatedState(onBeginEdit)
    val currentOnUpdate by rememberUpdatedState(onUpdateTransform)
    val currentOnEnd by rememberUpdatedState(onEndEdit)
    val currentOnReset by rememberUpdatedState(onResetTransform)
    val snapTargets = remember(state.project, state.canvasItems, state.playheadTimelineMs, clip.id) {
        nleTransformSnapTargets(state = state, excludeClipId = clip.id)
    }
    val currentSnapTargets by rememberUpdatedState(snapTargets)

    var menuPage by remember { mutableStateOf<NlePreviewMenuPage?>(null) }
    var menuAnchor by remember { mutableStateOf(Offset.Zero) }
    var snapGuides by remember { mutableStateOf<List<NleTransformSnapGuide>>(emptyList()) }
    var sizeEditActive by remember { mutableStateOf(false) }

    fun closeMenu() {
        if (sizeEditActive) {
            sizeEditActive = false
            currentOnEnd()
        }
        snapGuides = emptyList()
        menuPage = null
    }

    val openMenu: (Offset) -> Unit = { anchor ->
        if (currentEnabled) {
            menuAnchor = anchor
            menuPage = NlePreviewMenuPage.CONTEXT
            snapGuides = emptyList()
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    val currentOpenMenu by rememberUpdatedState(openMenu)

    LaunchedEffect(clip.id, enabled) {
        if (!enabled || menuPage != null) closeMenu()
    }
    // If the overlay disappears mid-edit (clip change, playhead leaving the clip, navigation),
    // close the open edit so the ViewModel's transform snapshot does not stay pending.
    DisposableEffect(clip.id) {
        onDispose {
            if (sizeEditActive) {
                sizeEditActive = false
                currentOnEnd()
            }
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val currentWidthPx by rememberUpdatedState(widthPx)
        val currentHeightPx by rememberUpdatedState(heightPx)
        if (widthPx <= 0f || heightPx <= 0f) return@BoxWithConstraints

        val handleVisualSizePx = with(density) { NLE_PREVIEW_HANDLE_VISUAL_SIZE.toPx() }
        val handleTouchSizePx = with(density) { NLE_PREVIEW_HANDLE_TOUCH_SIZE.toPx() }
        val snapDistancePx = with(density) { NLE_PREVIEW_SNAP_DISTANCE.toPx() }
        val rectLeftPx = transform.x * widthPx
        val rectTopPx = transform.y * heightPx
        val rectWidthPx = (transform.width * widthPx).coerceAtLeast(1f)
        val rectHeightPx = (transform.height * heightPx).coerceAtLeast(1f)
        val handleLayout = nlePreviewHandleLayout(transform, widthPx, heightPx, handleVisualSizePx)
        val handleTouchLeftPx = handleLayout.center.x - handleTouchSizePx / 2f
        val handleTouchTopPx = handleLayout.center.y - handleTouchSizePx / 2f

        fun beginPanelEditIfNeeded() {
            if (!sizeEditActive) {
                sizeEditActive = true
                currentOnBegin()
            }
        }

        fun applySizeEdit(
            requestedWidth: Float,
            requestedHeight: Float,
            snapWidth: Boolean,
            snapHeight: Boolean,
        ) {
            val result = nleSnapTransformResize(
                start = currentTransform,
                requestedWidth = requestedWidth,
                requestedHeight = requestedHeight,
                targets = currentSnapTargets,
                thresholdX = snapDistancePx / widthPx,
                thresholdY = snapDistancePx / heightPx,
                snapWidth = snapWidth,
                snapHeight = snapHeight,
            )
            beginPanelEditIfNeeded()
            currentOnUpdate(result.transform)
            snapGuides = result.guides
        }

        fun applyPositionEdit(
            requestedX: Float,
            requestedY: Float,
            snapX: Boolean,
            snapY: Boolean,
        ) {
            val result = nleSnapTransformPosition(
                start = currentTransform,
                requestedX = requestedX,
                requestedY = requestedY,
                targets = currentSnapTargets,
                thresholdX = snapDistancePx / widthPx,
                thresholdY = snapDistancePx / heightPx,
                snapX = snapX,
                snapY = snapY,
            )
            beginPanelEditIfNeeded()
            currentOnUpdate(result.transform)
            snapGuides = result.guides
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("nle-video-transform-overlay")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        if (!currentEnabled) return@awaitEachGesture
                        val layerWidth = currentWidthPx
                        val layerHeight = currentHeightPx
                        if (layerWidth <= 0f || layerHeight <= 0f) {
                            return@awaitEachGesture
                        }
                        val startTransform = currentTransform
                        val hit = nleVideoTransformHitTest(
                            touch = down.position,
                            transform = startTransform,
                            layerWidth = layerWidth,
                            layerHeight = layerHeight,
                            handleVisualSizePx = NLE_PREVIEW_HANDLE_VISUAL_SIZE.toPx(),
                            handleHitRadiusPx = NLE_PREVIEW_HANDLE_HIT_RADIUS.toPx(),
                            boxSlopPx = NLE_PREVIEW_BOX_HIT_SLOP.toPx(),
                        )
                        if (hit == NleVideoTransformHit.NONE) return@awaitEachGesture

                        // Consume the down immediately so a parent/sibling cannot steal the gesture.
                        down.consume()
                        val startTouch = down.position
                        val downTime = down.uptimeMillis
                        val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                        val touchSlop = viewConfiguration.touchSlop
                        val snapPx = NLE_PREVIEW_SNAP_DISTANCE.toPx()
                        val targets = currentSnapTargets
                        var dragging = false
                        var longPressed = false
                        var lastEventTime = downTime
                        try {
                            while (true) {
                                val event = if (!dragging && !longPressed) {
                                    val remaining = longPressTimeoutMs - (lastEventTime - downTime)
                                    if (remaining <= 0L) {
                                        null
                                    } else {
                                        withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                    }
                                } else {
                                    awaitPointerEvent()
                                }
                                if (event == null) {
                                    // Long-press timeout: open the clip menu instead of dragging.
                                    if (!dragging && !longPressed) {
                                        longPressed = true
                                        currentOpenMenu(startTouch)
                                    }
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: break
                                lastEventTime = maxOf(lastEventTime, change.uptimeMillis)
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                val delta = change.position - startTouch
                                if (!dragging && !longPressed && delta.getDistance() > touchSlop) {
                                    dragging = true
                                    currentOnBegin()
                                }
                                if (dragging) {
                                    val next = if (hit == NleVideoTransformHit.RESIZE) {
                                        val result = nleSnapTransformResize(
                                            start = startTransform,
                                            requestedWidth = startTransform.width + delta.x / layerWidth,
                                            requestedHeight = startTransform.height + delta.y / layerHeight,
                                            targets = targets,
                                            thresholdX = snapPx / layerWidth,
                                            thresholdY = snapPx / layerHeight,
                                        )
                                        snapGuides = result.guides
                                        result.transform
                                    } else {
                                        snapGuides = emptyList()
                                        NleTransform(
                                            x = (startTransform.x + delta.x / layerWidth)
                                                .coerceIn(0f, 1f - startTransform.width),
                                            y = (startTransform.y + delta.y / layerHeight)
                                                .coerceIn(0f, 1f - startTransform.height),
                                            width = startTransform.width,
                                            height = startTransform.height,
                                        ).clampedToFrame()
                                    }
                                    currentOnUpdate(next)
                                    change.consume()
                                } else {
                                    // Still inside the slop; keep ownership of the gesture.
                                    change.consume()
                                }
                            }
                        } finally {
                            if (dragging) {
                                snapGuides = emptyList()
                                currentOnEnd()
                            }
                        }
                    }
                },
        ) {
            if (snapGuides.isNotEmpty()) {
                NlePreviewSnapGuides(
                    guides = snapGuides,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("nle-video-snap-guides"),
                )
            }
            Box(
                modifier = Modifier
                    .offset { IntOffset(rectLeftPx.roundToInt(), rectTopPx.roundToInt()) }
                    .size(
                        with(density) { rectWidthPx.toDp() },
                        with(density) { rectHeightPx.toDp() },
                    )
                    .background(NlePreviewPrimary.copy(alpha = 0.06f), RoundedCornerShape(4.dp))
                    .border(2.dp, NlePreviewPrimary, RoundedCornerShape(4.dp))
                    .testTag("nle-video-transform-box")
                    .semantics {
                        contentDescription = "选中视频片段，拖动可移动，拖动右下角手柄可缩放"
                    },
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(handleTouchLeftPx.roundToInt(), handleTouchTopPx.roundToInt()) }
                    .size(NLE_PREVIEW_HANDLE_TOUCH_SIZE)
                    // The handle can sit in the system back-gesture edge zone; exclude the larger
                    // touch target so drag-to-resize is not stolen by the back gesture.
                    .systemGestureExclusion()
                    .testTag("nle-video-transform-handle")
                    .semantics { contentDescription = "拖动调整视频片段大小" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(NLE_PREVIEW_HANDLE_VISUAL_SIZE)
                        .clip(CircleShape)
                        .background(NlePreviewPrimary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.OpenInFull,
                        contentDescription = null,
                        tint = NlePreviewOnPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        val contextPage = menuPage
        if (contextPage == NlePreviewMenuPage.CONTEXT || contextPage == NlePreviewMenuPage.ASPECT) {
            NlePreviewContextMenuPopup(
                page = contextPage,
                anchor = menuAnchor,
                enabled = enabled,
                onDismiss = ::closeMenu,
                onOpenSize = { menuPage = NlePreviewMenuPage.SIZE },
                onOpenAspect = { menuPage = NlePreviewMenuPage.ASPECT },
                onBack = { menuPage = NlePreviewMenuPage.CONTEXT },
                onReset = {
                    closeMenu()
                    currentOnReset()
                },
                onSelectAspect = { option ->
                    val newTransform = nleTransformForAspectRatio(
                        current = currentTransform,
                        option = option,
                        projectWidth = projectWidth,
                        projectHeight = projectHeight,
                        sourceWidth = source?.width ?: 0,
                        sourceHeight = source?.height ?: 0,
                    )
                    closeMenu()
                    currentOnBegin()
                    currentOnUpdate(newTransform)
                    currentOnEnd()
                },
            )
        }
        if (menuPage == NlePreviewMenuPage.SIZE) {
            NlePreviewSizePanelPopup(
                anchor = menuAnchor,
                transform = transform,
                enabled = enabled,
                onDismiss = ::closeMenu,
                onWidthChange = { requested ->
                    applySizeEdit(requested, transform.height, snapWidth = true, snapHeight = false)
                },
                onHeightChange = { requested ->
                    applySizeEdit(transform.width, requested, snapWidth = false, snapHeight = true)
                },
                onPositionXChange = { requested ->
                    applyPositionEdit(requested, transform.y, snapX = true, snapY = false)
                },
                onPositionYChange = { requested ->
                    applyPositionEdit(transform.x, requested, snapX = false, snapY = true)
                },
                onApply = ::closeMenu,
            )
        }
    }
}

@Composable
private fun NlePreviewSnapGuides(
    guides: List<NleTransformSnapGuide>,
    widthPx: Float,
    heightPx: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = 1.5.dp.toPx()
        for (guide in guides) {
            if (guide.vertical) {
                val x = (guide.position * widthPx).coerceIn(0f, size.width)
                drawLine(
                    color = NlePreviewSnapGuide,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = stroke,
                )
            } else {
                val y = (guide.position * heightPx).coerceIn(0f, size.height)
                drawLine(
                    color = NlePreviewSnapGuide,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = stroke,
                )
            }
        }
    }
}

@Composable
private fun NlePreviewContextMenuPopup(
    page: NlePreviewMenuPage,
    anchor: Offset,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onOpenSize: () -> Unit,
    onOpenAspect: () -> Unit,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onSelectAspect: (NleAspectRatioOption) -> Unit,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 8.dp.roundToPx() }
    val positionProvider = remember(anchor, gapPx) {
        NlePreviewMenuPositionProvider(anchor = anchor, gapPx = gapPx)
    }
    Popup(
        popupPositionProvider = positionProvider,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
        onDismissRequest = onDismiss,
    ) {
        Surface(
            modifier = Modifier.testTag("nle-video-context-menu"),
            shape = RoundedCornerShape(16.dp),
            color = NlePreviewSurfaceHighest,
            tonalElevation = 6.dp,
            shadowElevation = 10.dp,
        ) {
            if (page == NlePreviewMenuPage.ASPECT) {
                Column(
                    modifier = Modifier
                        .width(220.dp)
                        .padding(vertical = 6.dp)
                        .testTag("nle-video-aspect-menu"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("nle-video-aspect-back"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text("比例", style = MaterialTheme.typography.titleSmall)
                    }
                    for (option in NleAspectRatioOption.entries) {
                        NlePreviewMenuItem(
                            label = option.label,
                            tag = "nle-video-aspect-${option.tag}",
                            enabled = enabled,
                            onClick = { onSelectAspect(option) },
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.width(220.dp).padding(vertical = 6.dp),
                ) {
                    Text(
                        "视频片段",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    NlePreviewMenuItem(
                        label = "调整尺寸",
                        tag = "nle-video-menu-size",
                        enabled = enabled,
                        icon = Icons.Default.OpenInFull,
                        onClick = onOpenSize,
                    )
                    NlePreviewMenuItem(
                        label = "比例",
                        tag = "nle-video-menu-aspect",
                        enabled = enabled,
                        icon = Icons.Default.Crop,
                        onClick = onOpenAspect,
                    )
                    NlePreviewMenuItem(
                        label = "复原",
                        tag = "nle-video-menu-reset",
                        enabled = enabled,
                        icon = Icons.Default.Replay,
                        onClick = onReset,
                    )
                }
            }
        }
    }
}

@Composable
private fun NlePreviewMenuItem(
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(tag)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = NlePreviewPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NlePreviewSizePanelPopup(
    anchor: Offset,
    transform: NleTransform,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onWidthChange: (Float) -> Unit,
    onHeightChange: (Float) -> Unit,
    onPositionXChange: (Float) -> Unit,
    onPositionYChange: (Float) -> Unit,
    onApply: () -> Unit,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 8.dp.roundToPx() }
    val positionProvider = remember(anchor, gapPx) {
        NlePreviewMenuPositionProvider(anchor = anchor, gapPx = gapPx)
    }
    val minSize = NLE_PREVIEW_MIN_TRANSFORM_SIZE
    val maxWidth = (1f - transform.x).coerceAtLeast(minSize)
    val maxHeight = (1f - transform.y).coerceAtLeast(minSize)
    val widthEnabled = enabled && maxWidth > minSize + 0.0005f
    val heightEnabled = enabled && maxHeight > minSize + 0.0005f
    val widthRange = minSize..maxWidth.coerceAtLeast(minSize + 0.001f)
    val heightRange = minSize..maxHeight.coerceAtLeast(minSize + 0.001f)
    val maxX = (1f - transform.width).coerceAtLeast(0f)
    val maxY = (1f - transform.height).coerceAtLeast(0f)
    val xEnabled = enabled && maxX > 0.0005f
    val yEnabled = enabled && maxY > 0.0005f
    val xRange = 0f..maxX.coerceAtLeast(0.001f)
    val yRange = 0f..maxY.coerceAtLeast(0.001f)

    Popup(
        popupPositionProvider = positionProvider,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
        onDismissRequest = onDismiss,
    ) {
        Surface(
            modifier = Modifier
                .width(300.dp)
                .heightIn(max = 460.dp)
                .testTag("nle-video-size-panel"),
            shape = RoundedCornerShape(16.dp),
            color = NlePreviewSurfaceHighest,
            tonalElevation = 6.dp,
            shadowElevation = 10.dp,
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("调整尺寸", style = MaterialTheme.typography.titleMedium)
                Text(
                    "拖动滑块调整大小和位置，靠近画面或其它图层边缘时自动吸附",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                NlePreviewSliderRow(
                    label = "宽度",
                    valueText = "${(transform.width * 100f).roundToInt()}%",
                    value = transform.width,
                    valueRange = widthRange,
                    enabled = widthEnabled,
                    tag = "nle-video-size-width",
                    onValueChange = onWidthChange,
                )
                NlePreviewSliderRow(
                    label = "高度",
                    valueText = "${(transform.height * 100f).roundToInt()}%",
                    value = transform.height,
                    valueRange = heightRange,
                    enabled = heightEnabled,
                    tag = "nle-video-size-height",
                    onValueChange = onHeightChange,
                )
                NlePreviewSliderRow(
                    label = "水平位置",
                    valueText = "${(transform.x * 100f).roundToInt()}%",
                    value = transform.x,
                    valueRange = xRange,
                    enabled = xEnabled,
                    tag = "nle-video-position-x",
                    onValueChange = onPositionXChange,
                )
                NlePreviewSliderRow(
                    label = "垂直位置",
                    valueText = "${(transform.y * 100f).roundToInt()}%",
                    value = transform.y,
                    valueRange = yRange,
                    enabled = yEnabled,
                    tag = "nle-video-position-y",
                    onValueChange = onPositionYChange,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onApply,
                        enabled = enabled,
                        modifier = Modifier.testTag("nle-video-size-apply"),
                    ) {
                        Text("应用")
                    }
                }
            }
        }
    }
}

@Composable
private fun NlePreviewSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    tag: String,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(
                valueText,
                style = MaterialTheme.typography.labelMedium,
                color = NlePreviewPrimary,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

/** Places the context menu near the pressed point, clamped inside the visible window. */
private class NlePreviewMenuPositionProvider(
    private val anchor: Offset,
    private val gapPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val margin = gapPx
        val anchorX = anchorBounds.left + anchor.x.roundToInt()
        val anchorY = anchorBounds.top + anchor.y.roundToInt()
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        val maxY = (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)
        val x = (anchorX - popupContentSize.width / 2).coerceIn(margin, maxX)
        val below = anchorY + gapPx
        val above = anchorY - popupContentSize.height - gapPx
        val y = if (below <= windowSize.height - popupContentSize.height - margin) {
            below.coerceIn(margin, maxY)
        } else {
            above.coerceIn(margin, maxY)
        }
        return IntOffset(x, y)
    }
}
