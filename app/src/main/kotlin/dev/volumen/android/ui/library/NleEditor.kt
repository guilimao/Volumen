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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.waterfall
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.Locale
import kotlin.math.roundToInt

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

/** Full-screen, portrait-first video NLE. GIF editing intentionally stays on the legacy screen. */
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
    var pixelsPerMs by rememberSaveable { mutableStateOf(0.055f) }
    var showExportPanel by remember { mutableStateOf(true) }
    var textTarget by remember { mutableStateOf<CanvasTextTarget?>(null) }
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
                    onExport = viewModel::export,
                    enabled = state.ready && !export.running && !state.importing,
                    snappingEnabled = snappingEnabled,
                    pixelsPerMs = pixelsPerMs,
                    showExportPanel = showExportPanel,
                    onSnappingChange = { snappingEnabled = it },
                    onZoomChange = { pixelsPerMs = it },
                    onImport = {
                        importLauncher.launch(arrayOf("video/*", "audio/*"))
                    },
                    onDismissExportPanel = { showExportPanel = false },
                    onRequestTextTarget = { textTarget = it },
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
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    showExportPanel: Boolean,
    onSnappingChange: (Boolean) -> Unit,
    onZoomChange: (Float) -> Unit,
    onImport: () -> Unit,
    onDismissExportPanel: () -> Unit,
    onRequestTextTarget: (CanvasTextTarget) -> Unit,
) {
    val context = LocalContext.current
    val mode = state.editorMode
    val hasInspector = when {
        mode == NleEditorMode.CANVAS -> state.selectedCanvasItem != null
        else -> state.selectedClip != null
    }
    val exportVisible = showExportPanel && export.phase != MediaTrimPhase.IDLE

    NleResponsiveWorkspace(
        modifier = Modifier.fillMaxSize(),
        preview = { modifier ->
            NlePreview(
                state = state,
                player = player,
                enabled = enabled && mode == NleEditorMode.CANVAS,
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
            )
        },
        transport = {
            NlePlaybackControls(state = state, enabled = enabled, viewModel = viewModel)
        },
        modeTabs = {
            NleModeTabs(mode = mode, enabled = enabled, onModeChange = viewModel::setEditorMode)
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
                    onSnappingChange = onSnappingChange,
                    onZoomChange = onZoomChange,
                    onImport = onImport,
                    onAddVideoTrack = { viewModel.addTrack(NleTrackType.VIDEO) },
                    onAddAudioTrack = { viewModel.addTrack(NleTrackType.AUDIO) },
                )
            }
        },
        timeline = { modifier, compact ->
            NleTimeline(
                state = state,
                enabled = enabled,
                snappingEnabled = snappingEnabled,
                pixelsPerMs = pixelsPerMs,
                onSelectClip = viewModel::selectClip,
                onSelectTrack = viewModel::selectTrack,
                onMoveClip = viewModel::moveClip,
                onTrimClipStart = viewModel::trimClipStart,
                onTrimClipEnd = viewModel::trimClipEnd,
                onSeek = viewModel::seekToTimelinePosition,
                onSelectCanvasItem = { itemId ->
                    viewModel.selectCanvasItem(itemId)
                    state.canvasItems.firstOrNull { it.id == itemId }?.let { item ->
                        viewModel.seekToTimelinePosition(item.startMs)
                    }
                },
                onToggleTrackMuted = { trackId ->
                    viewModel.selectTrack(trackId)
                    viewModel.toggleSelectedTrackMuted()
                },
                onToggleTrackHidden = { trackId ->
                    viewModel.selectTrack(trackId)
                    viewModel.toggleSelectedTrackHidden()
                },
                onScrubbingChanged = viewModel::onScrubbingChanged,
                compact = compact,
                modifier = modifier,
            )
        },
        inspector = if (hasInspector) {
            { compact ->
                when (mode) {
                    NleEditorMode.CANVAS -> state.selectedCanvasItem?.let { item ->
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
                            compact = compact,
                        )
                    }
                    else -> state.selectedClip?.let { clip ->
                        NleClipProperties(
                            state = state,
                            clip = clip,
                            enabled = enabled,
                            viewModel = viewModel,
                            compact = compact,
                        )
                    }
                }
            }
        } else {
            null
        },
        exportPanel = if (exportVisible) {
            { compact ->
                NleExportPanel(
                    export = export,
                    onExport = viewModel::retryExport,
                    onCancel = viewModel::cancelExport,
                    onOpen = { openNleResult(context, export.outputUri) },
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
            val showTitle = availableWidth >= 300.dp
            val showExportLabel = availableWidth >= 260.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                if (showTitle) {
                    Text(
                        text = state.source?.output?.name?.ifBlank { "未命名项目" }.orEmpty()
                            .ifBlank { "多轨剪辑" },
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
    modeTabs: @Composable () -> Unit,
    toolbar: @Composable (compact: Boolean, maxHeight: Dp) -> Unit,
    timeline: @Composable (modifier: Modifier, compact: Boolean) -> Unit,
    inspector: (@Composable (compact: Boolean) -> Unit)? = null,
    exportPanel: (@Composable (compact: Boolean) -> Unit)? = null,
) {
    BoxWithConstraints(modifier.testTag("nle-workspace")) {
        val paneHeight = maxHeight
        val landscape = maxWidth > maxHeight
        val shortPortrait = !landscape && maxHeight < 520.dp
        val compact = landscape || maxHeight < 640.dp
        val exportCompact = landscape || maxHeight < 720.dp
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
                preview(Modifier.fillMaxWidth().height(140.dp).testTag("nle-preview-pane"))
                actions()
                transport()
                modeTabs()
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
                    modifier = Modifier.weight(0.44f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    preview(Modifier.fillMaxWidth().weight(1f).testTag("nle-preview-pane"))
                    actions()
                    transport()
                    modeTabs()
                }
                Column(
                    modifier = Modifier.weight(0.56f).fillMaxHeight(),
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
            val previewHeight = minOf(
                previewCap,
                maxHeight * 0.30f,
                (maxHeight - 468.dp).coerceAtLeast(96.dp),
            )
            val toolbarMax = if (compact) {
                64.dp
            } else {
                minOf(104.dp, maxHeight * 0.15f)
            }
            val contextMax = (maxHeight - previewHeight - 358.dp).coerceIn(0.dp, 190.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("nle-workspace-portrait"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                preview(Modifier.fillMaxWidth().height(previewHeight).testTag("nle-preview-pane"))
                actions()
                transport()
                modeTabs()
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
private fun NlePreview(
    state: MediaTrimEditorState,
    player: CompositionPlayer?,
    enabled: Boolean,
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
        val sourceRatio = if (state.width > 0 && state.height > 0) {
            state.width.toFloat() / state.height.toFloat()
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
            MediaCanvasDrawingLayer(
                state = state,
                enabled = enabled,
                onAddItem = viewModel::addCanvasItem,
                onSelectItem = viewModel::selectCanvasItem,
                onDeleteItem = viewModel::deleteCanvasItem,
                onBeginEdit = viewModel::beginCanvasEdit,
                onUpdateDraft = viewModel::updateCanvasItemDraft,
                onEndEdit = viewModel::endCanvasEdit,
                onAddTextAt = onAddTextAt,
            )
            if (!state.previewReady && state.previewError == null) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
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
                    Text(
                        message,
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
        NleTransportButton(
            onClick = viewModel::deleteSelectedClip,
            enabled = enabled && state.selectedClip != null,
            description = "删除选中片段",
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            }
        }
    }
}

@Composable
private fun NleTransportButton(
    onClick: () -> Unit,
    enabled: Boolean,
    description: String,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp).semantics { contentDescription = description },
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun NleModeTabs(
    mode: NleEditorMode,
    enabled: Boolean,
    onModeChange: (NleEditorMode) -> Unit,
) {
    val modes = listOf(NleEditorMode.EDIT, NleEditorMode.CANVAS, NleEditorMode.AUDIO)
    val labels = mapOf(
        NleEditorMode.EDIT to "剪辑",
        NleEditorMode.CANVAS to "画布",
        NleEditorMode.AUDIO to "音频",
    )
    val icons = mapOf(
        NleEditorMode.EDIT to Icons.Default.Movie,
        NleEditorMode.CANVAS to Icons.Default.Brush,
        NleEditorMode.AUDIO to Icons.Default.Audiotrack,
    )
    PrimaryTabRow(
        selectedTabIndex = modes.indexOf(mode).coerceAtLeast(0),
        containerColor = NleSurface,
        contentColor = NlePrimary,
    ) {
        modes.forEach { item ->
            Tab(
                selected = mode == item,
                onClick = { onModeChange(item) },
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .testTag(
                        when (item) {
                            NleEditorMode.EDIT -> "nle-mode-edit"
                            NleEditorMode.CANVAS -> "nle-mode-canvas"
                            NleEditorMode.AUDIO -> "nle-mode-audio"
                        },
                    ),
                text = { Text(labels.getValue(item), style = MaterialTheme.typography.labelLarge) },
                icon = {
                    Icon(
                        icons.getValue(item),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun NleTimelineToolbar(
    state: MediaTrimEditorState,
    enabled: Boolean,
    snappingEnabled: Boolean,
    pixelsPerMs: Float,
    onSnappingChange: (Boolean) -> Unit,
    onZoomChange: (Float) -> Unit,
    onImport: () -> Unit,
    onAddVideoTrack: () -> Unit,
    onAddAudioTrack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onImport,
            enabled = enabled && !state.importing,
            modifier = Modifier.size(42.dp).testTag("nle-import-button"),
        ) {
            if (state.importing) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = NlePrimary)
            } else {
                Icon(Icons.Default.FileUpload, contentDescription = "导入片段", modifier = Modifier.size(20.dp))
            }
        }
        IconButton(
            onClick = onAddVideoTrack,
            enabled = enabled,
            modifier = Modifier.size(42.dp).testTag("nle-add-video-track"),
        ) {
            Icon(Icons.Default.VideoLibrary, contentDescription = "添加视频轨", modifier = Modifier.size(20.dp))
        }
        IconButton(
            onClick = onAddAudioTrack,
            enabled = enabled,
            modifier = Modifier.size(42.dp).testTag("nle-add-audio-track"),
        ) {
            Icon(Icons.Default.Audiotrack, contentDescription = "添加音频轨", modifier = Modifier.size(20.dp))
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
        Slider(
            value = pixelsPerMs,
            onValueChange = onZoomChange,
            valueRange = 0.02f..0.24f,
            enabled = enabled,
            modifier = Modifier.width(92.dp),
        )
        Text(
            "${(pixelsPerMs * 1_000f).roundToInt()}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(30.dp),
        )
    }
}

@Composable
private fun NleClipProperties(
    state: MediaTrimEditorState,
    clip: NleClip,
    enabled: Boolean,
    viewModel: MediaTrimViewModel,
    compact: Boolean = false,
) {
    val source = state.project?.source(clip.sourceId)
    val track = state.project?.track(clip.trackId)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = NleSurfaceHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = if (compact) 5.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (track?.type == NleTrackType.AUDIO) Icons.Default.Audiotrack else Icons.Default.Movie,
                    contentDescription = null,
                    tint = if (track?.type == NleTrackType.AUDIO) NleSecondary else NlePrimary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                    Text(
                        source?.name.orEmpty().ifBlank { "媒体片段" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${track?.name.orEmpty()} · 输出 ${formatTrimTime(clip.outputDurationMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (compact) {
                    IconButton(
                        onClick = viewModel::separateSelectedClipAudioVideo,
                        enabled = enabled && clip.videoEnabled && clip.audioEnabled,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.CallSplit,
                            contentDescription = "分离音视频",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = viewModel::duplicateSelectedClip,
                        enabled = enabled,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "复制片段",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = viewModel::deleteSelectedClip,
                        enabled = enabled,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "删除片段",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    Text(
                        formatNleSpeed(clip.speed),
                        style = MaterialTheme.typography.labelLarge,
                        color = NlePrimary,
                    )
                }
            }
            Text(
                "源 ${formatTrimTime(clip.sourceStartMs)} – ${formatTrimTime(clip.sourceEndMs)}  ·  " +
                    "输出 ${formatTrimTime(clip.timelineStartMs)} – ${formatTrimTime(clip.timelineEndMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            NleClipSpeedControl(
                clip = clip,
                enabled = enabled,
                compact = compact,
                onSpeedChange = { viewModel.setClipSpeed(clip.id, it) },
            )
            if (!compact) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = viewModel::separateSelectedClipAudioVideo,
                        enabled = enabled && clip.videoEnabled && clip.audioEnabled,
                    ) {
                        Icon(Icons.Default.CallSplit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("分离", modifier = Modifier.padding(start = 3.dp))
                    }
                    TextButton(onClick = viewModel::duplicateSelectedClip, enabled = enabled) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("复制", modifier = Modifier.padding(start = 3.dp))
                    }
                    TextButton(
                        onClick = viewModel::deleteSelectedClip,
                        enabled = enabled,
                        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("删除", modifier = Modifier.padding(start = 3.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun NleClipSpeedControl(
    clip: NleClip,
    enabled: Boolean,
    compact: Boolean,
    onSpeedChange: (Float) -> Unit,
) {
    var draftSpeed by remember(clip.id) { mutableStateOf(clip.speed) }
    var editingSpeed by remember(clip.id) { mutableStateOf(false) }
    LaunchedEffect(clip.id, clip.speed, editingSpeed) {
        if (!editingSpeed) draftSpeed = clip.speed
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Default.Speed,
            contentDescription = null,
            modifier = Modifier.size(if (compact) 14.dp else 16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!compact) {
            Text(
                "速度",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Slider(
            value = draftSpeed,
            onValueChange = {
                editingSpeed = true
                draftSpeed = it
            },
            onValueChangeFinished = {
                onSpeedChange(draftSpeed)
                editingSpeed = false
            },
            valueRange = NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED,
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp),
        )
        Text(
            formatNleSpeed(draftSpeed),
            style = MaterialTheme.typography.labelSmall,
            color = NlePrimary,
            modifier = Modifier.width(38.dp),
        )
    }
}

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
                        export.outputName ?: "视频已保存",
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

private fun openNleResult(context: Context, uriString: String?) {
    val uri = uriString?.let(Uri::parse) ?: return
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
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
