@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.waterfall
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.transformer.CompositionPlayer
import coil.compose.AsyncImage
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.droidsonroids.gif.GifDrawable

private const val MAX_GIF_PREVIEW_BYTES = 256L * 1024 * 1024

/** Full-screen non-linear media editor. The caller owns the selected task/output pair. */
@Composable
fun MediaTrimEditorDialog(
    task: DownloadTask,
    output: DownloadOutput,
    onDismiss: () -> Unit,
    viewModel: MediaTrimViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val export by viewModel.exportState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var speedTargetId by remember { mutableStateOf<String?>(null) }
    var textTarget by remember { mutableStateOf<CanvasTextTarget?>(null) }
    val speedTarget = state.segments.firstOrNull { it.id == speedTargetId }

    LaunchedEffect(task.id, output.name, output.uri) {
        viewModel.load(task, output)
    }

    DisposableEffect(viewModel) {
        onDispose { viewModel.close() }
    }

    val closeEditor: () -> Unit = {
        // Best-effort cancellation even while PUBLISHING; back/close must never trap the user.
        if (export.running) viewModel.cancelExport()
        viewModel.close()
        onDismiss()
    }

    if (task.request.mediaKind == MediaKind.VIDEO || task.request.mediaKind == MediaKind.GIF) {
        Dialog(
            onDismissRequest = closeEditor,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                NleEditorScreen(
                    state = state,
                    export = export,
                    player = viewModel.previewPlayer,
                    viewModel = viewModel,
                    onDismiss = closeEditor,
                )
            }
        }
        return
    }

    Dialog(
        onDismissRequest = closeEditor,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        EditorSystemBars(darkBackground = false)
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                contentWindowInsets = WindowInsets.systemBars
                    .union(WindowInsets.displayCutout)
                    .union(WindowInsets.waterfall),
            ) { innerPadding ->
                BoxWithConstraints(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                ) {
                    val landscape = maxWidth > maxHeight
                    when {
                        state.loading -> Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator()
                                Text("正在读取媒体…")
                                TextButton(onClick = closeEditor) { Text("关闭") }
                            }
                        }
                        state.error != null -> Box(
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TrimMessageCard(
                                    title = "无法打开媒体",
                                    message = state.error.orEmpty(),
                                    error = true,
                                )
                                Button(onClick = { viewModel.load(task, output) }) {
                                    Text("重新加载")
                                }
                                TextButton(onClick = closeEditor) { Text("关闭") }
                            }
                        }
                        else -> {
                            val enabled = state.ready && !export.running
                            if (landscape) {
                                Row(
                                    modifier = Modifier.fillMaxSize().padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    TrimPreviewPane(
                                        state = state,
                                        player = viewModel.previewPlayer,
                                        enabled = enabled,
                                        viewModel = viewModel,
                                        onRequestTextTarget = { textTarget = it },
                                        modifier = Modifier.weight(0.42f).fillMaxHeight(),
                                    )
                                    Column(
                                        modifier = Modifier.weight(0.58f).fillMaxHeight(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        TrimCompactPlaybackBar(
                                            state = state,
                                            enabled = enabled,
                                            viewModel = viewModel,
                                        )
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(1f)
                                                .verticalScroll(rememberScrollState()),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            TrimInspectorPane(
                                                state = state,
                                                enabled = enabled,
                                                viewModel = viewModel,
                                                onSpeed = { speedTargetId = it.id },
                                                onRequestTextTarget = { textTarget = it },
                                            )
                                        }
                                        TrimExportControls(
                                            state = state,
                                            export = export,
                                            onClose = closeEditor,
                                            onExport = viewModel::export,
                                            onRetry = viewModel::retryExport,
                                            onCancel = viewModel::cancelExport,
                                            onOpen = { openTrimResult(context, export.outputUri, state.source?.kind) },
                                            onDone = {
                                                viewModel.close()
                                                onDismiss()
                                            },
                                        )
                                    }
                                }
                            } else {
                                val previewHeight = if (maxHeight >= 1000.dp) 360.dp else 260.dp
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        TrimPreviewPane(
                                            state = state,
                                            player = viewModel.previewPlayer,
                                            enabled = enabled,
                                            viewModel = viewModel,
                                            onRequestTextTarget = { textTarget = it },
                                            modifier = Modifier.fillMaxWidth().height(previewHeight),
                                        )
                                        TrimPlaybackControls(
                                            state = state,
                                            enabled = enabled,
                                            viewModel = viewModel,
                                        )
                                        TrimInspectorPane(
                                            state = state,
                                            enabled = enabled,
                                            viewModel = viewModel,
                                            onSpeed = { speedTargetId = it.id },
                                            onRequestTextTarget = { textTarget = it },
                                        )
                                    }
                                    TrimExportControls(
                                        state = state,
                                        export = export,
                                        onClose = closeEditor,
                                        onExport = viewModel::export,
                                        onRetry = viewModel::retryExport,
                                        onCancel = viewModel::cancelExport,
                                        onOpen = { openTrimResult(context, export.outputUri, state.source?.kind) },
                                        onDone = {
                                            viewModel.close()
                                            onDismiss()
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

    speedTarget?.let { segment ->
        TrimSpeedDialog(
            segment = segment,
            onDismiss = { speedTargetId = null },
            onConfirm = { speed ->
                viewModel.setSegmentSpeed(segment.id, speed)
                speedTargetId = null
            },
        )
    }

    textTarget?.let { target ->
        MediaCanvasTextDialog(
            state = state,
            existingItem = target.existingItem,
            position = target.position,
            startMs = target.startMs,
            onDismiss = { textTarget = null },
            onConfirm = { item ->
                if (target.existingItem == null) {
                    viewModel.addCanvasItem(item)
                } else {
                    viewModel.updateCanvasItem(item)
                }
                textTarget = null
            },
        )
    }
}

@Composable
private fun TrimPreviewPane(
    state: MediaTrimEditorState,
    player: CompositionPlayer?,
    enabled: Boolean,
    viewModel: MediaTrimViewModel,
    onRequestTextTarget: (CanvasTextTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    TrimPreview(state = state, player = player, modifier = modifier) {
        MediaCanvasDrawingLayer(
            state = state,
            enabled = enabled,
            onAddItem = viewModel::addCanvasItem,
            onSelectItem = viewModel::selectCanvasItem,
            onDeleteItem = viewModel::deleteCanvasItem,
            onBeginEdit = viewModel::beginCanvasEdit,
            onUpdateDraft = viewModel::updateCanvasItemDraft,
            onEndEdit = viewModel::endCanvasEdit,
            onAddTextAt = { point ->
                viewModel.pausePreview()
                onRequestTextTarget(
                    CanvasTextTarget(
                        existingItem = null,
                        position = point,
                        startMs = state.playheadTimelineMs,
                    ),
                )
            },
        )
    }
}

@Composable
private fun TrimPlaybackControls(
    state: MediaTrimEditorState,
    enabled: Boolean,
    viewModel: MediaTrimViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${formatTrimTime(state.playheadTimelineMs)} / " +
                        formatTrimTime(state.timelineDurationMs),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "${state.segments.size} 个选段 · 输出时长已计入变速",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = viewModel::previewFromStart,
                enabled = enabled,
            ) {
                Text("从头预览")
            }
            TextButton(
                onClick = viewModel::togglePreview,
                enabled = enabled,
            ) {
                Icon(
                    if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(if (state.playing) "暂停" else "预览")
            }
        }
        PreviewPositionSlider(
            positionMs = state.playheadTimelineMs,
            durationMs = state.timelineDurationMs,
            enabled = enabled,
            onValueChange = viewModel::onPreviewPositionChange,
            onScrubbingChanged = viewModel::onScrubbingChanged,
        )
    }
}

@Composable
private fun TrimCompactPlaybackBar(
    state: MediaTrimEditorState,
    enabled: Boolean,
    viewModel: MediaTrimViewModel,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            "${formatTrimTime(state.playheadTimelineMs)} / ${formatTrimTime(state.timelineDurationMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.widthIn(max = 140.dp),
        )
        IconButton(
            onClick = viewModel::previewFromStart,
            enabled = enabled,
        ) {
            Icon(
                Icons.Default.Replay,
                contentDescription = "从头预览",
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            onClick = viewModel::togglePreview,
            enabled = enabled,
        ) {
            Icon(
                if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (state.playing) "暂停" else "预览",
                modifier = Modifier.size(22.dp),
            )
        }
        Slider(
            value = state.playheadTimelineMs.toFloat(),
            onValueChange = {
                viewModel.onScrubbingChanged(true)
                viewModel.onPreviewPositionChange(it)
            },
            onValueChangeFinished = { viewModel.onScrubbingChanged(false) },
            valueRange = 0f..state.timelineDurationMs.coerceAtLeast(1L).toFloat(),
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TrimInspectorPane(
    state: MediaTrimEditorState,
    enabled: Boolean,
    viewModel: MediaTrimViewModel,
    onSpeed: (TrimSegment) -> Unit,
    onRequestTextTarget: (CanvasTextTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        MediaCanvasToolBar(
            state = state,
            enabled = enabled,
            onToolChange = viewModel::setCanvasTool,
            onColorChange = viewModel::setCanvasColor,
            onStrokeWidthChange = viewModel::setCanvasStrokeWidth,
            onUndo = viewModel::undoCanvas,
            onRedo = viewModel::redoCanvas,
        )
        state.previewError?.let { message ->
            TrimMessageCard(
                title = "预览不可用",
                message = "$message；仍可编辑并导出。",
                error = true,
            )
        }
        state.notice?.let { message ->
            TrimMessageCard(title = "剪辑提示", message = message, error = false)
        }
        TrimTimeline(
            state = state,
            enabled = enabled,
            onSelect = viewModel::selectSegment,
            onFocus = {
                viewModel.selectSegment(it)
                viewModel.seekToSelectionStart()
            },
            onMove = viewModel::moveSegment,
            onAdd = viewModel::addSegment,
            onSplit = viewModel::splitAtPlayhead,
            onDelete = viewModel::deleteSegment,
            onMoveBy = viewModel::moveSegmentBy,
            onSpeed = onSpeed,
            onExport = viewModel::exportSegment,
        )
        state.selectedSegment?.let { segment ->
            TrimSegmentEditor(
                state = state,
                segment = segment,
                enabled = enabled,
                onStartChange = viewModel::onSelectedStartChange,
                onEndChange = viewModel::onSelectedEndChange,
                onSeekStart = viewModel::seekToSelectionStart,
                onSplit = viewModel::splitAtPlayhead,
                onDelete = { viewModel.deleteSegment(segment.id) },
                onMoveBy = { viewModel.moveSegmentBy(segment.id, it) },
                onSpeed = { onSpeed(segment) },
                onExport = { viewModel.exportSegment(segment.id) },
            )
        }
        state.selectedCanvasItem?.let { item ->
            MediaCanvasItemEditor(
                state = state,
                enabled = enabled,
                onBeginEdit = viewModel::beginCanvasEdit,
                onUpdateDraft = viewModel::updateCanvasItemDraft,
                onEndEdit = viewModel::endCanvasEdit,
                onDelete = viewModel::deleteCanvasItem,
                onEditText = { item ->
                    viewModel.pausePreview()
                    onRequestTextTarget(
                        CanvasTextTarget(
                            existingItem = item,
                            position = null,
                            startMs = item.startMs,
                        ),
                    )
                },
            )
        }
        TrimMessageCard(
            title = if (state.source?.kind == MediaKind.GIF) {
                "GIF 多段兼容导出"
            } else {
                "Media3 原分辨率画布导出"
            },
            message = if (state.source?.kind == MediaKind.GIF) {
                "预览与导出都按选段顺序、源区间和变速映射动画帧；" +
                    "导出使用 GifDrawable 解码与 FFmpeg 编码。"
            } else {
                "预览和导出共用时间轴与 MediaCanvasRenderer；MP4 导出通过 " +
                    "Media3 CanvasOverlay 逐帧烧录画布元素。"
            },
            error = false,
        )
        Text(
            listOfNotNull(
                state.width.takeIf { it > 0 }?.let { "${it}×${state.height}" },
                state.fps?.let { "%.2f fps".format(Locale.US, it) },
                state.source?.kind?.let(::trimOutputFormat),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrimPreview(
    state: MediaTrimEditorState,
    player: CompositionPlayer?,
    modifier: Modifier = Modifier.fillMaxWidth().height(260.dp),
    canvasOverlay: @Composable () -> Unit,
) {
    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        val sourceRatio = if (state.width > 0 && state.height > 0) {
            state.width.toFloat() / state.height
        } else {
            16f / 9f
        }
        val contentWidth = if (maxWidth / maxHeight > sourceRatio) maxHeight * sourceRatio else maxWidth
        val contentHeight = if (maxWidth / maxHeight > sourceRatio) maxHeight else maxWidth / sourceRatio
        Box(
            modifier = Modifier
                .size(contentWidth, contentHeight)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black),
        ) {
            val source = state.source
            if (source?.kind == MediaKind.GIF) {
                GifTrimPreview(state = state)
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        PlayerView(context).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.BLACK)
                        }
                    },
                    update = { view -> view.player = player },
                    onRelease = { view -> view.player = null },
                )
            }
            if (!state.previewReady && state.previewError == null && source?.kind != MediaKind.GIF) {
                CircularProgressIndicator(color = Color.White)
            }
            canvasOverlay()
        }
    }
}

@Composable
internal fun GifTrimPreview(state: MediaTrimEditorState) {
    val context = LocalContext.current
    val uri = state.source?.output?.uri.orEmpty()
    var drawable by remember(uri) { mutableStateOf<GifDrawable?>(null) }
    var frameEnds by remember(uri) { mutableStateOf<LongArray?>(null) }
    var previewFile by remember(uri) { mutableStateOf<File?>(null) }
    var decodeFailed by remember(uri) { mutableStateOf(false) }
    var previewBitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    val decodeMutex = remember(uri) { Mutex() }
    val disposed = remember(uri) { AtomicBoolean(false) }

    LaunchedEffect(uri) {
        disposed.set(false)
        decodeFailed = false
        var createdFile: File? = null
        var createdDrawable: GifDrawable? = null
        try {
            val decoded = withContext(Dispatchers.IO) {
                val sourceUri = Uri.parse(uri)
                val file: File = if (sourceUri.scheme == "file") {
                    val sourceFile = sourceUri.path?.let(::File) ?: throw IOException("无法读取 GIF")
                    if (!sourceFile.isFile) throw IOException("GIF 文件不存在")
                    if (sourceFile.length() > MAX_GIF_PREVIEW_BYTES) {
                        throw IOException("GIF 文件过大，请先压缩后再剪辑")
                    }
                    sourceFile
                } else {
                    val declaredLength = context.contentResolver
                        .openAssetFileDescriptor(sourceUri, "r")
                        ?.use { descriptor -> descriptor.length }
                    if (declaredLength != null && declaredLength > MAX_GIF_PREVIEW_BYTES) {
                        throw IOException("GIF 文件过大，请先压缩后再剪辑")
                    }
                    val destination = File.createTempFile("gif-trim-preview-", ".gif", context.cacheDir)
                    createdFile = destination
                    context.contentResolver.openInputStream(sourceUri)?.use { input ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var totalBytes = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (disposed.get()) throw CancellationException("GIF preview disposed")
                                val read = input.read(buffer)
                                if (read < 0) break
                                totalBytes += read
                                if (totalBytes > MAX_GIF_PREVIEW_BYTES) {
                                    throw IOException("GIF 文件过大，请先压缩后再剪辑")
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    } ?: throw IOException("无法读取 GIF")
                    destination
                }
                // Parse the logical screen size before GifDrawable can allocate huge frames.
                validateGifHeader(file)
                val gif = try {
                    GifDrawable(file)
                } catch (error: IOException) {
                    throw IOException("无法解码 GIF：${error.message ?: "文件无效"}")
                }
                createdDrawable = gif
                if (gif.numberOfFrames <= 0) throw IOException("GIF 中没有动画帧")
                if (gif.numberOfFrames > GifFrameExporter.MAX_SOURCE_FRAMES) {
                    throw IOException("GIF 帧数过多，请先压缩后再剪辑")
                }
                var elapsedMs = 0L
                val ends = LongArray(gif.numberOfFrames) { index ->
                    elapsedMs += gif.getFrameDuration(index).toLong().takeIf { it > 0 } ?: 100L
                    elapsedMs
                }
                gif to ends
            }
            if (disposed.get()) {
                runCatching { decoded.first.recycle() }
                createdFile?.delete()
            } else {
                previewFile = createdFile
                drawable = decoded.first
                frameEnds = decoded.second
                createdDrawable = null
                createdFile = null
            }
        } catch (cancelled: CancellationException) {
            createdDrawable?.let { gif -> runCatching { gif.recycle() } }
            createdFile?.delete()
            throw cancelled
        } catch (error: Throwable) {
            // IOException, oversized headers, IllegalArgumentException and OOM all degrade to the
            // static/Coil fallback instead of crashing the editor.
            createdDrawable?.let { gif -> runCatching { gif.recycle() } }
            createdFile?.delete()
            decodeFailed = true
        }
    }

    DisposableEffect(uri) {
        onDispose {
            disposed.set(true)
            val gif = drawable
            if (gif != null) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    decodeMutex.withLock { runCatching { gif.recycle() } }
                }
            }
            runCatching { previewFile?.delete() }
        }
    }

    val previewSegments = state.project
        ?.takeIf { state.source?.kind == MediaKind.GIF }
        ?.toGifSegments()
        ?: state.segments
    val sourcePositionMs = trimTimelinePositionAt(previewSegments, state.playheadTimelineMs)
        ?.sourcePositionMs ?: 0L
    val frameIndex = frameEnds?.let { ends ->
        if (ends.isEmpty()) 0 else ends.indices.firstOrNull { sourcePositionMs < ends[it] } ?: ends.lastIndex
    }
    // Keyed on the decoded frame index so playhead ticks within one GIF frame do not re-decode.
    LaunchedEffect(drawable, frameEnds, frameIndex) {
        val gif = drawable ?: return@LaunchedEffect
        val index = frameIndex ?: return@LaunchedEffect
        decodeMutex.withLock {
            if (disposed.get()) return@withLock
            val holder = AtomicReference<Bitmap?>(null)
            try {
                withContext(Dispatchers.IO) {
                    holder.set(runCatching { gif.seekToFrameAndGet(index) }.getOrNull())
                    currentCoroutineContext().ensureActive()
                }
                val bitmap = holder.getAndSet(null)
                if (bitmap != null && !disposed.get()) {
                    previewBitmap = bitmap
                } else {
                    bitmap?.recycle()
                }
            } finally {
                holder.getAndSet(null)?.recycle()
            }
        }
    }

    // Do not recycle preview frames while they can still be on screen: Compose may draw the
    // previous ImageBitmap for one more frame after a new frame arrives (or while a dialog is
    // being torn down during rotation), and recycling it there crashes with
    // "Canvas: trying to use a recycled bitmap". Let the GC reclaim superseded frames instead.
    when {
        previewBitmap != null -> Image(
            bitmap = requireNotNull(previewBitmap).asImageBitmap(),
            contentDescription = "GIF 选段预览",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
        decodeFailed -> Column(modifier = Modifier.fillMaxSize()) {
            AsyncImage(
                model = uri,
                contentDescription = "GIF 动画预览",
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentScale = ContentScale.Fit,
            )
            Text(
                "无法精确预览 GIF 选段，导出仍会按当前时间轴生成。",
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
            )
        }
        else -> CircularProgressIndicator(color = Color.White)
    }
}

@Composable
private fun PreviewPositionSlider(
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onScrubbingChanged: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("播放头", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = positionMs.toFloat(),
            onValueChange = {
                onScrubbingChanged(true)
                onValueChange(it)
            },
            onValueChangeFinished = { onScrubbingChanged(false) },
            enabled = enabled,
            valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrimTimeline(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onFocus: (String) -> Unit,
    onMove: (String, Int) -> Unit,
    onAdd: () -> Unit,
    onSplit: () -> Unit,
    onDelete: (String) -> Unit,
    onMoveBy: (String, Int) -> Unit,
    onSpeed: (TrimSegment) -> Unit,
    onExport: (String) -> Unit,
) {
    var menuSegmentId by remember { mutableStateOf<String?>(null) }
    var draggedId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    var targetIndex by remember { mutableStateOf(-1) }
    val segmentBounds = remember { mutableStateMapOf<String, Rect>() }
    val scrollState = rememberScrollState()
    val totalDurationMs = state.timelineDurationMs.coerceAtLeast(1L)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("输出时间轴", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onAdd, enabled = enabled) { Text("添加选段") }
            Text(
                "${state.segments.size} 段 · ${formatTrimTime(totalDurationMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
        ) {
            val maximumCardWidth = maxWidth
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scrollState),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.segments.forEachIndexed { index, segment ->
                    key(segment.id) {
                        val cardWidth = (maximumCardWidth * (segment.outputDurationMs.toFloat() / totalDurationMs))
                            .coerceIn(96.dp, 260.dp)
                        val outputStartMs = state.segments.take(index).sumOf { it.outputDurationMs }
                        Box(
                            modifier = Modifier
                                .width(cardWidth)
                                .onGloballyPositioned { coordinates ->
                                    segmentBounds[segment.id] = coordinates.boundsInWindow()
                                },
                        ) {
                            Box(
                                modifier = Modifier
                                    .zIndex(if (draggedId == segment.id) 1f else 0f)
                                    .offset {
                                        IntOffset(
                                            if (draggedId == segment.id) dragOffset.roundToInt() else 0,
                                            0,
                                        )
                                    },
                            ) {
                                TrimSegmentCard(
                                    segment = segment,
                                    index = index,
                                    selected = segment.id == state.selectedSegmentId,
                                    dropTarget = draggedId != null &&
                                        draggedId != segment.id && targetIndex == index,
                                    playheadFraction = if (
                                        state.playheadTimelineMs in outputStartMs until
                                        outputStartMs + segment.outputDurationMs
                                    ) {
                                        ((state.playheadTimelineMs - outputStartMs).toFloat() /
                                            segment.outputDurationMs).coerceIn(0f, 1f)
                                    } else {
                                        null
                                    },
                                    enabled = enabled,
                                    onClick = {
                                        onSelect(segment.id)
                                        onFocus(segment.id)
                                    },
                                    onLongClick = {
                                        onSelect(segment.id)
                                        menuSegmentId = segment.id
                                    },
                                    onDragStart = {
                                        draggedId = segment.id
                                        dragOffset = 0f
                                        targetIndex = index
                                        onSelect(segment.id)
                                    },
                                    onDrag = { amount ->
                                        dragOffset += amount
                                        val bounds = segmentBounds[segment.id]
                                        val draggedCenter = bounds?.center?.x?.plus(dragOffset)
                                        if (draggedCenter != null) {
                                            var bestIndex = index
                                            var bestDistance = Float.MAX_VALUE
                                            state.segments.forEachIndexed { candidateIndex, candidate ->
                                                if (candidate.id == segment.id) return@forEachIndexed
                                                val candidateBounds = segmentBounds[candidate.id]
                                                    ?: return@forEachIndexed
                                                val distance = abs(candidateBounds.center.x - draggedCenter)
                                                if (distance < bestDistance) {
                                                    bestDistance = distance
                                                    bestIndex = candidateIndex
                                                }
                                            }
                                            targetIndex = bestIndex
                                        }
                                    },
                                    onDragEnd = {
                                        draggedId?.let { id -> onMove(id, targetIndex) }
                                        draggedId = null
                                        dragOffset = 0f
                                        targetIndex = -1
                                    },
                                    onDragCancel = {
                                        draggedId = null
                                        dragOffset = 0f
                                        targetIndex = -1
                                    },
                                )
                                DropdownMenu(
                                    expanded = menuSegmentId == segment.id,
                                    onDismissRequest = { menuSegmentId = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("在播放头分割") },
                                        enabled = enabled && segment.id == state.selectedSegmentId &&
                                            state.canSplitSelected,
                                        onClick = {
                                            menuSegmentId = null
                                            onSplit()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("变速…") },
                                        enabled = enabled,
                                        onClick = {
                                            menuSegmentId = null
                                            onSpeed(segment)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("前移") },
                                        enabled = enabled && index > 0,
                                        onClick = {
                                            menuSegmentId = null
                                            onMoveBy(segment.id, -1)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("后移") },
                                        enabled = enabled && index < state.segments.lastIndex,
                                        onClick = {
                                            menuSegmentId = null
                                            onMoveBy(segment.id, 1)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("删除选段") },
                                        enabled = enabled && state.segments.size > 1,
                                        onClick = {
                                            menuSegmentId = null
                                            onDelete(segment.id)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("导出此片段") },
                                        enabled = enabled,
                                        onClick = {
                                            menuSegmentId = null
                                            onExport(segment.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Text(
            "长按卡片打开菜单；拖动卡片右上角手柄可排序。点击卡片定位到该段。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrimSegmentCard(
    segment: TrimSegment,
    index: Int,
    selected: Boolean,
    dropTarget: Boolean,
    playheadFraction: Float?,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val borderColor = when {
        dropTarget -> MaterialTheme.colorScheme.tertiary
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp)
            .combinedClickable(
                enabled = enabled,
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .border(if (selected || dropTarget) 2.dp else 1.dp, borderColor, RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${index + 1}",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        formatTrimSpeed(segment.speed),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(
                        onClick = {},
                        enabled = enabled,
                        modifier = Modifier
                            .size(30.dp)
                            .pointerInput(segment.id, index, enabled) {
                                detectDragGestures(
                                    onDragStart = { onDragStart() },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        onDrag(amount.x)
                                    },
                                    onDragEnd = { onDragEnd() },
                                    onDragCancel = { onDragCancel() },
                                )
                            },
                    ) {
                        Icon(
                            Icons.Default.DragHandle,
                            contentDescription = "拖动排序选段 ${index + 1}",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    "${formatTrimTime(segment.sourceStartMs)} – ${formatTrimTime(segment.sourceEndMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "输出 ${formatTrimTime(segment.outputDurationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (playheadFraction != null) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val x = size.width * playheadFraction
                    drawLine(
                        color = Color.White,
                        start = androidx.compose.ui.geometry.Offset(x, 0f),
                        end = androidx.compose.ui.geometry.Offset(x, size.height),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )
                }
            }
        }
    }
}

@Composable
private fun TrimSegmentEditor(
    state: MediaTrimEditorState,
    segment: TrimSegment,
    enabled: Boolean,
    onStartChange: (Float) -> Unit,
    onEndChange: (Float) -> Unit,
    onSeekStart: () -> Unit,
    onSplit: () -> Unit,
    onDelete: () -> Unit,
    onMoveBy: (Int) -> Unit,
    onSpeed: () -> Unit,
    onExport: () -> Unit,
) {
    val index = state.segments.indexOfFirst { it.id == segment.id }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("选段 ${index + 1}", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "源 ${formatTrimTime(segment.sourceStartMs)} – ${formatTrimTime(segment.sourceEndMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onSpeed, enabled = enabled) {
                    Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(formatTrimSpeed(segment.speed))
                }
            }
            TrimTimeSlider(
                label = "选段起点",
                valueMs = segment.sourceStartMs,
                durationMs = state.durationMs,
                enabled = enabled,
                onValueChange = onStartChange,
                onValueChangeFinished = onSeekStart,
            )
            TrimTimeSlider(
                label = "选段终点",
                valueMs = segment.sourceEndMs,
                durationMs = state.durationMs,
                enabled = enabled,
                onValueChange = onEndChange,
                onValueChangeFinished = onSeekStart,
            )
            Text(
                "源时长 ${formatTrimTime(segment.sourceDurationMs)} · " +
                    "输出 ${formatTrimTime(segment.outputDurationMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onMoveBy(-1) },
                    enabled = enabled && index > 0,
                ) {
                    Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "选段前移")
                }
                IconButton(
                    onClick = { onMoveBy(1) },
                    enabled = enabled && index < state.segments.lastIndex,
                ) {
                    Icon(Icons.Default.KeyboardArrowRight, contentDescription = "选段后移")
                }
                TextButton(onClick = onSplit, enabled = enabled && state.canSplitSelected) {
                    Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("分割")
                }
                IconButton(onClick = onDelete, enabled = enabled && state.segments.size > 1) {
                    Icon(Icons.Default.Delete, contentDescription = "删除选段")
                }
            }
            Button(
                onClick = onExport,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("导出此片段")
            }
        }
    }
}

@Composable
private fun TrimSpeedDialog(
    segment: TrimSegment,
    onDismiss: () -> Unit,
    onConfirm: (Float) -> Unit,
) {
    var speed by remember(segment.id) { mutableStateOf(segment.speed) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选段变速") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "${formatTrimTime(segment.sourceStartMs)} – ${formatTrimTime(segment.sourceEndMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "${formatTrimSpeed(speed)} · 输出 ${formatTrimTime(segment.copy(speed = speed).outputDurationMs)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Slider(
                    value = speed,
                    onValueChange = { speed = (it * 4).roundToInt() / 4f },
                    valueRange = MEDIA_TRIM_MIN_SPEED..MEDIA_TRIM_MAX_SPEED,
                    steps = 14,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0.5f, 1f, 2f, 4f).forEach { preset ->
                        TextButton(onClick = { speed = preset }) { Text(formatTrimSpeed(preset)) }
                    }
                }
                Text(
                    "视频变速会保持音高；GIF 会按速度重新计算每帧显示时长。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(speed) }) { Text("应用") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun TrimTimeSlider(
    label: String,
    valueMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(formatTrimTime(valueMs), style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = valueMs.toFloat(),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
        )
    }
}

@Composable
private fun TrimExportControls(
    state: MediaTrimEditorState,
    export: MediaTrimExportState,
    onClose: () -> Unit,
    onExport: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "关闭剪辑器",
                    modifier = Modifier.size(20.dp),
                )
            }
            when {
                export.running -> {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            export.status,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val progress = export.progress
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                            )
                        }
                    }
                    TextButton(onClick = onCancel) { Text("取消导出") }
                }
                export.phase == MediaTrimPhase.COMPLETED -> {
                    Text(
                        export.outputName ?: export.status,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = onOpen,
                        enabled = export.outputUri != null,
                    ) {
                        Text("打开结果")
                    }
                    TextButton(onClick = onDone) { Text("完成") }
                }
                export.error != null -> {
                    Text(
                        export.error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onRetry, enabled = state.ready) { Text("重试导出") }
                    TextButton(onClick = onDone) { Text("关闭") }
                }
                export.phase == MediaTrimPhase.CANCELLED -> {
                    Text(
                        export.status,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onRetry, enabled = state.ready) { Text("重新导出") }
                    TextButton(onClick = onDone) { Text("关闭") }
                }
                else -> {
                    Button(
                        onClick = onExport,
                        enabled = state.ready && !state.loading,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (state.segments.size > 1) "导出拼接结果" else "导出剪辑结果",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrimMessageCard(title: String, message: String, error: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (error) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (error) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

private fun openTrimResult(context: Context, uriString: String?, kind: MediaKind?) {
    val uri = uriString?.let(Uri::parse) ?: return
    val mime = if (kind == MediaKind.GIF) "image/gif" else "video/mp4"
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
        )
    }.onFailure {
        Toast.makeText(context, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show()
    }
}

private fun trimOutputFormat(kind: MediaKind): String = when (kind) {
    MediaKind.GIF -> "GIF"
    MediaKind.VIDEO -> "MP4"
    else -> kind.name
}

internal fun formatTrimSpeed(speed: Float): String {
    val hundredths = (speed * 100).roundToInt()
    return if (hundredths % 100 == 0) {
        "${hundredths / 100}×"
    } else if (hundredths % 10 == 0) {
        String.format(Locale.US, "%.1f×", speed)
    } else {
        String.format(Locale.US, "%.2f×", speed)
    }
}

internal fun formatTrimTime(timeMs: Long): String {
    val safeMs = timeMs.coerceAtLeast(0)
    val tenths = (safeMs + 50) / 100
    val hours = tenths / 36_000
    val minutes = (tenths / 600) % 60
    val seconds = (tenths / 10) % 60
    val decimal = tenths % 10
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d.%d", hours, minutes, seconds, decimal)
    } else {
        String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, decimal)
    }
}
