@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.waterfall
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.Dialog
import androidx.media3.transformer.CompositionPlayer
import dev.volumen.model.MediaKind
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val NleBackground = Color(0xFF120E0C)
private val NleSurface = Color(0xFF191310)
private val NleSurfaceHigh = Color(0xFF241C17)
private val NleSurfaceHighest = Color(0xFF30251E)
private val NlePrimary = Color(0xFFE5B47E)
private val NleOnPrimary = Color(0xFF2B1A0D)
private val NlePrimaryContainer = Color(0xFF5A3E29)
private val NleOnPrimaryContainer = Color(0xFFFFE2C2)
private val NleSecondary = Color(0xFF9BC7B8)
private val NleTertiary = Color(0xFFC7A6DD)
private const val NLE_FRAME_STEP_MS = 40L
private const val NLE_VIDEO_MIN_TRANSFORM_SIZE = 0.05f

private enum class NleFloatingPanel { SPEED, TRIM }

private enum class NleCanvasCard { DURATION, STYLE }

/** Full-screen, portrait-first NLE shared by video and animated GIF editing. */
@Composable
fun NleEditorScreen(
    state: MediaTrimEditorState,
    export: MediaTrimExportState,
    player: CompositionPlayer?,
    viewModel: MediaTrimViewModel,
    onDismiss: () -> Unit,
) {
    EditorSystemBars(darkBackground = true)
    val colorScheme = remember { nleColorScheme() }
    MaterialTheme(colorScheme = colorScheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = NleBackground) {
            NleEditorContent(
                state = state,
                export = export,
                player = player,
                viewModel = viewModel,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun NleEditorContent(
    state: MediaTrimEditorState,
    export: MediaTrimExportState,
    player: CompositionPlayer?,
    viewModel: MediaTrimViewModel,
    onDismiss: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var snappingEnabled by rememberSaveable { mutableStateOf(true) }
    val pixelsPerMs = state.timelineZoom
    var showExportPanel by remember { mutableStateOf(true) }
    var textTarget by remember { mutableStateOf<CanvasTextTarget?>(null) }
    var canvasCard by remember { mutableStateOf<NleCanvasCard?>(null) }
    var showSaveDialog by rememberSaveable { mutableStateOf(false) }
    var showExportOptions by rememberSaveable { mutableStateOf(false) }
    var timelineViewportWidthDp by remember { mutableStateOf(0f) }
    var floatingPanel by remember { mutableStateOf<NleFloatingPanel?>(null) }
    var renameTrackId by remember { mutableStateOf<String?>(null) }
    var deleteTrackId by remember { mutableStateOf<String?>(null) }
    val viewportWidthDp = timelineViewportWidthDp.takeIf { it > 0f } ?: 360f
    val zoomRange = nleZoomRange(
        viewportWidthDp = viewportWidthDp,
        durationMs = state.timelineDurationMs,
        density = LocalDensity.current.density,
    )
    val fitZoom = zoomRange.min
    val minZoom = zoomRange.min
    val maxZoom = zoomRange.max
    val timelineZoomRangeReady = timelineViewportWidthDp > 0f
    LaunchedEffect(minZoom, maxZoom, timelineViewportWidthDp) {
        if (timelineZoomRangeReady && pixelsPerMs !in minZoom..maxZoom) {
            viewModel.setTimelineZoom(pixelsPerMs.coerceIn(minZoom, maxZoom))
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importClips(uris)
    }
    val dismissEditor: () -> Unit = {
        // Best-effort cancel; back must always leave the editor even while publishing.
        if (export.running) viewModel.cancelExport()
        onDismiss()
    }

    LaunchedEffect(export.phase, export.outputUri, export.error) {
        if (export.phase != MediaTrimPhase.IDLE) showExportPanel = true
    }
    LaunchedEffect(state.editorMode, state.selectedCanvasItemId) {
        if (state.editorMode != NleEditorMode.CANVAS || state.selectedCanvasItemId == null) {
            canvasCard = null
        }
        if (state.editorMode == NleEditorMode.CANVAS) {
            floatingPanel = null
        }
    }
    LaunchedEffect(state.notice) {
        state.notice?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.clearNotice()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = NleBackground,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                snackbar = { snackbarData ->
                    Snackbar(
                        snackbarData = snackbarData,
                        containerColor = NleSurfaceHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                },
            )
        },
        contentWindowInsets = WindowInsets.systemBars
            .union(WindowInsets.displayCutout)
            .union(WindowInsets.waterfall),
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                state.loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(color = NlePrimary)
                        Text("正在准备工作台…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = dismissEditor) { Text("返回") }
                    }
                }
                state.error != null -> Box(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        NleMessageCard(
                            title = "无法打开媒体",
                            message = state.error.orEmpty(),
                            error = true,
                        )
                        TextButton(onClick = dismissEditor) { Text("返回") }
                    }
                }
                state.project == null -> Box(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        NleMessageCard(
                            title = "时间轴不可用",
                            message = "此项目没有可编辑的视频轨道。",
                            error = true,
                        )
                        TextButton(onClick = dismissEditor) { Text("返回") }
                    }
                }
                else -> NleWorkspace(
                    state = state,
                    export = export,
                    player = player,
                    viewModel = viewModel,
                    onBack = dismissEditor,
                    onUndo = viewModel::undoProject,
                    onRedo = viewModel::redoProject,
                    onExport = { showExportOptions = true },
                    onSave = {
                        if (state.projectFileName == null) {
                            showSaveDialog = true
                        } else {
                            viewModel.saveProject()
                        }
                    },
                    enabled = state.ready && !export.running && !state.importing,
                    snappingEnabled = snappingEnabled,
                    pixelsPerMs = pixelsPerMs,
                    zoomMin = minZoom,
                    zoomMax = maxZoom,
                    showExportPanel = showExportPanel,
                    onSnappingChange = { snappingEnabled = it },
                    onZoomChange = viewModel::setTimelineZoom,
                    onFitZoom = { viewModel.setTimelineZoom(fitZoom) },
                    onImport = {
                        importLauncher.launch(arrayOf("video/*", "audio/*"))
                    },
                    onDismissExportPanel = { showExportPanel = false },
                    onRequestTextTarget = { textTarget = it },
                    onRequestSpeedPanel = { floatingPanel = NleFloatingPanel.SPEED },
                    onRequestTrimPanel = { floatingPanel = NleFloatingPanel.TRIM },
                    onRequestRenameTrack = { renameTrackId = it },
                    onRequestDeleteTrack = { trackId ->
                        val track = state.project?.track(trackId)
                        val itemCount = track?.let { nleTrackItemCount(state, it) } ?: 0
                        if (track == null || itemCount == 0) {
                            viewModel.deleteTrack(trackId)
                        } else {
                            deleteTrackId = trackId
                        }
                    },
                    onTimelineViewportWidthChanged = { timelineViewportWidthDp = it.value },
                    onCanvasCardChange = { canvasCard = it },
                    initialCenterMs = viewModel.restoreTimelineCenterMs,
                    restoreCenter = viewModel.hasRestorableTimelineCenter,
                    zoomRangeReady = timelineZoomRangeReady,
                    onCenterChanged = viewModel::rememberTimelineCenter,
                )
            }
        }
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

    if (showSaveDialog) {
        NleSaveProjectDialog(
            initialName = state.projectName
                ?: state.source?.output?.name?.substringBeforeLast('.', "")?.ifBlank { "未命名项目" }
                ?: "未命名项目",
            enabled = state.ready && !state.projectSaving,
            onDismiss = { showSaveDialog = false },
            onConfirm = { name ->
                showSaveDialog = false
                viewModel.saveProject(name)
            },
        )
    }

    if (showExportOptions) {
        NleExportOptionsDialog(
            state = state,
            options = state.exportOptions,
            enabled = state.ready && !export.running && !state.importing,
            onDismiss = { showExportOptions = false },
            onConfirm = { options ->
                showExportOptions = false
                viewModel.updateExportOptions(options)
                viewModel.export()
            },
        )
    }

    canvasCard?.let { card ->
        val item = state.selectedCanvasItem
        if (state.editorMode == NleEditorMode.CANVAS && item != null) {
            val closeCard: () -> Unit = {
                viewModel.endCanvasEdit()
                canvasCard = null
            }
            Dialog(onDismissRequest = closeCard) {
                when (card) {
                    NleCanvasCard.DURATION -> MediaCanvasItemEditor(
                        state = state,
                        enabled = state.ready && !export.running && !state.importing,
                        onBeginEdit = viewModel::beginCanvasEdit,
                        onUpdateDraft = viewModel::updateCanvasItemDraft,
                        onEndEdit = viewModel::endCanvasEdit,
                        onDelete = viewModel::deleteCanvasItem,
                        onEditText = { editItem ->
                            viewModel.pausePreview()
                            textTarget = CanvasTextTarget(
                                existingItem = editItem,
                                position = null,
                                startMs = editItem.startMs,
                            )
                        },
                        title = "精确调整时长",
                        onClose = closeCard,
                        showTextAction = false,
                        showDeleteAction = false,
                    )
                    NleCanvasCard.STYLE -> MediaCanvasStyleCard(
                        item = item,
                        enabled = state.ready && !export.running && !state.importing,
                        onColorChange = { color ->
                            viewModel.endCanvasEdit()
                            viewModel.updateCanvasItem(item.copy(color = color))
                        },
                        onBeginEdit = viewModel::beginCanvasEdit,
                        onUpdateDraft = viewModel::updateCanvasItemDraft,
                        onEndEdit = viewModel::endCanvasEdit,
                        onClose = closeCard,
                    )
                }
            }
        }
    }

    floatingPanel?.let { panel ->
        when (panel) {
            NleFloatingPanel.SPEED -> NleSpeedPanel(
                state = state,
                enabled = state.ready && !export.running && !state.importing,
                onDismiss = { floatingPanel = null },
                onApply = { speed, pitch, reversed ->
                    val selectedClips = state.selectedClipGroups.flatten()
                    if (selectedClips.any { it.speed != speed }) {
                        viewModel.setSelectedClipsSpeed(speed)
                    }
                    if (
                        pitch != null &&
                        selectedClips.any { it.audioEnabled && it.pitch != pitch }
                    ) {
                        viewModel.setSelectedClipsPitch(pitch)
                    }
                    if (
                        state.source?.kind != MediaKind.GIF &&
                        selectedClips.isNotEmpty() &&
                        selectedClips.any { it.reversed != reversed }
                    ) {
                        viewModel.setSelectedClipsReversed(reversed)
                    }
                    floatingPanel = null
                },
            )
            NleFloatingPanel.TRIM -> NleTrimPanel(
                state = state,
                enabled = state.ready && !export.running && !state.importing,
                onDismiss = { floatingPanel = null },
                onApply = { startMs, endMs ->
                    if (state.source?.kind == MediaKind.GIF) {
                        viewModel.setSelectedClipSourceRange(startMs, endMs)
                    } else {
                        viewModel.setSelectedClipTimelineRange(startMs, endMs)
                    }
                    floatingPanel = null
                },
            )
        }
    }

    state.project?.track(renameTrackId.orEmpty())?.let { track ->
        NleRenameTrackDialog(
            track = track,
            onDismiss = { renameTrackId = null },
            onConfirm = { name ->
                viewModel.renameTrack(track.id, name)
                renameTrackId = null
            },
        )
    }

    state.project?.track(deleteTrackId.orEmpty())?.let { track ->
        NleDeleteTrackDialog(
            track = track,
            itemCount = nleTrackItemCount(state, track),
            onDismiss = { deleteTrackId = null },
            onConfirm = {
                viewModel.deleteTrack(track.id)
                deleteTrackId = null
            },
        )
    }
}

