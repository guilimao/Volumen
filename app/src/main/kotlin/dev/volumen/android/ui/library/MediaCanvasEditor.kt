package dev.volumen.android.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val canvasPalette = listOf(
    Color.White,
    Color.Black,
    Color(0xFFFF3B30),
    Color(0xFFFF9500),
    Color(0xFFFFCC00),
    Color(0xFF34C759),
    Color(0xFF00C7BE),
    Color(0xFF007AFF),
    Color(0xFFAF52DE),
)

private const val MAX_CANVAS_STROKE_POINTS = 600
private const val MIN_CANVAS_STROKE_STEP = 0.0015f

@Composable
internal fun MediaCanvasToolBar(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onToolChange: (MediaCanvasTool) -> Unit,
    onColorChange: (Int) -> Unit,
    onStrokeWidthChange: (Float) -> Unit,
    onShapeChange: (MediaCanvasShape) -> Unit = {},
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    compact: Boolean = false,
) {
    if (compact) {
        Row(
            modifier = Modifier.fillMaxWidth().testTag("nle-canvas-toolbar"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CanvasToolChip(MediaCanvasTool.SELECT, "选择", Icons.Default.TouchApp, state.canvasTool, enabled, onToolChange)
                CanvasToolChip(MediaCanvasTool.PEN, "画笔", Icons.Default.Create, state.canvasTool, enabled, onToolChange)
                CanvasToolChip(MediaCanvasTool.TEXT, "文字", Icons.Default.TextFields, state.canvasTool, enabled, onToolChange)
                CanvasToolChip(MediaCanvasTool.SHAPE, "图形", Icons.Default.CropSquare, state.canvasTool, enabled, onToolChange)
                CanvasToolChip(MediaCanvasTool.ERASER, "擦除", Icons.AutoMirrored.Filled.Backspace, state.canvasTool, enabled, onToolChange)
                if (state.canvasTool == MediaCanvasTool.SHAPE) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(24.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    CanvasShapeChips(
                        selectedShape = state.canvasShape,
                        enabled = enabled,
                        onShapeChange = onShapeChange,
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(24.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                canvasPalette.forEach { color ->
                    val selected = state.canvasColor == color.toArgb()
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(color)
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                shape = CircleShape,
                            )
                            .clickable(enabled = enabled) { onColorChange(color.toArgb()) },
                    )
                }
                if (state.canvasTool in setOf(MediaCanvasTool.PEN, MediaCanvasTool.SHAPE)) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(24.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Text("粗细", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = state.canvasStrokeWidth,
                        onValueChange = onStrokeWidthChange,
                        valueRange = 0.001f..0.1f,
                        enabled = enabled,
                        modifier = Modifier.width(110.dp),
                    )
                    Text(
                        "${(state.canvasStrokeWidth * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            IconButton(onClick = onUndo, enabled = enabled && state.canUndoCanvas) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销画布编辑")
            }
            IconButton(onClick = onRedo, enabled = enabled && state.canRedoCanvas) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做画布编辑")
            }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CanvasToolChip(MediaCanvasTool.SELECT, "选择", Icons.Default.TouchApp, state.canvasTool, enabled, onToolChange)
            CanvasToolChip(MediaCanvasTool.PEN, "画笔", Icons.Default.Create, state.canvasTool, enabled, onToolChange)
            CanvasToolChip(MediaCanvasTool.TEXT, "文字", Icons.Default.TextFields, state.canvasTool, enabled, onToolChange)
            CanvasToolChip(MediaCanvasTool.SHAPE, "图形", Icons.Default.CropSquare, state.canvasTool, enabled, onToolChange)
            CanvasToolChip(MediaCanvasTool.ERASER, "擦除", Icons.AutoMirrored.Filled.Backspace, state.canvasTool, enabled, onToolChange)
            IconButton(onClick = onUndo, enabled = enabled && state.canUndoCanvas) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销画布编辑")
            }
            IconButton(onClick = onRedo, enabled = enabled && state.canRedoCanvas) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做画布编辑")
            }
        }
        if (state.canvasTool == MediaCanvasTool.SHAPE) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "形状",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CanvasShapeChips(
                    selectedShape = state.canvasShape,
                    enabled = enabled,
                    onShapeChange = onShapeChange,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            canvasPalette.forEach { color ->
                val selected = state.canvasColor == color.toArgb()
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape,
                        )
                        .clickable(enabled = enabled) { onColorChange(color.toArgb()) },
                )
            }
        }
        if (state.canvasTool in setOf(MediaCanvasTool.PEN, MediaCanvasTool.SHAPE)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("粗细", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = state.canvasStrokeWidth,
                    onValueChange = onStrokeWidthChange,
                    valueRange = 0.001f..0.1f,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${(state.canvasStrokeWidth * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun CanvasToolChip(
    tool: MediaCanvasTool,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selectedTool: MediaCanvasTool,
    enabled: Boolean,
    onSelect: (MediaCanvasTool) -> Unit,
) {
    FilterChip(
        selected = selectedTool == tool,
        onClick = { onSelect(tool) },
        enabled = enabled,
        label = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        modifier = Modifier.testTag("nle-canvas-tool-${tool.name}"),
    )
}

@Composable
private fun CanvasShapeChips(
    selectedShape: MediaCanvasShape,
    enabled: Boolean,
    onShapeChange: (MediaCanvasShape) -> Unit,
) {
    MediaCanvasShape.entries.forEach { shape ->
        FilterChip(
            selected = selectedShape == shape,
            onClick = { onShapeChange(shape) },
            enabled = enabled,
            label = { Text(shape.label) },
            modifier = Modifier.testTag("nle-canvas-shape-${shape.name}"),
        )
    }
}

@Composable
internal fun MediaCanvasDrawingLayer(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onAddItem: (MediaCanvasItem) -> Unit,
    onSelectItem: (String?) -> Unit,
    onDeleteItem: (String) -> Unit,
    onBeginEdit: () -> Unit,
    onUpdateDraft: (MediaCanvasItem) -> Unit,
    onEndEdit: () -> Unit,
    onAddTextAt: (CanvasPoint) -> Unit,
) {
    val currentState by rememberUpdatedState(state)
    val currentOnAddTextAt by rememberUpdatedState(onAddTextAt)
    var draft by remember(state.canvasTool) { mutableStateOf<MediaCanvasItem?>(null) }
    var layerSize by remember { mutableStateOf(IntSize.Zero) }
    // Preview composition deliberately contains no canvas effect. Compose renders the same scene
    // as the export-time CanvasOverlay, including live drafts, without double-burning video layers.
    // Keyframed layers are resolved at the playhead so live preview, selection and hit testing all
    // follow the animated geometry instead of the static base item.
    val visibleItems = state.visibleCanvasItems()
    val composeActiveItems = MediaCanvasRenderer.resolvedActiveItems(
        items = visibleItems,
        timelinePositionMs = state.playheadTimelineMs,
    )
    val renderItems = draft?.let { draftItem ->
        if (composeActiveItems.any { it.id == draftItem.id }) {
            composeActiveItems
        } else {
            composeActiveItems + draftItem
        }
    } ?: composeActiveItems
    var overlayBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val renderMutex = remember { Mutex() }
    LaunchedEffect(renderItems, state.width, state.height) {
        if (state.width <= 0 || state.height <= 0) {
            overlayBitmap = null
            return@LaunchedEffect
        }
        renderMutex.withLock {
            var rendered: android.graphics.Bitmap? = null
            try {
                rendered = withContext(Dispatchers.Default + NonCancellable) {
                    val scale = (1_280f / maxOf(state.width, state.height)).coerceAtMost(1f)
                    MediaCanvasRenderer.render(
                        items = renderItems,
                        width = (state.width * scale).roundToInt().coerceAtLeast(1),
                        height = (state.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
                overlayBitmap = rendered
                rendered = null
            } finally {
                rendered?.recycle()
            }
        }
    }
    val displayedBitmap = overlayBitmap
    DisposableEffect(displayedBitmap) {
        onDispose { displayedBitmap?.recycle() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("media-canvas-layer")
            .onSizeChanged { layerSize = it }
            .pointerInput(state.canvasTool, enabled, layerSize) {
                if (!enabled || layerSize.width <= 0 || layerSize.height <= 0) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val start = down.position.toCanvasPoint(layerSize)
                    val snapshot = currentState
                    val visibleItems = snapshot.visibleCanvasItems()
                    when (snapshot.canvasTool) {
                        MediaCanvasTool.TEXT -> {
                            if (waitForUpOrCancellation() != null) currentOnAddTextAt(start)
                        }
                        MediaCanvasTool.ERASER -> {
                            if (waitForUpOrCancellation() != null) {
                                hitTestCanvasItem(
                                    items = visibleItems,
                                    timelinePositionMs = snapshot.playheadTimelineMs,
                                    point = start,
                                    videoWidth = snapshot.width,
                                    videoHeight = snapshot.height,
                                )
                                    ?.let { onDeleteItem(it.id) }
                            }
                        }
                        MediaCanvasTool.PEN -> {
                            var item = newCanvasItem(
                                snapshot = snapshot,
                                type = MediaCanvasType.STROKE,
                                start = start,
                            )
                            draft = item
                            drag(down.id) { change ->
                                val point = change.position.toCanvasPoint(layerSize)
                                val previous = item.points.last()
                                val dx = point.x - previous.x
                                val dy = point.y - previous.y
                                if (
                                    item.points.size < MAX_CANVAS_STROKE_POINTS &&
                                    dx * dx + dy * dy >= MIN_CANVAS_STROKE_STEP * MIN_CANVAS_STROKE_STEP
                                ) {
                                    item = item.copy(points = item.points + point)
                                    draft = item
                                }
                                change.consume()
                            }
                            draft = null
                            if (item.points.any { it != item.points.first() }) onAddItem(item)
                        }
                        MediaCanvasTool.SHAPE -> {
                            var item = newCanvasItem(
                                snapshot = snapshot,
                                type = snapshot.canvasShape.canvasType,
                                start = start,
                            )
                            draft = item
                            drag(down.id) { change ->
                                val point = change.position.toCanvasPoint(layerSize)
                                val rect = canvasDragRect(start, point)
                                item = item.copy(
                                    x = rect.x,
                                    y = rect.y,
                                    width = rect.width,
                                    height = rect.height,
                                )
                                draft = item
                                change.consume()
                            }
                            draft = null
                            if (item.width >= 0.005f && item.height >= 0.005f) onAddItem(item)
                        }
                        MediaCanvasTool.SELECT -> {
                            val hit = hitTestCanvasItem(
                                items = visibleItems,
                                timelinePositionMs = snapshot.playheadTimelineMs,
                                point = start,
                                videoWidth = snapshot.width,
                                videoHeight = snapshot.height,
                            )
                            if (hit == null) {
                                onSelectItem(null)
                                waitForUpOrCancellation()
                                return@awaitEachGesture
                            }
                            val selectedHit = requireNotNull(hit)
                            onSelectItem(selectedHit.id)
                            onBeginEdit()
                            var moved = selectedHit
                            drag(down.id) { change ->
                                val visualBounds = if (
                                    moved.type == MediaCanvasType.TEXT &&
                                    snapshot.width > 0 &&
                                    snapshot.height > 0
                                ) {
                                    MediaCanvasRenderer.visualBounds(
                                        moved,
                                        snapshot.width,
                                        snapshot.height,
                                    )
                                } else {
                                    null
                                }
                                moved = moved.movedBy(
                                    dx = change.positionChange().x / layerSize.width,
                                    dy = change.positionChange().y / layerSize.height,
                                    boundsOverride = visualBounds,
                                )
                                draft = moved
                                onUpdateDraft(moved)
                                change.consume()
                            }
                            draft = null
                            onEndEdit()
                        }
                    }
                }
            },
    ) {
        overlayBitmap?.let { bitmap ->
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
            )
        }
        // Selection border and resize handle follow the keyframed geometry visible at the playhead.
        // Layers on muted/hidden canvas tracks are not rendered, so they cannot be selected either.
        val selected = state.resolvedSelectedCanvasItem?.takeIf { item ->
            visibleItems.any { it.id == item.id }
        }
        selected?.let { item ->
            MediaCanvasRenderer.visualBounds(item, state.width, state.height)
                ?: item.boundsForVideo(state.width, state.height)
        }?.let { bounds ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    color = Color(0xFF00C7BE),
                    topLeft = Offset(bounds.left * size.width, bounds.top * size.height),
                    size = Size(
                        (bounds.right - bounds.left) * size.width,
                        (bounds.bottom - bounds.top) * size.height,
                    ),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
            if (
                selected.type != MediaCanvasType.STROKE &&
                state.canvasTool == MediaCanvasTool.SELECT &&
                layerSize.width > 0
            ) {
                CanvasResizeHandle(
                    item = selected,
                    bounds = bounds,
                    layerSize = layerSize,
                    enabled = enabled,
                    onBegin = onBeginEdit,
                    onResize = { width, height ->
                        val resized = selected.resizedTo(width, height)
                        draft = resized
                        onUpdateDraft(resized)
                    },
                    onEnd = {
                        draft = null
                        onEndEdit()
                    },
                )
            }
        }
    }
}

@Composable
private fun CanvasResizeHandle(
    item: MediaCanvasItem,
    bounds: CanvasBounds,
    layerSize: IntSize,
    enabled: Boolean,
    onBegin: () -> Unit,
    onResize: (Float, Float) -> Unit,
    onEnd: () -> Unit,
) {
    val density = LocalDensity.current
    val handleSize = with(density) { 30.dp.roundToPx() }
    val currentItem by rememberUpdatedState(item)
    val currentOnResize by rememberUpdatedState(onResize)
    var originalSize by remember(item.id) { mutableStateOf(Size(0f, 0f)) }
    var dragDelta by remember(item.id) { mutableStateOf(Offset.Zero) }
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (bounds.right * layerSize.width).roundToInt() - handleSize / 2,
                    (bounds.bottom * layerSize.height).roundToInt() - handleSize / 2,
                )
            }
            .size(30.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .pointerInput(item.id, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val selected = currentItem
                    originalSize = Size(selected.width, selected.height)
                    dragDelta = Offset.Zero
                    onBegin()
                    drag(down.id) { change ->
                        dragDelta += change.positionChange()
                        currentOnResize(
                            (originalSize.width + dragDelta.x / layerSize.width).coerceAtLeast(0.02f),
                            (originalSize.height + dragDelta.y / layerSize.height).coerceAtLeast(0.02f),
                        )
                        change.consume()
                    }
                    onEnd()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.OpenInFull,
            contentDescription = "拖动调整画布元素大小",
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun MediaCanvasItemEditor(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onBeginEdit: () -> Unit,
    onUpdateDraft: (MediaCanvasItem) -> Unit,
    onEndEdit: () -> Unit,
    onDelete: (String) -> Unit,
    onEditText: (MediaCanvasItem) -> Unit,
    compact: Boolean = false,
    title: String? = null,
    onClose: (() -> Unit)? = null,
    showTextAction: Boolean = true,
    showDeleteAction: Boolean = true,
) {
    val item = state.selectedCanvasItem ?: return
    val timelineEndMs = maxOf(state.timelineDurationMs, item.endMs, item.startMs + 1L)
    val heading = title ?: "画布 · ${canvasTypeLabel(item.type)}"
    if (compact) {
        Card(modifier = Modifier.fillMaxWidth().testTag("nle-canvas-duration-card")) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        heading,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (showTextAction && item.type == MediaCanvasType.TEXT) {
                        TextButton(onClick = { onEditText(item) }, enabled = enabled) {
                            Text("编辑文字")
                        }
                    }
                    if (showDeleteAction) {
                        IconButton(onClick = { onDelete(item.id) }, enabled = enabled) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "删除画布元素",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (onClose != null) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.size(34.dp).testTag("nle-canvas-card-close"),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "关闭卡片",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "起点 ${formatTrimTime(item.startMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Slider(
                            value = item.startMs.toFloat(),
                            onValueChange = { position ->
                                onBeginEdit()
                                onUpdateDraft(
                                    item.copy(startMs = position.toLong().coerceAtMost(item.endMs - 1L)),
                                )
                            },
                            onValueChangeFinished = onEndEdit,
                            valueRange = 0f..(item.endMs - 1L).coerceAtLeast(1L).toFloat(),
                            enabled = enabled,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "终点 ${formatTrimTime(item.endMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Slider(
                            value = item.endMs.toFloat(),
                            onValueChange = { position ->
                                onBeginEdit()
                                onUpdateDraft(
                                    item.copy(endMs = position.toLong().coerceAtLeast(item.startMs + 1L)),
                                )
                            },
                            onValueChangeFinished = onEndEdit,
                            valueRange = (item.startMs + 1L).toFloat()..timelineEndMs.coerceAtLeast(1L).toFloat(),
                            enabled = enabled,
                        )
                    }
                }
            }
        }
        return
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("nle-canvas-duration-card")) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    heading,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (showTextAction && item.type == MediaCanvasType.TEXT) {
                    TextButton(onClick = { onEditText(item) }, enabled = enabled) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("编辑文字")
                    }
                }
                if (showDeleteAction) {
                    IconButton(onClick = { onDelete(item.id) }, enabled = enabled) {
                        Icon(Icons.Default.Delete, contentDescription = "删除画布元素")
                    }
                }
                if (onClose != null) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("nle-canvas-card-close"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "关闭卡片")
                    }
                }
            }
            Text(
                "起点 ${formatTrimTime(item.startMs)} · 终点 ${formatTrimTime(item.endMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "起点",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = item.startMs.toFloat(),
                onValueChange = { position ->
                    onBeginEdit()
                    onUpdateDraft(item.copy(startMs = position.toLong().coerceAtMost(item.endMs - 1L)))
                },
                onValueChangeFinished = onEndEdit,
                valueRange = 0f..(item.endMs - 1L).coerceAtLeast(1L).toFloat(),
                enabled = enabled,
            )
            Text(
                "终点",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = item.endMs.toFloat(),
                onValueChange = { position ->
                    onBeginEdit()
                    onUpdateDraft(item.copy(endMs = position.toLong().coerceAtLeast(item.startMs + 1L)))
                },
                onValueChangeFinished = onEndEdit,
                valueRange = (item.startMs + 1L).toFloat()..timelineEndMs.coerceAtLeast(1L).toFloat(),
                enabled = enabled,
            )
            Text(
                "拖动时间轴片段两端或使用滑块精确调整显示时段；长按时间轴元素可打开更多操作。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Style card opened from the canvas item's long-press menu. Changes apply only to the selected
 * item; the canvas toolbar continues to define defaults for newly drawn items.
 */
@Composable
internal fun MediaCanvasStyleCard(
    item: MediaCanvasItem,
    enabled: Boolean,
    onColorChange: (Int) -> Unit,
    onBeginEdit: () -> Unit,
    onUpdateDraft: (MediaCanvasItem) -> Unit,
    onEndEdit: () -> Unit,
    onClose: () -> Unit,
    compact: Boolean = false,
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("nle-canvas-style-card"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "调整样式 · ${canvasTypeLabel(item.type)}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(34.dp).testTag("nle-canvas-style-close"),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "关闭样式卡片",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "颜色",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                canvasPalette.forEach { color ->
                    val selected = item.color == color.toArgb()
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(color)
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                },
                                shape = CircleShape,
                            )
                            .clickable(enabled = enabled) { onColorChange(color.toArgb()) }
                            .testTag("nle-canvas-style-color-${color.toArgb()}"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (item.type == MediaCanvasType.TEXT) "描边粗细" else "粗细",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = item.strokeWidth.coerceIn(0.001f, 0.1f),
                    onValueChange = { width ->
                        onBeginEdit()
                        onUpdateDraft(item.copy(strokeWidth = width.coerceIn(0.001f, 0.1f)))
                    },
                    onValueChangeFinished = onEndEdit,
                    valueRange = 0.001f..0.1f,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${(item.strokeWidth * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

internal data class CanvasTextTarget(
    val existingItem: MediaCanvasItem?,
    val position: CanvasPoint?,
    val startMs: Long,
)

@Composable
internal fun MediaCanvasTextDialog(
    state: MediaTrimEditorState,
    existingItem: MediaCanvasItem?,
    position: CanvasPoint?,
    startMs: Long? = null,
    onDismiss: () -> Unit,
    onConfirm: (MediaCanvasItem) -> Unit,
) {
    var text by remember(existingItem?.id, position) { mutableStateOf(existingItem?.text.orEmpty()) }
    val width = existingItem?.width ?: 0.7f
    val height = existingItem?.height ?: 0.22f
    val fixedStartMs = existingItem?.startMs
        ?: (startMs ?: state.playheadTimelineMs).coerceIn(0L, (state.timelineDurationMs - 1L).coerceAtLeast(0L))
    val fixedEndMs = existingItem?.endMs
        ?: (fixedStartMs + 5_000L).coerceAtMost(state.timelineDurationMs).coerceAtLeast(fixedStartMs + 1L)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (existingItem == null) "添加文字" else "编辑文字",
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(34.dp).testTag("nle-canvas-text-close"),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "关闭文字卡片",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 500) text = it },
                label = { Text("文字内容") },
                minLines = 2,
                maxLines = 6,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isNotBlank()) {
                        val item = existingItem?.copy(text = text.trim()) ?: MediaCanvasItem(
                            id = UUID.randomUUID().toString(),
                            type = MediaCanvasType.TEXT,
                            startMs = fixedStartMs,
                            endMs = fixedEndMs,
                            color = state.canvasColor,
                            x = (position?.x ?: 0.1f).coerceIn(0f, (1f - width).coerceAtLeast(0f)),
                            y = (position?.y ?: 0.1f).coerceIn(0f, (1f - height).coerceAtLeast(0f)),
                            width = width,
                            height = height,
                            text = text.trim(),
                        )
                        onConfirm(item)
                    }
                },
                enabled = text.isNotBlank(),
            ) { Text("应用") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun newCanvasItem(
    snapshot: MediaTrimEditorState,
    type: MediaCanvasType,
    start: CanvasPoint,
): MediaCanvasItem {
    val startMs = snapshot.playheadTimelineMs.coerceAtMost((snapshot.timelineDurationMs - 1L).coerceAtLeast(0L))
    val endMs = (startMs + 5_000L).coerceAtMost(snapshot.timelineDurationMs).coerceAtLeast(startMs + 1L)
    return MediaCanvasItem(
        id = UUID.randomUUID().toString(),
        type = type,
        startMs = startMs,
        endMs = endMs,
        color = snapshot.canvasColor,
        strokeWidth = snapshot.canvasStrokeWidth,
        points = if (type == MediaCanvasType.STROKE) listOf(start, start) else emptyList(),
        x = if (type == MediaCanvasType.STROKE) 0f else start.x.coerceAtMost(0.999f),
        y = if (type == MediaCanvasType.STROKE) 0f else start.y.coerceAtMost(0.999f),
        width = if (type == MediaCanvasType.STROKE) 0f else 0.001f,
        height = if (type == MediaCanvasType.STROKE) 0f else 0.001f,
        trackId = snapshot.canvasTargetTrackId(),
    )
}

/** Canvas layers rendered in the preview: layers on muted/hidden canvas tracks are skipped. */
private fun MediaTrimEditorState.visibleCanvasItems(): List<MediaCanvasItem> =
    project?.visibleCanvasItems(canvasItems) ?: canvasItems

/**
 * Canvas track for a newly drawn layer: the selected canvas track when one is active, otherwise
 * the project's first canvas track. Null when the project has no canvas tracks yet; the
 * ViewModel migrates the project and assigns a track when the item is committed.
 */
private fun MediaTrimEditorState.canvasTargetTrackId(): String? = project?.let { project ->
    project.track(selectedTrackId.orEmpty())
        ?.takeIf { it.type == NleTrackType.CANVAS }
        ?.id
        ?: project.canvasTracks().firstOrNull()?.id
}

private fun Offset.toCanvasPoint(size: IntSize): CanvasPoint = CanvasPoint(
    x = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
    y = (y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f),
)

private fun hitTestCanvasItem(
    items: List<MediaCanvasItem>,
    timelinePositionMs: Long,
    point: CanvasPoint,
    videoWidth: Int,
    videoHeight: Int,
): MediaCanvasItem? {
    for (baseItem in items.asReversed()) {
        if (!baseItem.isActiveAt(timelinePositionMs)) continue
        // Hit testing uses the geometry visible at the playhead; the resolved snapshot is returned
        // so a following drag starts from the on-screen position and size.
        val item = baseItem.resolvedAt(timelinePositionMs)
        val bounds = MediaCanvasRenderer.visualBounds(item, videoWidth, videoHeight)
            ?: item.boundsForVideo(videoWidth, videoHeight)
            ?: continue
        // Text ink can be very thin (one short line); give it a small hit slop while keeping the
        // visible selection border tight to the glyphs.
        val slop = if (item.type == MediaCanvasType.TEXT) 0.012f else 0f
        if (
            point.x in (bounds.left - slop)..(bounds.right + slop) &&
            point.y in (bounds.top - slop)..(bounds.bottom + slop)
        ) {
            return item
        }
    }
    return null
}

private fun canvasTypeLabel(type: MediaCanvasType): String = when (type) {
    MediaCanvasType.STROKE -> "画笔"
    MediaCanvasType.RECTANGLE -> "矩形"
    MediaCanvasType.ELLIPSE -> "椭圆"
    MediaCanvasType.CURVE -> "曲线"
    MediaCanvasType.ARROW -> "箭头"
    MediaCanvasType.TEXT -> "文字"
}
