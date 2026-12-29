package dev.volumen.android.ui.library

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.formatDate
import dev.volumen.android.ui.common.listHorizontalPadding
import dev.volumen.android.ui.common.openDownload
import dev.volumen.android.ui.common.shareDownload
import dev.volumen.converter.MediaMetadata
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal enum class LibraryTab(val label: String) {
    PROJECTS("剪辑项目"),
    MEDIA("媒体列表"),
}

private data class NewProjectEntry(val task: DownloadTask, val output: DownloadOutput)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryOutputRow(
    output: DownloadOutput,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 240.dp
        if (stacked) {
            Column(modifier = Modifier.fillMaxWidth()) {
                FileNameText(
                    name = output.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onOpen) {
                        Icon(
                            Icons.Default.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text("打开")
                    }
                    TextButton(onClick = onShare) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text("分享")
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileNameText(
                    name = output.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).clickable(onClick = onSelect),
                )
                IconButton(onClick = onOpen) {
                    Icon(
                        Icons.Default.FolderOpen,
                        contentDescription = "打开 ${output.name}",
                        modifier = Modifier.size(16.dp),
                    )
                }
                IconButton(onClick = onShare) {
                    Icon(
                        Icons.Default.Share,
                        contentDescription = "分享 ${output.name}",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    initialTaskId: String? = null,
    onOpenEditor: (
        taskId: String,
        outputName: String,
        outputUri: String,
        kind: MediaKind,
        projectName: String?,
    ) -> Unit = { _, _, _, _, _ -> },
    onOpenProject: (fileName: String) -> Unit = {},
) {
    val completed by viewModel.completed.collectAsStateWithLifecycle()
    val conversionState by viewModel.conversionState.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val projectsState by viewModel.projectsState.collectAsStateWithLifecycle()
    val projectNotice by viewModel.projectNotice.collectAsStateWithLifecycle()
    val permissionRevision by MediaLibraryPermissions.revision.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val horizontalPadding = listHorizontalPadding()
    val activity = context.findActivity()
    val canScan = MediaLibraryPermissions.canScan(context)
    val missingPermissions = MediaLibraryPermissions.missing(context)
    val canAskForPermissions = missingPermissions.isEmpty() || activity == null ||
        missingPermissions.any { permission ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        }
    var permissionPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var selectedTabName by rememberSaveable { mutableStateOf(LibraryTab.PROJECTS.name) }
    val selectedTab = runCatching { LibraryTab.valueOf(selectedTabName) }
        .getOrDefault(LibraryTab.PROJECTS)
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        MediaLibraryPermissions.notifyChanged()
        if (MediaLibraryPermissions.canScan(context)) {
            permissionPermanentlyDenied = false
        } else {
            permissionPermanentlyDenied = true
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                MediaLibraryPermissions.notifyChanged()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(permissionRevision) {
        viewModel.onLibraryResumed()
    }
    val onScanClick: () -> Unit = {
        when {
            canScan -> viewModel.scan()
            missingPermissions.isEmpty() -> viewModel.scan()
            permissionPermanentlyDenied && !canAskForPermissions -> openAppSettings(context)
            else -> permissionLauncher.launch(missingPermissions)
        }
    }
    val scanButtonLabel = when {
        canScan -> "扫描"
        permissionPermanentlyDenied && !canAskForPermissions -> "前往设置授权"
        else -> "授权并扫描"
    }
    LaunchedEffect(projectNotice?.id) {
        val notice = projectNotice ?: return@LaunchedEffect
        Toast.makeText(context, notice.message, Toast.LENGTH_SHORT).show()
        viewModel.clearProjectNotice()
    }

    var deleteTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteProjectFile by rememberSaveable { mutableStateOf<String?>(null) }
    var renameProjectFile by rememberSaveable { mutableStateOf<String?>(null) }
    var showNewProjectDialog by rememberSaveable { mutableStateOf(false) }
    var selectedTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedOutputName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedOutputUri by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAction by rememberSaveable { mutableStateOf<ConversionAction?>(null) }
    val listState = rememberLazyListState()
    var highlight by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var highlightCounter by remember { mutableStateOf(0L) }
    val highlightTask: (String) -> Unit = { id ->
        val next = highlightCounter + 1
        highlightCounter = next
        highlight = id to next
    }
    var handledCompletedTaskId by rememberSaveable { mutableStateOf<String?>(null) }

    // Resolve the selection from the latest completed list so refreshed outputs/URIs are shown.
    val selectedTask = selectedTaskId?.let { id -> completed.firstOrNull { it.id == id } }
    val selectedOutput = selectedTask?.let { task ->
        val name = selectedOutputName
        val uri = selectedOutputUri
        task.outputs.firstOrNull { it.name == name && (uri == null || it.uri == uri) }
            ?: task.outputs.firstOrNull { it.name == name }
            ?: uri?.takeIf { it.isNotBlank() }?.let { DownloadOutput(name = name.orEmpty(), uri = it) }
            ?: task.outputs.firstOrNull()
    }
    var gifMetadata by remember(selectedOutput) { mutableStateOf<MediaMetadata?>(null) }
    var gifProbed by remember(selectedOutput) { mutableStateOf(false) }
    var gifProbeRequested by remember(selectedOutput) { mutableStateOf(false) }
    val shouldProbeGif = selectedAction == ConversionAction.MAKE_GIF || gifProbeRequested

    // Deep links and completed conversions switch to the media list before scrolling to the task.
    LaunchedEffect(initialTaskId) {
        if (!initialTaskId.isNullOrBlank()) selectedTabName = LibraryTab.MEDIA.name
    }
    LaunchedEffect(conversionState.completedTaskId) {
        val id = conversionState.completedTaskId ?: return@LaunchedEffect
        if (id != handledCompletedTaskId) selectedTabName = LibraryTab.MEDIA.name
    }
    // Consume the initial deep-link task id once; later list changes never re-scroll.
    LaunchedEffect(initialTaskId, selectedTab) {
        val id = initialTaskId ?: return@LaunchedEffect
        if (selectedTab != LibraryTab.MEDIA) return@LaunchedEffect
        val tasks = viewModel.completed.first { list -> list.any { it.id == id } }
        val index = tasks.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.animateScrollToItem(mediaHeaderItemCount(viewModel) + index)
            highlightTask(id)
        }
    }
    // Consume each completed conversion once instead of re-scrolling on every list update.
    LaunchedEffect(conversionState.completedTaskId, selectedTab) {
        val id = conversionState.completedTaskId ?: return@LaunchedEffect
        if (selectedTab != LibraryTab.MEDIA) return@LaunchedEffect
        if (id == handledCompletedTaskId) return@LaunchedEffect
        handledCompletedTaskId = id
        val tasks = withTimeoutOrNull(5_000) {
            viewModel.completed.first { list -> list.any { it.id == id } }
        } ?: return@LaunchedEffect
        val index = tasks.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.animateScrollToItem(mediaHeaderItemCount(viewModel) + index)
            highlightTask(id)
        }
    }
    LaunchedEffect(highlight) {
        val current = highlight ?: return@LaunchedEffect
        delay(3_000)
        if (highlight == current) highlight = null
    }
    LaunchedEffect(selectedAction) {
        gifProbeRequested = false
    }
    LaunchedEffect(selectedOutput, shouldProbeGif) {
        val output = selectedOutput
        if (!shouldProbeGif || output == null || gifProbed) return@LaunchedEffect
        gifProbed = true
        gifMetadata = viewModel.probeGifMetadata(output)
        gifProbeRequested = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LibraryTabRow(
            selected = selectedTab,
            onSelect = { tab -> selectedTabName = tab.name },
        )
        when (selectedTab) {
            LibraryTab.PROJECTS -> LibraryProjectsPane(
                state = projectsState,
                onRefresh = { viewModel.refreshProjects(force = true) },
                onNewProject = { showNewProjectDialog = true },
                onOpenProject = onOpenProject,
                onRenameProject = { project -> renameProjectFile = project.fileName },
                onDeleteProject = { project -> deleteProjectFile = project.fileName },
                modifier = Modifier.fillMaxSize(),
            )
            LibraryTab.MEDIA -> LibraryMediaPane(
                completed = completed,
                conversionState = conversionState,
                scanState = scanState,
                canScan = canScan,
                scanButtonLabel = scanButtonLabel,
                onScanClick = onScanClick,
                listState = listState,
                highlight = highlight,
                horizontalPadding = horizontalPadding,
                onSelectTask = { task, output ->
                    selectedTaskId = task.id
                    selectedOutputName = output?.name
                    selectedOutputUri = output?.uri
                },
                onDeleteTask = { taskId -> deleteTaskId = taskId },
                onCancelConversion = viewModel::cancelConversion,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    selectedTask?.let { task ->
        selectedOutput?.let { output ->
            MediaDetailsSheet(
                task = task,
                output = output,
                onDismiss = {
                    selectedTaskId = null
                    selectedOutputName = null
                    selectedOutputUri = null
                    selectedAction = null
                },
                onConvert = { action, resolvedOutput ->
                    selectedOutputName = resolvedOutput.name
                    selectedOutputUri = resolvedOutput.uri
                    selectedAction = action
                },
                onTrim = { resolvedOutput ->
                    selectedTaskId = null
                    selectedOutputName = null
                    selectedOutputUri = null
                    selectedAction = null
                    onOpenEditor(
                        task.id,
                        resolvedOutput.name,
                        resolvedOutput.uri,
                        LibraryMediaResolver.mediaKind(context, task, resolvedOutput),
                        null,
                    )
                },
                sourceMetadata = gifMetadata,
                onStartGif = { config, outputs ->
                    val started = viewModel.convert(
                        task,
                        outputs,
                        ConversionAction.MAKE_GIF,
                        config.applyTo(ConversionConfig(format = config.format.extension)),
                    )
                    if (started) {
                        selectedTaskId = null
                        selectedOutputName = null
                        selectedOutputUri = null
                    }
                },
                onGifSettingsOpened = { gifProbeRequested = true },
                conversionRunning = conversionState.running,
            )
        }
    }

    selectedAction?.let { action ->
        val task = selectedTask
        val output = selectedOutput
        if (task != null && output != null) {
            val kind = LibraryMediaResolver.mediaKind(context, task, output)
            ConversionConfigDialog(
                action = action,
                kind = kind,
                sourceMetadata = gifMetadata,
                onDismiss = { selectedAction = null },
                onStart = { config ->
                    if (viewModel.convert(task, output, action, config)) {
                        selectedAction = null
                        selectedTaskId = null
                        selectedOutputName = null
                        selectedOutputUri = null
                    }
                },
                conversionRunning = conversionState.running,
            )
        }
    }

    if (showNewProjectDialog) {
        NewProjectDialog(
            completed = completed,
            onDismiss = { showNewProjectDialog = false },
            onPick = { task, output ->
                showNewProjectDialog = false
                onOpenEditor(
                    task.id,
                    output.name,
                    output.uri,
                    LibraryMediaResolver.mediaKind(context, task, output),
                    null,
                )
            },
        )
    }

    val renameTarget = renameProjectFile?.let { fileName ->
        projectsState.projects.firstOrNull { it.fileName == fileName }
    }
    if (renameTarget != null) {
        RenameProjectDialog(
            project = renameTarget,
            onDismiss = { renameProjectFile = null },
            onConfirm = { newName ->
                renameProjectFile = null
                viewModel.renameProject(renameTarget.fileName, newName)
            },
        )
    }

    deleteProjectFile?.let { fileName ->
        val projectName = projectsState.projects.firstOrNull { it.fileName == fileName }?.name
        AlertDialog(
            onDismissRequest = { deleteProjectFile = null },
            title = { Text("删除剪辑项目") },
            text = {
                Text(
                    "确定删除“${projectName ?: "该项目"}”吗？只会删除项目文件，不会删除保存文件夹中的媒体文件。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteProjectFile = null
                        viewModel.deleteProject(fileName)
                    },
                    modifier = Modifier.testTag("library-delete-confirm"),
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteProjectFile = null }) { Text("取消") }
            },
        )
    }

    deleteTaskId?.let { taskId ->
        AlertDialog(
            onDismissRequest = { deleteTaskId = null },
            title = { Text("删除下载记录") },
            text = { Text("只会删除应用内的记录，不会删除系统相册或 Downloads 中已导出的文件。已删除记录的本地文件不会自动重新加入媒体库。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(taskId)
                    deleteTaskId = null
                }) { Text("删除记录") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTaskId = null }) { Text("取消") }
            },
        )
    }
}

@Composable
internal fun LibraryTabRow(
    selected: LibraryTab,
    onSelect: (LibraryTab) -> Unit,
) {
    PrimaryTabRow(
        selectedTabIndex = selected.ordinal,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary,
    ) {
        LibraryTab.entries.forEach { tab ->
            Tab(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .testTag(
                        when (tab) {
                            LibraryTab.PROJECTS -> "library-tab-projects"
                            LibraryTab.MEDIA -> "library-tab-media"
                        },
                    ),
                text = { Text(tab.label, style = MaterialTheme.typography.labelLarge) },
                icon = {
                    Icon(
                        when (tab) {
                            LibraryTab.PROJECTS -> Icons.Default.Movie
                            LibraryTab.MEDIA -> Icons.Outlined.VideoLibrary
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }
    }
}

@Composable
internal fun LibraryProjectsPane(
    state: LibraryProjectsState,
    onRefresh: () -> Unit,
    onNewProject: () -> Unit,
    onOpenProject: (fileName: String) -> Unit,
    onRenameProject: (NleProjectSummary) -> Unit,
    onDeleteProject: (NleProjectSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    val horizontalPadding = listHorizontalPadding()
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    state.locationLabel.ifBlank { "保存文件夹/Projects" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                if (state.projects.isNotEmpty()) {
                    Text(
                        "共 ${state.projects.size} 个剪辑项目",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = onRefresh,
                enabled = !state.loading,
                modifier = Modifier.testTag("library-refresh-projects"),
            ) {
                if (state.loading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新剪辑项目")
                }
            }
            FilledTonalButton(
                onClick = onNewProject,
                modifier = Modifier.testTag("library-new-project"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(4.dp))
                Text("新建项目")
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            state.error?.let { message ->
                item(key = "projects-error") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            message,
                            modifier = Modifier.padding(14.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            if (state.loading && state.projects.isEmpty()) {
                item(key = "projects-loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
            if (state.loaded && state.projects.isEmpty() && state.error == null) {
                item(key = "projects-empty") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Default.Movie,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                            )
                            Text("还没有剪辑项目", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "点击“新建项目”，从媒体列表中选择素材开始剪辑；保存后项目会出现在这里。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            items(
                items = state.projects,
                key = { project -> project.id },
                contentType = { "project" },
            ) { project ->
                ProjectCard(
                    project = project,
                    onOpen = { onOpenProject(project.fileName) },
                    onRename = { onRenameProject(project) },
                    onDelete = { onDeleteProject(project) },
                )
            }
        }
    }
}

@Composable
private fun ProjectCard(
    project: NleProjectSummary,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        onClick = onOpen,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("library-project-${project.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(46.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        when (project.kind) {
                            MediaKind.GIF -> Icons.Outlined.Image
                            MediaKind.VIDEO -> Icons.Default.Movie
                            else -> Icons.Outlined.VideoLibrary
                        },
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    project.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val kindLabel = when (project.kind) {
                    MediaKind.GIF -> "GIF"
                    MediaKind.VIDEO -> "视频"
                    else -> project.kind.name.lowercase()
                }
                Text(
                    "$kindLabel · ${formatTrimTime(project.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${project.clipCount} 个片段 · ${project.sourceCount} 个素材",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "更新于 ${formatDate(project.updatedAtEpochMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onRename,
                modifier = Modifier.testTag("library-project-rename-${project.id}"),
            ) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "重命名 ${project.name}",
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("library-project-delete-${project.id}"),
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "删除 ${project.name}",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun LibraryMediaPane(
    completed: List<DownloadTask>,
    conversionState: ConversionUiState,
    scanState: MediaScanState,
    canScan: Boolean,
    scanButtonLabel: String,
    onScanClick: () -> Unit,
    listState: LazyListState,
    highlight: Pair<String, Long>?,
    horizontalPadding: Dp,
    onSelectTask: (DownloadTask, DownloadOutput?) -> Unit,
    onDeleteTask: (String) -> Unit,
    onCancelConversion: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Download/${scanState.saveFolder ?: "…"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                scanState.lastResult?.let { result ->
                    Text(
                        buildString {
                            append("已扫描：新增 ${result.added} · 更新 ${result.updated} · 未变化 ${result.unchanged}")
                            if (result.ignored > 0) append(" · 已忽略 ${result.ignored}")
                            if (result.missing > 0) append(" · 缺失 ${result.missing}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onScanClick,
                enabled = !scanState.running,
                modifier = Modifier.testTag("library-refresh-media"),
            ) {
                if (scanState.running) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = scanButtonLabel)
                }
            }
        }
        if (scanState.running) {
            val phase = when (scanState.progress.phase) {
                MediaScanPhase.WRITING -> "正在写入媒体库…"
                else -> "正在扫描保存目录…"
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 2.dp),
            ) {
                Text(phase, style = MaterialTheme.typography.labelSmall)
                scanState.progress.fraction?.let { fraction ->
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        if (!canScan) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 4.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "需要媒体读取权限才能自动扫描保存目录。",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(
                        onClick = onScanClick,
                        modifier = Modifier.testTag("library-permission-button"),
                    ) { Text(scanButtonLabel) }
                }
            }
        }
        scanState.error?.takeIf { canScan }?.let { message ->
            Text(
                message,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            conversionState.error?.let { message ->
                item(key = "conversion-error") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            message,
                            modifier = Modifier.padding(14.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            if (conversionState.running) {
                item(key = "conversion-running") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(conversionState.status ?: "正在转换…")
                            conversionState.progress?.let { progress ->
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            TextButton(onClick = onCancelConversion) { Text("取消") }
                        }
                    }
                }
            }
            if (completed.isEmpty()) {
                item(key = "media-empty") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Outlined.VideoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                            )
                            Text("媒体列表为空", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "将媒体保存到 Download/${scanState.saveFolder ?: "…"} 后会自动出现在这里。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                items(
                    items = completed,
                    key = { task -> task.id },
                    contentType = { "media-task" },
                ) { task ->
                    MediaTaskCard(
                        task = task,
                        highlighted = highlight?.first == task.id,
                        onSelect = { onSelectTask(task, task.outputs.firstOrNull()) },
                        onSelectOutput = { output -> onSelectTask(task, output) },
                        onDelete = { onDeleteTask(task.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaTaskCard(
    task: DownloadTask,
    highlighted: Boolean,
    onSelect: () -> Unit,
    onSelectOutput: (DownloadOutput) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect),
        border = if (highlighted) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val thumbnailSize = if (maxWidth < 340.dp) 56.dp else 76.dp
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibraryThumbnail(task = task, size = thumbnailSize)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val titleIsFileName = task.outputName == null ||
                        task.outputName == task.request.title
                    if (titleIsFileName) {
                        FileNameText(
                            name = task.request.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                        )
                    } else {
                        Text(
                            task.request.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val metadata = listOfNotNull(
                        task.progress.totalBytes?.let(::formatBytes),
                        formatDate(task.completedAtEpochMs ?: task.createdAtEpochMs),
                    ).joinToString(" · ")
                    val outputName = task.outputName
                    if (!titleIsFileName && !outputName.isNullOrBlank()) {
                        FileNameText(
                            name = outputName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (metadata.isNotEmpty()) {
                        Text(
                            metadata,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(onClick = { openDownload(context, task) }) {
                            Icon(
                                Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text("打开")
                        }
                        TextButton(onClick = { shareDownload(context, task) }) {
                            Icon(
                                Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text("分享")
                        }
                    }
                    if (task.outputs.size > 1) {
                        Text(
                            "共 ${task.outputs.size} 个文件",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        task.outputs.forEach { output ->
                            LibraryOutputRow(
                                output = output,
                                onSelect = { onSelectOutput(output) },
                                onOpen = {
                                    openDownload(
                                        context,
                                        task.copy(outputName = output.name, outputUri = output.uri),
                                    )
                                },
                                onShare = {
                                    shareDownload(
                                        context,
                                        task.copy(outputName = output.name, outputUri = output.uri),
                                    )
                                },
                            )
                        }
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除记录")
                }
            }
        }
    }
}

@Composable
internal fun NewProjectDialog(
    completed: List<DownloadTask>,
    onDismiss: () -> Unit,
    onPick: (DownloadTask, DownloadOutput) -> Unit,
) {
    val context = LocalContext.current
    val entries = remember(completed, context) {
        completed.flatMap { task ->
            val outputs = task.outputs.ifEmpty {
                val name = task.outputName
                val uri = task.outputUri
                if (!name.isNullOrBlank() && !uri.isNullOrBlank()) {
                    listOf(DownloadOutput(name, uri))
                } else {
                    emptyList()
                }
            }
            outputs
                .filter { output ->
                    val kind = LibraryMediaResolver.mediaKind(context, task, output)
                    kind == MediaKind.VIDEO || kind == MediaKind.GIF
                }
                .map { output -> NewProjectEntry(task, output) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("library-new-project-dialog"),
        title = { Text("新建剪辑项目") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "选择要剪辑的视频或 GIF。项目名称默认使用文件名，之后可在项目列表中重命名。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (entries.isEmpty()) {
                    Text(
                        "暂无可用于剪辑的视频或 GIF。请先到“媒体列表”扫描保存目录，或先下载/保存媒体文件。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(
                            items = entries,
                            key = { index, entry -> "${entry.task.id}:${entry.output.uri}:$index" },
                        ) { index, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(entry.task, entry.output) }
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                                    .testTag("library-new-project-item-${entry.task.id}-$index"),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LibraryThumbnail(task = entry.task, size = 44.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    FileNameText(
                                        name = entry.output.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                    )
                                    if (
                                        entry.task.request.title.isNotBlank() &&
                                        entry.task.request.title != entry.output.name &&
                                        (completed.size > 1 || entry.task.outputs.size > 1)
                                    ) {
                                        Text(
                                            entry.task.request.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
internal fun RenameProjectDialog(
    project: NleProjectSummary,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(project.fileName, project.name) { mutableStateOf(project.name) }
    val trimmed = name.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("library-rename-dialog"),
        title = { Text("重命名项目") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 60) name = it },
                label = { Text("项目名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("library-rename-field"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmed) },
                enabled = trimmed.isNotBlank() && trimmed != project.name,
                modifier = Modifier.testTag("library-rename-confirm"),
            ) { Text("重命名") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun LibraryThumbnail(task: DownloadTask, size: Dp) {
    val localUri = task.outputs.firstOrNull()?.uri
    val remote = task.request.thumbnail?.takeIf { it.isNotBlank() }
    val primary = remote ?: localUri
    if (primary.isNullOrBlank()) {
        LibraryThumbnailPlaceholder(task = task, size = size)
        return
    }
    SubcomposeAsyncImage(
        model = primary,
        contentDescription = null,
        modifier = Modifier.size(size).clip(RoundedCornerShape(10.dp)),
        contentScale = ContentScale.Crop,
        loading = { LibraryThumbnailPlaceholder(task = task, size = size) },
        error = {
            if (remote != null && !localUri.isNullOrBlank() && localUri != primary) {
                SubcomposeAsyncImage(
                    model = localUri,
                    contentDescription = null,
                    modifier = Modifier.size(size).clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                    error = { LibraryThumbnailPlaceholder(task = task, size = size) },
                )
            } else {
                LibraryThumbnailPlaceholder(task = task, size = size)
            }
        },
    )
}

@Composable
private fun LibraryThumbnailPlaceholder(task: DownloadTask, size: Dp) {
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (
                    task.request.mediaKind == MediaKind.IMAGE ||
                    task.request.mediaKind == MediaKind.GIF ||
                    task.request.mediaKind == MediaKind.GALLERY
                ) {
                    Icons.Outlined.Image
                } else {
                    Icons.Outlined.VideoLibrary
                },
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FileNameText(
    name: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    // Middle ellipsis keeps both the leading characters and the extension visible, and unlike a
    // split body/extension layout the full filename stays one semantic text node.
    Text(
        text = name,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.MiddleEllipsis,
        modifier = modifier,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
        .onFailure { Toast.makeText(context, "无法打开系统设置", Toast.LENGTH_SHORT).show() }
}

private fun mediaHeaderItemCount(viewModel: LibraryViewModel): Int {
    val state = viewModel.conversionState.value
    return (if (state.error != null) 1 else 0) + (if (state.running) 1 else 0)
}