@Composable
private fun NleWorkspace(
    state: MediaTrimEditorState,
    export: MediaTrimExportState,
    player: CompositionPlayer?,
    viewModel: MediaTrimViewModel,
    onBack: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onExport: () -> Unit,
    onSave: () -> Unit,
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    zoomMin: Float,
    zoomMax: Float,
    showExportPanel: Boolean,
    onSnappingChange: (Boolean) -> Unit,
    onZoomChange: (Float) -> Unit,
    onFitZoom: () -> Unit,
    onImport: () -> Unit,
    onDismissExportPanel: () -> Unit,
    onRequestTextTarget: (CanvasTextTarget) -> Unit,
    onRequestSpeedPanel: () -> Unit,
    onRequestTrimPanel: () -> Unit,
    onRequestRenameTrack: (String) -> Unit,
    onRequestDeleteTrack: (String) -> Unit,
    onTimelineViewportWidthChanged: (Dp) -> Unit,
    onCanvasCardChange: (NleCanvasCard?) -> Unit,
    initialCenterMs: Long,
    restoreCenter: Boolean,
    zoomRangeReady: Boolean,
    onCenterChanged: (Long) -> Unit,
) {
    val context = LocalContext.current
    val mode = state.editorMode
    val exportVisible = showExportPanel && export.phase != MediaTrimPhase.IDLE

    NleResponsiveWorkspace(
        modifier = Modifier.fillMaxSize(),
        preview = { modifier ->
            NlePreview(
                state = state,
                player = player,
                enabled = enabled,
                editorMode = mode,
                modifier = modifier,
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
                viewModel = viewModel,
            )
        },
        actions = {
            NleActionStrip(
                state = state,
                export = export,
                onBack = onBack,
                onUndo = onUndo,
                onRedo = onRedo,
                onExport = onExport,
                onSave = onSave,
            )
        },
        transport = {
            NlePlaybackControls(state = state, enabled = enabled, viewModel = viewModel)
        },
        toolbar = { compact, maxHeight ->
            if (mode == NleEditorMode.CANVAS) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxHeight)
                        .clip(RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState()),
                ) {
                    MediaCanvasToolBar(
                        state = state,
                        enabled = enabled,
                        onToolChange = viewModel::setCanvasTool,
                        onColorChange = viewModel::setCanvasColor,
                        onStrokeWidthChange = viewModel::setCanvasStrokeWidth,
                        onShapeChange = viewModel::setCanvasShape,
                        onUndo = viewModel::undoCanvas,
                        onRedo = viewModel::redoCanvas,
                        compact = compact,
                    )
                }
            } else {
                NleTimelineToolbar(
                    state = state,
                    enabled = enabled,
                    snappingEnabled = snappingEnabled,
                    pixelsPerMs = pixelsPerMs,
                    zoomMin = zoomMin,
                    zoomMax = zoomMax,
                    onSnappingChange = onSnappingChange,
                    onZoomChange = onZoomChange,
                    onFitZoom = onFitZoom,
                    onImport = onImport,
                    onAddGifSegment = viewModel::addGifSegment,
                )
            }
        },
        timeline = { modifier, compact ->
            NleTimeline(
                state = state,
                enabled = enabled,
                snappingEnabled = snappingEnabled,
                pixelsPerMs = pixelsPerMs,
                actions = NleTimelineActions(
                    onSelectClip = viewModel::toggleClipSelection,
                    onSelectClipGroup = viewModel::selectClip,
                    onSelectTrack = viewModel::selectTrack,
                    onSelectCanvasTrack = viewModel::selectCanvasTrack,
                    onMoveClips = { ids, primary, delta, track ->
                        viewModel.moveClips(ids, primary, delta, track)
                    },
                    onTrimClipStart = viewModel::trimClipStart,
                    onTrimClipEnd = viewModel::trimClipEnd,
                    onSeek = viewModel::seekToTimelinePosition,
                    onSelectCanvasItem = viewModel::selectCanvasItem,
                    onToggleTrackMuted = { trackId ->
                        viewModel.toggleTrackMuted(trackId)
                    },
                    onToggleTrackHidden = { trackId ->
                        viewModel.toggleTrackHidden(trackId)
                    },
                    onClearClipSelection = viewModel::clearClipSelection,
                    onDuplicateSelected = viewModel::duplicateSelectedClip,
                    onUnlinkSelected = viewModel::unlinkSelectedClips,
                    onDeleteSelected = viewModel::deleteSelectedClip,
                    onRequestSpeedPanel = onRequestSpeedPanel,
                    onRequestTrimPanel = onRequestTrimPanel,
                    onAddVideoTrack = { viewModel.addTrack(NleTrackType.VIDEO) },
                    onAddAudioTrack = { viewModel.addTrack(NleTrackType.AUDIO) },
                    onAddCanvasTrack = { viewModel.addTrack(NleTrackType.CANVAS) },
                    onRequestRenameTrack = onRequestRenameTrack,
                    onRequestDeleteTrack = onRequestDeleteTrack,
                    onSplitSelected = viewModel::splitSelectedClip,
                    onMoveSelectedClipBy = viewModel::moveSelectedClipBy,
                    onExportSelectedClip = viewModel::exportSelectedClip,
                    onMoveCanvasItem = viewModel::moveCanvasItem,
                    onTrimCanvasItemStart = viewModel::trimCanvasItemStart,
                    onTrimCanvasItemEnd = viewModel::trimCanvasItemEnd,
                    onRequestCanvasDurationPanel = { itemId ->
                        viewModel.selectCanvasItem(itemId)
                        onCanvasCardChange(NleCanvasCard.DURATION)
                    },
                    onRequestCanvasStylePanel = { itemId ->
                        viewModel.selectCanvasItem(itemId)
                        onCanvasCardChange(NleCanvasCard.STYLE)
                    },
                    onRequestCanvasTextEdit = { itemId ->
                        state.canvasItems.firstOrNull { it.id == itemId }?.let { item ->
                            viewModel.pausePreview()
                            onRequestTextTarget(
                                CanvasTextTarget(
                                    existingItem = item,
                                    position = null,
                                    startMs = item.startMs,
                                ),
                            )
                        }
                    },
                    onDeleteCanvasItem = { itemId ->
                        viewModel.deleteCanvasItem(itemId)
                        onCanvasCardChange(null)
                    },
                ),
                zoomMin = zoomMin,
                zoomMax = zoomMax,
                onZoomChange = onZoomChange,
                onFitZoom = onFitZoom,
                restore = NleTimelineRestore(
                    centerMs = initialCenterMs,
                    restoreCenter = restoreCenter,
                    zoomRangeReady = zoomRangeReady,
                ),
                onCenterChanged = onCenterChanged,
                onScrubbingChanged = viewModel::onScrubbingChanged,
                onViewportWidthChanged = onTimelineViewportWidthChanged,
                compact = compact,
                modifier = modifier,
            )
        },
        inspector = null,
        exportPanel = if (exportVisible) {
            { compact ->
                NleExportPanel(
                    export = export,
                    onExport = viewModel::retryExport,
                    onCancel = viewModel::cancelExport,
                    onOpen = {
                        openNleResult(
                            context = context,
                            uriString = export.outputUri,
                            isGif = state.source?.kind == MediaKind.GIF,
                        )
                    },
                    onDismiss = onDismissExportPanel,
                    compact = compact,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun NleActionStrip(
    state: MediaTrimEditorState,
    export: MediaTrimExportState,
    onBack: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onExport: () -> Unit,
    onSave: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = NleSurfaceHigh,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            val availableWidth = maxWidth
            val showTitle = availableWidth >= 320.dp
            val showExportLabel = availableWidth >= 260.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                if (showTitle) {
                    val title = state.projectName?.takeIf { it.isNotBlank() }
                        ?: state.source?.output?.name?.ifBlank { "未命名项目" }.orEmpty()
                            .ifBlank {
                                if (state.source?.kind == MediaKind.GIF) "GIF 剪辑" else "多轨剪辑"
                            }
                    Text(
                        text = title + if (state.projectDirty) " *" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                IconButton(
                    onClick = onUndo,
                    enabled = state.canUndoProject && !export.running && !state.importing,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销项目编辑")
                }
                IconButton(
                    onClick = onRedo,
                    enabled = state.canRedoProject && !export.running && !state.importing,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做项目编辑")
                }
                IconButton(
                    onClick = onSave,
                    enabled = state.ready && !state.loading && !state.projectSaving &&
                        !export.running && !state.importing && state.project != null,
                    modifier = Modifier.testTag("nle-save-project"),
                ) {
                    if (state.projectSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = NlePrimary,
                        )
                    } else {
                        Icon(Icons.Default.Save, contentDescription = "保存项目")
                    }
                }
                Button(
                    onClick = onExport,
                    enabled = state.ready && !state.loading && !export.running && !state.importing &&
                        state.project?.clips?.isNotEmpty() == true,
                    contentPadding = PaddingValues(
                        horizontal = if (showExportLabel) 12.dp else 8.dp,
                        vertical = 0.dp,
                    ),
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    if (showExportLabel) {
                        Text(if (export.running) "导出中" else "导出")
                    } else {
                        Icon(
                            Icons.Default.FileUpload,
                            contentDescription = "导出",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared responsive frame for the NLE workbench.
 *
 * Portrait keeps the preview-first vertical stack. Landscape switches to two panes so the preview
 * and timeline never fight over the limited height: preview/transport on the left, tools, timeline
 * and the context inspector on the right. The inspector is height-capped and scrolls instead of
 * squeezing the timeline to zero.
 */
@Composable
internal fun NleResponsiveWorkspace(
    modifier: Modifier = Modifier,
    preview: @Composable (Modifier) -> Unit,
    actions: @Composable () -> Unit,
    transport: @Composable () -> Unit,
    toolbar: @Composable (compact: Boolean, maxHeight: Dp) -> Unit,
    timeline: @Composable (modifier: Modifier, compact: Boolean) -> Unit,
    inspector: (@Composable (compact: Boolean) -> Unit)? = null,
    exportPanel: (@Composable (compact: Boolean) -> Unit)? = null,
) {
    BoxWithConstraints(modifier.testTag("nle-workspace")) {
        val paneHeight = maxHeight
        val density = LocalDensity.current
        val landscape = maxWidth > maxHeight
        val shortPortrait = !landscape && maxHeight < 520.dp
        val compact = landscape || maxHeight < 640.dp
        val exportCompact = landscape || maxHeight < 720.dp
        var portraitPreviewFraction by rememberSaveable { mutableStateOf(0.30f) }
        var landscapePreviewFraction by rememberSaveable { mutableStateOf(0.44f) }
        fun portraitPreviewHeight(cap: Dp): Dp {
            val maximum = minOf(cap, maxHeight * 0.55f).coerceAtLeast(96.dp)
            return (maxHeight * portraitPreviewFraction).coerceIn(96.dp, maximum)
        }
        val portraitHeightPx = with(density) { maxHeight.toPx() }
        val landscapeWidthPx = with(density) { maxWidth.toPx() }
        // The export panel replaces the inspector while it is visible: the two never stack and
        // the preview keeps a stable size while export progress or results are shown.
        val contextContent = exportPanel ?: inspector
        val contextCompact = if (exportPanel != null) exportCompact else compact

        if (shortPortrait) {
            // Very short portrait screens cannot fit preview, timeline and inspector at once.
            // Let the whole workbench scroll instead of collapsing the timeline or inspector.
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("nle-workspace-short"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                preview(
                    Modifier.fillMaxWidth()
                        .height(portraitPreviewHeight(240.dp))
                        .testTag("nle-preview-pane"),
                )
                NlePreviewResizeHandle(
                    horizontal = true,
                    onDrag = { dragY ->
                        if (portraitHeightPx > 0f) {
                            portraitPreviewFraction = (
                                portraitPreviewFraction + dragY / portraitHeightPx
                                ).coerceIn(0.15f, 0.55f)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(16.dp),
                )
                actions()
                transport()
                toolbar(true, 64.dp)
                timeline(Modifier.fillMaxWidth().height(200.dp), true)
                if (contextContent != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("nle-context-pane"),
                    ) {
                        contextContent(contextCompact)
                    }
                }
            }
        } else if (landscape) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("nle-workspace-landscape"),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(landscapePreviewFraction).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    preview(Modifier.fillMaxWidth().weight(1f).testTag("nle-preview-pane"))
                    actions()
                    transport()
                }
                NlePreviewResizeHandle(
                    horizontal = false,
                    onDrag = { dragX ->
                        if (landscapeWidthPx > 0f) {
                            landscapePreviewFraction = (
                                landscapePreviewFraction + dragX / landscapeWidthPx
                                ).coerceIn(0.30f, 0.60f)
                        }
                    },
                    modifier = Modifier.fillMaxHeight().width(16.dp),
                )
                Column(
                    modifier = Modifier.weight(1f - landscapePreviewFraction).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    toolbar(true, 72.dp)
                    timeline(Modifier.fillMaxWidth().weight(1f), true)
                    if (contextContent != null) {
                        val contextMax = (paneHeight - 42.dp - 12.dp - 96.dp)
                            .coerceIn(0.dp, 150.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = contextMax)
                                .clip(RoundedCornerShape(12.dp))
                                .verticalScroll(rememberScrollState())
                                .testTag("nle-context-pane"),
                        ) {
                            contextContent(contextCompact)
                        }
                    }
                }
            }
        } else {
            val previewCap = if (maxHeight >= 1000.dp) 360.dp else 240.dp
            val previewHeight = portraitPreviewHeight(previewCap)
            val toolbarMax = if (compact) {
                64.dp
            } else {
                minOf(104.dp, maxHeight * 0.15f)
            }
            val contextMax = (maxHeight - previewHeight - 374.dp).coerceIn(0.dp, 190.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("nle-workspace-portrait"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                preview(Modifier.fillMaxWidth().height(previewHeight).testTag("nle-preview-pane"))
                NlePreviewResizeHandle(
                    horizontal = true,
                    onDrag = { dragY ->
                        if (portraitHeightPx > 0f) {
                            portraitPreviewFraction = (
                                portraitPreviewFraction + dragY / portraitHeightPx
                                ).coerceIn(0.15f, 0.55f)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(16.dp),
                )
                actions()
                transport()
                toolbar(compact, toolbarMax)
                timeline(Modifier.fillMaxWidth().weight(1f), compact)
                if (contextContent != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = contextMax)
                            .clip(RoundedCornerShape(12.dp))
                            .verticalScroll(rememberScrollState())
                            .testTag("nle-context-pane"),
                    ) {
                        contextContent(contextCompact)
                    }
                }
            }
        }
    }
}

@Composable
private fun NlePreviewResizeHandle(
    horizontal: Boolean,
    onDrag: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .semantics { contentDescription = "调整预览大小" }
            .testTag("nle-preview-resize")
            .pointerInput(horizontal) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(if (horizontal) dragAmount.y else dragAmount.x)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(if (horizontal) 36.dp else 4.dp)
                .height(if (horizontal) 4.dp else 36.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outline),
        )
    }
}

@Composable
private fun NlePreview(
    state: MediaTrimEditorState,
    player: CompositionPlayer?,
    enabled: Boolean,
    editorMode: NleEditorMode,
    modifier: Modifier = Modifier,
    onAddTextAt: (CanvasPoint) -> Unit,
    viewModel: MediaTrimViewModel,
) {
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF0B0908))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center,
    ) {
        // The preview content box mirrors the project frame so normalized video transforms line
        // up with what the composition renders and exports.
        val projectWidth = state.project?.width?.takeIf { it > 0 } ?: state.width
        val projectHeight = state.project?.height?.takeIf { it > 0 } ?: state.height
        val sourceRatio = if (projectWidth > 0 && projectHeight > 0) {
            projectWidth.toFloat() / projectHeight.toFloat()
        } else {
            16f / 9f
        }
        val contentWidth = if (maxWidth / maxHeight > sourceRatio) maxHeight * sourceRatio else maxWidth
        val contentHeight = if (maxWidth / maxHeight > sourceRatio) maxHeight else maxWidth / sourceRatio
        Box(
            modifier = Modifier
                .size(contentWidth, contentHeight)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
        ) {
            if (state.source?.kind == MediaKind.GIF) {
                GifTrimPreview(state = state)
            } else {
                NlePlayerSurface(
                    player = player,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            MediaCanvasDrawingLayer(
                state = state,
                enabled = enabled && editorMode == NleEditorMode.CANVAS,
                onAddItem = viewModel::addCanvasItem,
                onSelectItem = viewModel::selectCanvasItem,
                onDeleteItem = viewModel::deleteCanvasItem,
                onBeginEdit = viewModel::beginCanvasEdit,
                onUpdateDraft = viewModel::updateCanvasItemDraft,
                onEndEdit = viewModel::endCanvasEdit,
                onAddTextAt = onAddTextAt,
            )
            if (editorMode == NleEditorMode.EDIT && state.source?.kind != MediaKind.GIF) {
                NleVideoTransformOverlay(
                    state = state,
                    enabled = enabled,
                    onBeginEdit = viewModel::beginVideoTransformEdit,
                    onUpdateTransform = viewModel::updateSelectedVideoTransform,
                    onEndEdit = viewModel::endVideoTransformEdit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (!state.previewReady &&
                state.previewError == null &&
                state.source?.kind != MediaKind.GIF
            ) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(18.dp)
                        .testTag("nle-preview-loading"),
                    strokeWidth = 2.dp,
                    color = NlePrimary,
                )
            }
            if (state.width > 0 && state.height > 0) {
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                    color = Color.Black.copy(alpha = 0.55f),
                    contentColor = Color.White,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        "${state.width}×${state.height}",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            state.previewError?.let { message ->
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            message,
                            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = viewModel::retryPreview,
                            modifier = Modifier.testTag("nle-preview-retry"),
                        ) {
                            Text("重试", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Draws the selected video clip's resolved rectangle over the preview and lets the user move it
 * or resize it from the bottom-right handle. The pointer input lives on a stationary layer that
 * only consumes touches starting inside the rectangle or handle, so the rest of the preview (and
 * the canvas layer in CANVAS mode) keeps its normal gestures.
 */
@Composable
internal fun NleVideoTransformOverlay(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onBeginEdit: () -> Unit,
    onUpdateTransform: (NleTransform) -> Unit,
    onEndEdit: () -> Unit,
    modifier: Modifier = Modifier,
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
    val currentTransform by rememberUpdatedState(transform)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnBegin by rememberUpdatedState(onBeginEdit)
    val currentOnUpdate by rememberUpdatedState(onUpdateTransform)
    val currentOnEnd by rememberUpdatedState(onEndEdit)

    BoxWithConstraints(modifier = modifier) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val currentWidthPx by rememberUpdatedState(widthPx)
        val currentHeightPx by rememberUpdatedState(heightPx)
        if (widthPx <= 0f || heightPx <= 0f) return@BoxWithConstraints

        val handleSize = 30.dp
        val handleSizePx = with(density) { handleSize.toPx() }
        val rectLeftPx = transform.x * widthPx
        val rectTopPx = transform.y * heightPx
        val rectWidthPx = (transform.width * widthPx).coerceAtLeast(1f)
        val rectHeightPx = (transform.height * heightPx).coerceAtLeast(1f)
        val handleLeftPx = (rectLeftPx + rectWidthPx - handleSizePx / 2f)
            .coerceIn(0f, (widthPx - handleSizePx).coerceAtLeast(0f))
        val handleTopPx = (rectTopPx + rectHeightPx - handleSizePx / 2f)
            .coerceIn(0f, (heightPx - handleSizePx).coerceAtLeast(0f))

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        if (!currentEnabled) return@awaitEachGesture
                        val startTransform = currentTransform
                        val layerWidth = currentWidthPx
                        val layerHeight = currentHeightPx
                        if (layerWidth <= 0f || layerHeight <= 0f) {
                            return@awaitEachGesture
                        }
                        val rectLeft = startTransform.x * layerWidth
                        val rectTop = startTransform.y * layerHeight
                        val rectRight = rectLeft + startTransform.width * layerWidth
                        val rectBottom = rectTop + startTransform.height * layerHeight
                        val handle = with(density) { 30.dp.toPx() }
                        val handleLeft = (rectRight - handle / 2f)
                            .coerceIn(0f, (layerWidth - handle).coerceAtLeast(0f))
                        val handleTop = (rectBottom - handle / 2f)
                            .coerceIn(0f, (layerHeight - handle).coerceAtLeast(0f))
                        val touch = down.position
                        val onHandle = touch.x in handleLeft..(handleLeft + handle) &&
                            touch.y in handleTop..(handleTop + handle)
                        val insideRect = touch.x in rectLeft..rectRight &&
                            touch.y in rectTop..rectBottom
                        if (!onHandle && !insideRect) return@awaitEachGesture

                        down.consume()
                        currentOnBegin()
                        val startTouch = down.position
                        try {
                            drag(down.id) { change ->
                                val delta = change.position - startTouch
                                val next = if (onHandle) {
                                    val maxWidth = (1f - startTransform.x)
                                        .coerceAtLeast(NLE_VIDEO_MIN_TRANSFORM_SIZE)
                                    val maxHeight = (1f - startTransform.y)
                                        .coerceAtLeast(NLE_VIDEO_MIN_TRANSFORM_SIZE)
                                    NleTransform(
                                        x = startTransform.x,
                                        y = startTransform.y,
                                        width = (startTransform.width + delta.x / layerWidth)
                                            .coerceIn(
                                                NLE_VIDEO_MIN_TRANSFORM_SIZE,
                                                maxWidth,
                                            ),
                                        height = (startTransform.height + delta.y / layerHeight)
                                            .coerceIn(
                                                NLE_VIDEO_MIN_TRANSFORM_SIZE,
                                                maxHeight,
                                            ),
                                    ).clampedToFrame()
                                } else {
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
                            }
                        } finally {
                            currentOnEnd()
                        }
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(rectLeftPx.roundToInt(), rectTopPx.roundToInt()) }
                    .size(
                        with(density) { rectWidthPx.toDp() },
                        with(density) { rectHeightPx.toDp() },
                    )
                    .background(NlePrimary.copy(alpha = 0.06f), RoundedCornerShape(4.dp))
                    .border(2.dp, NlePrimary, RoundedCornerShape(4.dp))
                    .testTag("nle-video-transform-box")
                    .semantics {
                        contentDescription = "选中视频片段，拖动可移动，拖动右下角手柄可缩放"
                    },
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(handleLeftPx.roundToInt(), handleTopPx.roundToInt()) }
                    .size(handleSize)
                    // The handle can sit in the system back-gesture edge zone; keep drag-to-resize
                    // usable there without disabling back gestures for the rest of the preview.
                    .systemGestureExclusion()
                    .clip(CircleShape)
                    .background(NlePrimary)
                    .testTag("nle-video-transform-handle")
                    .semantics { contentDescription = "拖动调整视频片段大小" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.OpenInFull,
                    contentDescription = null,
                    tint = NleOnPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun NlePlaybackControls(
    state: MediaTrimEditorState,
    enabled: Boolean,
    viewModel: MediaTrimViewModel,
) {
    val selectedVideoClip = state.selectedVideoClip
    val selectedCanvasItem = state.selectedCanvasItem
    val canToggleKeyframe = when (state.editorMode) {
        // GIF clips do not carry video transforms or video keyframes through export.
        NleEditorMode.EDIT -> selectedVideoClip != null && state.source?.kind != MediaKind.GIF
        NleEditorMode.CANVAS -> state.resolvedSelectedCanvasItem != null
    }
    val hasKeyframeAtPlayhead = when (state.editorMode) {
        NleEditorMode.EDIT -> selectedVideoClip?.takeIf { state.source?.kind != MediaKind.GIF }?.let { clip ->
            val localMs = (state.playheadTimelineMs - clip.timelineStartMs).coerceAtLeast(0L)
            clip.videoKeyframeAt(localMs) != null
        } ?: false
        NleEditorMode.CANVAS -> selectedCanvasItem
            ?.takeIf { it.isActiveAt(state.playheadTimelineMs) }
            ?.canvasKeyframeAt(state.playheadTimelineMs) != null
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val timeWidth = if (maxWidth < 360.dp) 76.dp else 104.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.width(timeWidth)) {
            Text(
                formatTrimTime(state.playheadTimelineMs),
                style = MaterialTheme.typography.titleSmall,
                color = NlePrimary,
            )
            Text(
                "/ ${formatTrimTime(state.timelineDurationMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NleTransportButton(
            onClick = { viewModel.seekToTimelinePosition(state.playheadTimelineMs - NLE_FRAME_STEP_MS) },
            enabled = enabled,
            description = "上一个帧",
        ) {
            Icon(Icons.Default.SkipPrevious, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        FilledIconButton(
            onClick = viewModel::togglePreview,
            enabled = enabled,
            modifier = Modifier.size(44.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = NlePrimary,
                contentColor = NleOnPrimary,
            ),
        ) {
            Icon(
                if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (state.playing) "暂停" else "播放",
                modifier = Modifier.size(22.dp),
            )
        }
        NleTransportButton(
            onClick = { viewModel.seekToTimelinePosition(state.playheadTimelineMs + NLE_FRAME_STEP_MS) },
            enabled = enabled,
            description = "下一个帧",
        ) {
            Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        NleTransportButton(
            onClick = viewModel::previewFromStart,
            enabled = enabled,
            description = "从头播放",
        ) {
            Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        NleTransportButton(
            onClick = viewModel::splitSelectedClip,
            enabled = enabled && state.canSplitSelected,
            description = "在播放头分割",
        ) {
            Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        NleKeyframeToggleButton(
            enabled = enabled && canToggleKeyframe,
            hasKeyframe = hasKeyframeAtPlayhead,
            onClick = viewModel::toggleSelectedKeyframe,
        )
    }
}
}

@Composable
internal fun NleKeyframeToggleButton(
    enabled: Boolean,
    hasKeyframe: Boolean,
    onClick: () -> Unit,
) {
    NleTransportButton(
        onClick = onClick,
        enabled = enabled,
        description = "在播放头添加或删除关键点",
        modifier = Modifier.testTag("nle-keyframe-toggle"),
    ) {
        Icon(
            Icons.Default.Diamond,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (hasKeyframe) {
                NlePrimary.copy(alpha = LocalContentColor.current.alpha)
            } else {
                LocalContentColor.current
            },
        )
    }
}

@Composable
private fun NleTransportButton(
    onClick: () -> Unit,
    enabled: Boolean,
    description: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(40.dp).semantics { contentDescription = description },
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun NleTimelineToolbar(
    state: MediaTrimEditorState,
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    zoomMin: Float,
    zoomMax: Float,
    onSnappingChange: (Boolean) -> Unit,
    onZoomChange: (Float) -> Unit,
    onFitZoom: () -> Unit,
    onImport: () -> Unit,
    onAddGifSegment: () -> Unit,
) {
    val isGif = state.source?.kind == MediaKind.GIF
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isGif) {
            IconButton(
                onClick = onAddGifSegment,
                enabled = enabled,
                modifier = Modifier.size(42.dp).testTag("nle-add-gif-segment"),
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = "添加选段",
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            IconButton(
                onClick = onImport,
                enabled = enabled && !state.importing,
                modifier = Modifier.size(42.dp).testTag("nle-import-button"),
            ) {
                if (state.importing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = NlePrimary,
                    )
                } else {
                    Icon(
                        Icons.Default.FileUpload,
                        contentDescription = "导入片段",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        IconButton(
            onClick = { onSnappingChange(!snappingEnabled) },
            enabled = enabled,
            modifier = Modifier.size(42.dp),
            colors = androidx.compose.material3.IconButtonDefaults.iconButtonColors(
                contentColor = if (snappingEnabled) NlePrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(
                if (snappingEnabled) Icons.Default.GridOn else Icons.Default.GridOff,
                contentDescription = if (snappingEnabled) "关闭吸附" else "开启吸附",
                modifier = Modifier.size(20.dp),
            )
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(24.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        Icon(
            Icons.Default.ZoomIn,
            contentDescription = null,
            modifier = Modifier.padding(start = 6.dp).size(18.dp),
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
            modifier = Modifier.width(92.dp),
        )
        IconButton(
            onClick = onFitZoom,
            enabled = enabled,
            modifier = Modifier.size(38.dp).testTag("nle-fit-timeline"),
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
            modifier = Modifier.width(30.dp),
        )
    }
}

@Composable
internal fun NleSpeedPanel(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onApply: (speed: Float, pitch: Float?, reversed: Boolean) -> Unit,
) {
    val selectionKey = state.selectedClipIds
    val selectedClips = state.selectedClipGroups.flatten()
    val isGif = state.source?.kind == MediaKind.GIF
    val showPitch = selectedClips.any { it.audioEnabled }
    val initialSpeed = selectedClips.firstOrNull()?.speed ?: 1f
    val initialPitch = selectedClips.firstOrNull { it.audioEnabled }?.pitch ?: 1f
    val initialReversed = selectedClips.isNotEmpty() && selectedClips.all { it.reversed }
    var speed by remember(selectionKey) { mutableStateOf(initialSpeed) }
    var speedText by remember(selectionKey) {
        mutableStateOf(formatNleDecimalInput(initialSpeed))
    }
    var speedError by remember(selectionKey) { mutableStateOf<String?>(null) }
    var pitch by remember(selectionKey) { mutableStateOf(initialPitch) }
    var pitchText by remember(selectionKey) {
        mutableStateOf(formatNleDecimalInput(initialPitch))
    }
    var pitchError by remember(selectionKey) { mutableStateOf<String?>(null) }
    var reversed by remember(selectionKey) { mutableStateOf(initialReversed) }

    Popup(
        alignment = Alignment.Center,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            // The panel can grow with the pitch section and the soft keyboard; keep it scrollable
            // on compact screens instead of letting the apply row fall off the window.
            val panelMaxHeight = maxHeight.coerceAtMost(560.dp)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = panelMaxHeight)
                    .testTag("nle-speed-panel"),
                shape = RoundedCornerShape(18.dp),
                color = NleSurfaceHighest,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "变速 · 已选 ${state.selectedClipIds.size} 项",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("速度", style = MaterialTheme.typography.labelLarge)
                        Text(
                            formatNleSpeed(speed),
                            style = MaterialTheme.typography.titleSmall,
                            color = NlePrimary,
                        )
                    }
                    OutlinedTextField(
                        value = speedText,
                        onValueChange = { text ->
                            speedText = text
                            speedError = null
                            parseNleDecimal(text)
                                ?.takeIf { it in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED }
                                ?.let { speed = it }
                        },
                        label = { Text("手动输入速度") },
                        singleLine = true,
                        enabled = enabled,
                        isError = speedError != null,
                        supportingText = if (speedError == null) {
                            null
                        } else {
                            { Text(speedError.orEmpty(), color = MaterialTheme.colorScheme.error) }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().testTag("nle-speed-field"),
                    )
                    Slider(
                        value = speed,
                        onValueChange = { value ->
                            val rounded = (value * 100f).roundToInt() / 100f
                            speed = rounded
                            speedText = formatNleDecimalInput(rounded)
                            speedError = null
                        },
                        valueRange = NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth().testTag("nle-speed-slider"),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(0.5f, 1f, 1.5f, 2f).forEach { preset ->
                            TextButton(
                                onClick = {
                                    speed = preset
                                    speedText = formatNleDecimalInput(preset)
                                    speedError = null
                                },
                                enabled = enabled,
                            ) {
                                Text(formatNleSpeed(preset))
                            }
                        }
                    }
                    if (!isGif) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("方向", style = MaterialTheme.typography.labelLarge)
                            FilterChip(
                                selected = reversed,
                                onClick = { reversed = !reversed },
                                enabled = enabled,
                                label = { Text("倒放") },
                                modifier = Modifier.testTag("nle-speed-reverse"),
                            )
                        }
                    }
                    if (showPitch) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("音调", style = MaterialTheme.typography.labelLarge)
                            Text(
                                formatNleSpeed(pitch),
                                style = MaterialTheme.typography.titleSmall,
                                color = NlePrimary,
                            )
                        }
                        OutlinedTextField(
                            value = pitchText,
                            onValueChange = { text ->
                                pitchText = text
                                pitchError = null
                                parseNleDecimal(text)
                                    ?.takeIf { it in NLE_MIN_AUDIO_PITCH..NLE_MAX_AUDIO_PITCH }
                                    ?.let { pitch = it }
                            },
                            label = { Text("音调倍率") },
                            singleLine = true,
                            enabled = enabled,
                            isError = pitchError != null,
                            supportingText = if (pitchError == null) {
                                null
                            } else {
                                {
                                    Text(
                                        pitchError.orEmpty(),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("nle-pitch-field"),
                        )
                        Slider(
                            value = pitch,
                            onValueChange = { value ->
                                val rounded = (value * 100f).roundToInt() / 100f
                                pitch = rounded
                                pitchText = formatNleDecimalInput(rounded)
                                pitchError = null
                            },
                            valueRange = NLE_MIN_AUDIO_PITCH..NLE_MAX_AUDIO_PITCH,
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth().testTag("nle-pitch-slider"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                        Button(
                            onClick = {
                                val parsedSpeed = parseNleDecimal(speedText)
                                val speedValid = parsedSpeed != null &&
                                    parsedSpeed in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED
                                val parsedPitch = if (showPitch) {
                                    parseNleDecimal(pitchText)
                                } else {
                                    null
                                }
                                val pitchValid = !showPitch || (
                                    parsedPitch != null &&
                                        parsedPitch in NLE_MIN_AUDIO_PITCH..NLE_MAX_AUDIO_PITCH
                                    )
                                speedError = if (speedValid) null else "速度范围仅支持 0.25× – 4×"
                                pitchError = if (pitchValid) null else "音调范围仅支持 0.5× – 2×"
                                if (speedValid && pitchValid && parsedSpeed != null) {
                                    onApply(parsedSpeed, parsedPitch, reversed)
                                }
                            },
                            enabled = enabled && state.selectedClipIds.isNotEmpty(),
                            modifier = Modifier.testTag("nle-speed-apply"),
                        ) {
                            Text("应用")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NleTrimPanel(
    state: MediaTrimEditorState,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onApply: (Long, Long) -> Unit,
) {
    val clip = state.selectedClipGroups.singleOrNull()?.firstOrNull()
    if (clip == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val sourceMode = state.source?.kind == MediaKind.GIF
    val startValue = if (sourceMode) clip.sourceStartMs else clip.timelineStartMs
    val endValue = if (sourceMode) clip.sourceEndMs else clip.timelineEndMs
    val minimumDurationMs = if (sourceMode) {
        ceil(NLE_MIN_CLIP_DURATION_MS * clip.speed.toDouble()).toLong()
    } else {
        NLE_MIN_CLIP_DURATION_MS
    }
    var startText by remember(clip.id, startValue) {
        mutableStateOf(formatNleSeconds(startValue))
    }
    var endText by remember(clip.id, endValue) {
        mutableStateOf(formatNleSeconds(endValue))
    }
    var error by remember(clip.id) { mutableStateOf<String?>(null) }
    Popup(
        alignment = Alignment.Center,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("nle-trim-panel"),
                shape = RoundedCornerShape(18.dp),
                color = NleSurfaceHighest,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("精确裁剪", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (sourceMode) "源媒体起点 / 终点（秒）" else "时间轴起点 / 终点（秒）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = startText,
                        onValueChange = {
                            startText = it
                            error = null
                        },
                        label = { Text(if (sourceMode) "源起点" else "起点") },
                        singleLine = true,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = endText,
                        onValueChange = {
                            endText = it
                            error = null
                        },
                        label = { Text(if (sourceMode) "源终点" else "终点") },
                        singleLine = true,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                        Button(
                            onClick = {
                                val startMs = parseNleSeconds(startText)
                                val endMs = parseNleSeconds(endText)
                                when {
                                    startMs == null || endMs == null ->
                                        error = "请输入有效的时间（秒）"
                                    endMs - startMs < minimumDurationMs ->
                                        error = "区间至少需要 $minimumDurationMs ms"
                                    else -> onApply(startMs, endMs)
                                }
                            },
                            enabled = enabled,
                        ) {
                            Text("应用")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NleRenameTrackDialog(
    track: NleTrack,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(track.id) { mutableStateOf(track.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名轨道") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("轨道名称") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun NleDeleteTrackDialog(
    track: NleTrack,
    itemCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val isCanvasTrack = track.type == NleTrackType.CANVAS
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除轨道") },
        text = {
            Text(
                if (isCanvasTrack) {
                    "删除「${track.name}」及其中 $itemCount 个画布元素？"
                } else {
                    "删除「${track.name}」及其中 $itemCount 个片段？" +
                        "其他轨道上与之链接的片段会保留并取消链接。"
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("删除")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** Canvas tracks own canvas layers; video and audio tracks own clips. */
private fun nleTrackItemCount(state: MediaTrimEditorState, track: NleTrack): Int =
    if (track.type == NleTrackType.CANVAS) {
        state.canvasItems.count { it.trackId == track.id }
    } else {
        state.project?.clips?.count { it.trackId == track.id } ?: 0
    }

private fun formatNleSeconds(ms: Long): String =
    String.format(Locale.US, "%.2f", ms / 1000.0)

private fun parseNleSeconds(text: String): Long? =
    text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (it * 1000.0).roundToLong() }

@Composable
private fun NleExportPanel(
    export: MediaTrimExportState,
    onExport: () -> Unit,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val title = when {
        export.running -> "正在导出"
        export.phase == MediaTrimPhase.COMPLETED -> "导出完成"
        export.phase == MediaTrimPhase.ERROR -> "导出失败"
        else -> "导出已取消"
    }
    Surface(
        modifier = modifier.fillMaxWidth().padding(
            horizontal = if (compact) 0.dp else 14.dp,
            vertical = if (compact) 0.dp else 12.dp,
        ),
        shape = RoundedCornerShape(if (compact) 12.dp else 18.dp),
        color = NleSurfaceHighest,
        tonalElevation = if (compact) 0.dp else 6.dp,
        shadowElevation = if (compact) 0.dp else 10.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        if (compact) {
            CompactNleExportPanel(
                export = export,
                title = title,
                onExport = onExport,
                onCancel = onCancel,
                onOpen = onOpen,
                onDismiss = onDismiss,
            )
            return@Surface
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!export.running) {
                        Text(
                            export.outputName ?: export.status,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!export.running) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "收起导出面板")
                    }
                }
            }
            when {
                export.running -> {
                    Text(export.status, style = MaterialTheme.typography.bodySmall)
                    val progress = export.progress
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = NlePrimary,
                            trackColor = NleSurface,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = NlePrimary,
                            trackColor = NleSurface,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (export.phase == MediaTrimPhase.PUBLISHING) "正在保存到媒体库…"
                            else "可继续返回，取消会停止本次导出",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = onCancel,
                        ) {
                            Text("取消导出")
                        }
                    }
                }
                export.phase == MediaTrimPhase.COMPLETED -> {
                    Text(
                        export.outputName ?: "已保存到媒体库",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpen, enabled = export.outputUri != null) {
                            Text("打开结果")
                        }
                        TextButton(onClick = onDismiss) { Text("完成") }
                    }
                }
                export.phase == MediaTrimPhase.ERROR -> {
                    Text(
                        export.error ?: export.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onExport) { Text("重试导出") }
                        TextButton(onClick = onDismiss) { Text("关闭") }
                    }
                }
                else -> {
                    Text(export.status, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onExport) { Text("重新导出") }
                        TextButton(onClick = onDismiss) { Text("关闭") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactNleExportPanel(
    export: MediaTrimExportState,
    title: String,
    onExport: () -> Unit,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detail = when {
                    export.running -> export.status
                    export.phase == MediaTrimPhase.COMPLETED -> export.outputName ?: export.status
                    export.phase == MediaTrimPhase.ERROR -> export.error ?: export.status
                    else -> export.status
                }
                if (detail.isNotBlank()) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (export.phase == MediaTrimPhase.ERROR && !export.running) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when {
                export.running -> TextButton(onClick = onCancel) { Text("取消导出") }
                export.phase == MediaTrimPhase.COMPLETED -> Button(
                    onClick = onOpen,
                    enabled = export.outputUri != null,
                ) {
                    Text("打开结果")
                }
                export.phase == MediaTrimPhase.ERROR -> Button(onClick = onExport) { Text("重试") }
                else -> Button(onClick = onExport) { Text("重新导出") }
            }
            if (!export.running) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "收起导出面板",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (export.running) {
            val progress = export.progress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = NlePrimary,
                    trackColor = NleSurface,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = NlePrimary,
                    trackColor = NleSurface,
                )
            }
        }
    }
}

@Composable
private fun NleSaveProjectDialog(
    initialName: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val trimmed = name.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保存项目") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "项目会保存到保存文件夹的 Projects 目录中，之后可在媒体库的“剪辑项目”中打开。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 60) name = it },
                    label = { Text("项目名称") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().testTag("nle-project-name-field"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(trimmed) },
                enabled = enabled && trimmed.isNotBlank(),
                modifier = Modifier.testTag("nle-save-project-confirm"),
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun NleExportOptionsDialog(
    state: MediaTrimEditorState,
    options: NleExportOptions,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (NleExportOptions) -> Unit,
) {
    val isGif = state.source?.kind == MediaKind.GIF
    val projectWidth = state.project?.width?.takeIf { it > 0 } ?: state.width.takeIf { it > 0 } ?: 1280
    val projectHeight = state.project?.height?.takeIf { it > 0 } ?: state.height.takeIf { it > 0 } ?: 720
    var widthText by remember(options, isGif, projectWidth) {
        mutableStateOf(
            if (isGif) {
                options.gifMaxWidth.toString()
            } else {
                (options.width.takeIf { it > 0 } ?: projectWidth).toString()
            },
        )
    }
    var heightText by remember(options, isGif, projectHeight) {
        mutableStateOf(
            if (isGif) {
                options.gifMaxHeight.toString()
            } else {
                (options.height.takeIf { it > 0 } ?: projectHeight).toString()
            },
        )
    }
    var frameRateText by remember(options) { mutableStateOf(options.frameRate.toString()) }
    var videoBitrateText by remember(options) {
        mutableStateOf(options.videoBitrateKbps.toString())
    }
    var audioBitrateText by remember(options) {
        mutableStateOf(options.audioBitrateKbps.toString())
    }
    var gifColorsText by remember(options) { mutableStateOf(options.gifColors.toString()) }
    var gifLoopMode by remember(options) { mutableStateOf(options.gifLoopMode) }
    var gifLoopCountText by remember(options) { mutableStateOf(options.gifLoopCount.toString()) }
    var codec by remember(options) { mutableStateOf(options.videoCodec) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("nle-export-options-dialog"),
        title = { Text("导出设置") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isGif) {
                    Text("GIF 导出参数", style = MaterialTheme.typography.labelLarge, color = NlePrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = widthText,
                            onValueChange = { widthText = it.filter(Char::isDigit).take(5) },
                            label = { Text("最大宽度 (0=原尺寸)") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("nle-export-gif-width"),
                        )
                        OutlinedTextField(
                            value = heightText,
                            onValueChange = { heightText = it.filter(Char::isDigit).take(5) },
                            label = { Text("最大高度 (0=原尺寸)") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("nle-export-gif-height"),
                        )
                    }
                    OutlinedTextField(
                        value = gifColorsText,
                        onValueChange = { gifColorsText = it.filter(Char::isDigit).take(3) },
                        label = { Text("颜色数 (2–256)") },
                        singleLine = true,
                        enabled = enabled,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("nle-export-gif-colors"),
                    )
                    Text("循环方式", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        NleExportChoiceChip(
                            label = "无限循环",
                            selected = gifLoopMode == NleGifLoopMode.INFINITE,
                            enabled = enabled,
                            onClick = { gifLoopMode = NleGifLoopMode.INFINITE },
                        )
                        NleExportChoiceChip(
                            label = "播放一次",
                            selected = gifLoopMode == NleGifLoopMode.ONCE,
                            enabled = enabled,
                            onClick = { gifLoopMode = NleGifLoopMode.ONCE },
                        )
                        NleExportChoiceChip(
                            label = "自定义次数",
                            selected = gifLoopMode == NleGifLoopMode.CUSTOM,
                            enabled = enabled,
                            onClick = { gifLoopMode = NleGifLoopMode.CUSTOM },
                        )
                    }
                    if (gifLoopMode == NleGifLoopMode.CUSTOM) {
                        OutlinedTextField(
                            value = gifLoopCountText,
                            onValueChange = { gifLoopCountText = it.filter(Char::isDigit).take(3) },
                            label = { Text("循环次数 (1–100)") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth().testTag("nle-export-gif-loop-count"),
                        )
                    }
                } else {
                    Text("视频导出参数", style = MaterialTheme.typography.labelLarge, color = NlePrimary)
                    Text("分辨率", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "项目尺寸" to (projectWidth to projectHeight),
                            "1080p" to (1920 to 1080),
                            "720p" to (1280 to 720),
                            "480p" to (854 to 480),
                        ).forEach { (label, size) ->
                            NleExportChoiceChip(
                                label = label,
                                selected = widthText == size.first.toString() &&
                                    heightText == size.second.toString(),
                                enabled = enabled,
                                onClick = {
                                    widthText = size.first.toString()
                                    heightText = size.second.toString()
                                },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = widthText,
                            onValueChange = { widthText = it.filter(Char::isDigit).take(5) },
                            label = { Text("宽度") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("nle-export-width"),
                        )
                        OutlinedTextField(
                            value = heightText,
                            onValueChange = { heightText = it.filter(Char::isDigit).take(5) },
                            label = { Text("高度") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("nle-export-height"),
                        )
                    }
                    Text("帧率", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(0 to "自动", 24 to "24", 30 to "30", 60 to "60").forEach { (fps, label) ->
                            NleExportChoiceChip(
                                label = label,
                                selected = frameRateText == fps.toString(),
                                enabled = enabled,
                                onClick = { frameRateText = fps.toString() },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = frameRateText,
                            onValueChange = { frameRateText = it.filter(Char::isDigit).take(3) },
                            label = { Text("帧率 (0=自动)") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("nle-export-fps"),
                        )
                        OutlinedTextField(
                            value = audioBitrateText,
                            onValueChange = { audioBitrateText = it.filter(Char::isDigit).take(4) },
                            label = { Text("音频码率 kbps") },
                            singleLine = true,
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("nle-export-audio-bitrate"),
                        )
                    }
                    Text("视频编码", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NleExportChoiceChip(
                            label = "H.264",
                            selected = codec == NleVideoCodec.H264,
                            enabled = enabled,
                            onClick = { codec = NleVideoCodec.H264 },
                        )
                        NleExportChoiceChip(
                            label = "H.265 / HEVC",
                            selected = codec == NleVideoCodec.HEVC,
                            enabled = enabled,
                            onClick = { codec = NleVideoCodec.HEVC },
                        )
                    }
                    OutlinedTextField(
                        value = videoBitrateText,
                        onValueChange = { videoBitrateText = it.filter(Char::isDigit).take(6) },
                        label = { Text("视频码率 kbps (0=自动)") },
                        singleLine = true,
                        enabled = enabled,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("nle-export-video-bitrate"),
                    )
                    Text(
                        "输出为 MP4；H.265 需要设备编码器支持。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                error?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val width = widthText.toIntOrNull()
                    val height = heightText.toIntOrNull()
                    if (width == null || height == null) {
                        error = "请输入有效的尺寸"
                        return@Button
                    }
                    if (isGif) {
                        val colors = gifColorsText.toIntOrNull()
                        val loopCount = gifLoopCountText.toIntOrNull()
                        if (width !in 0..4096 || height !in 0..4096 || (width in 1..31) || (height in 1..31)) {
                            error = "GIF 最大宽高应为 0（原尺寸）或 32–4096"
                            return@Button
                        }
                        if (colors == null || colors !in 2..256) {
                            error = "颜色数应在 2–256 之间"
                            return@Button
                        }
                        if (gifLoopMode == NleGifLoopMode.CUSTOM &&
                            (loopCount == null || loopCount !in 1..100)
                        ) {
                            error = "循环次数应在 1–100 之间"
                            return@Button
                        }
                        onConfirm(
                            options.copy(
                                gifMaxWidth = width,
                                gifMaxHeight = height,
                                gifColors = colors,
                                gifLoopMode = gifLoopMode,
                                gifLoopCount = loopCount ?: options.gifLoopCount,
                            ).normalized(projectWidth, projectHeight),
                        )
                    } else {
                        val fps = frameRateText.toIntOrNull()
                        val videoBitrate = videoBitrateText.toIntOrNull()
                        val audioBitrate = audioBitrateText.toIntOrNull()
                        if (width !in 16..7680 || height !in 16..7680) {
                            error = "分辨率应在 16–7680 之间"
                            return@Button
                        }
                        if (fps == null || (fps != 0 && fps !in 12..120)) {
                            error = "帧率应为 0（自动）或 12–120"
                            return@Button
                        }
                        if (videoBitrate == null ||
                            (videoBitrate != 0 && videoBitrate !in 500..100_000)
                        ) {
                            error = "视频码率应为 0（自动）或 500–100000 kbps"
                            return@Button
                        }
                        if (audioBitrate == null || audioBitrate !in 64..512) {
                            error = "音频码率应在 64–512 kbps 之间"
                            return@Button
                        }
                        onConfirm(
                            options.copy(
                                width = width,
                                height = height,
                                frameRate = fps,
                                videoCodec = codec,
                                videoBitrateKbps = videoBitrate,
                                audioBitrateKbps = audioBitrate,
                            ).normalized(projectWidth, projectHeight),
                        )
                    }
                },
                enabled = enabled,
                modifier = Modifier.testTag("nle-export-confirm"),
            ) {
                Text("开始导出")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun NleExportChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
    )
}

@Composable
private fun NleMessageCard(title: String, message: String, error: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (error) MaterialTheme.colorScheme.errorContainer else NleSurfaceHigh,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun nleColorScheme(): ColorScheme = darkColorScheme(
    primary = NlePrimary,
    onPrimary = NleOnPrimary,
    primaryContainer = NlePrimaryContainer,
    onPrimaryContainer = NleOnPrimaryContainer,
    secondary = NleSecondary,
    onSecondary = Color(0xFF102C26),
    secondaryContainer = Color(0xFF23483F),
    onSecondaryContainer = Color(0xFFC8F3E6),
    tertiary = NleTertiary,
    onTertiary = Color(0xFF33213D),
    tertiaryContainer = Color(0xFF4B3858),
    onTertiaryContainer = Color(0xFFEEDBFF),
    background = NleBackground,
    onBackground = Color(0xFFF2E6DA),
    surface = NleSurface,
    onSurface = Color(0xFFF2E6DA),
    surfaceVariant = NleSurfaceHigh,
    onSurfaceVariant = Color(0xFFC8B6A7),
    surfaceContainerHigh = NleSurfaceHigh,
    surfaceContainerHighest = NleSurfaceHighest,
    outline = Color(0xFF9A8574),
    outlineVariant = Color(0xFF493A30),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private fun openNleResult(context: Context, uriString: String?, isGif: Boolean) {
    val uri = uriString?.let(Uri::parse) ?: return
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, if (isGif) "image/gif" else "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
        )
    }.onFailure {
        Toast.makeText(context, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show()
    }
}

private fun formatNleSpeed(speed: Float): String {
    val hundredths = (speed * 100).roundToInt()
    return if (hundredths % 100 == 0) {
        "${hundredths / 100}×"
    } else if (hundredths % 10 == 0) {
        String.format(Locale.US, "%.1f×", speed)
    } else {
        String.format(Locale.US, "%.2f×", speed)
    }
}

/** Formats a multiplier for a text field while keeping at least one decimal digit (e.g. "1.0"). */
private fun formatNleDecimalInput(value: Float): String {
    val hundredths = (value * 100f).roundToInt()
    return if (hundredths % 10 == 0) {
        String.format(Locale.US, "%.1f", value)
    } else {
        String.format(Locale.US, "%.2f", value)
    }
}

private fun parseNleDecimal(text: String): Float? =
    text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }
