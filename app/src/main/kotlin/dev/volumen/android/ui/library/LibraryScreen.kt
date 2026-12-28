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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.formatDate
import dev.volumen.android.ui.common.listHorizontalPadding
import dev.volumen.android.ui.common.openDownload
import dev.volumen.android.ui.common.shareDownload
import dev.volumen.converter.MediaMetadata
import dev.volumen.model.DownloadOutput
import dev.volumen.model.MediaKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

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
                Text(
                    output.name,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
                Text(
                    output.name,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
fun LibraryScreen(viewModel: LibraryViewModel = hiltViewModel(), initialTaskId: String? = null) {
    val completed by viewModel.completed.collectAsStateWithLifecycle()
    val conversionState by viewModel.conversionState.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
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
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        MediaLibraryPermissions.notifyChanged()
        if (MediaLibraryPermissions.canScan(context)) {
            permissionPermanentlyDenied = false
            viewModel.scanIfNeeded()
        } else {
            permissionPermanentlyDenied = true
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) MediaLibraryPermissions.notifyChanged()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
    var deleteTargetId by remember { mutableStateOf<String?>(null) }
    var selectedTaskId by remember { mutableStateOf<String?>(null) }
    var selectedOutputName by remember { mutableStateOf<String?>(null) }
    var selectedOutputUri by remember { mutableStateOf<String?>(null) }
    var selectedAction by remember { mutableStateOf<ConversionAction?>(null) }
    var trimTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var trimOutputName by rememberSaveable { mutableStateOf<String?>(null) }
    var trimOutputUri by rememberSaveable { mutableStateOf<String?>(null) }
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

    LaunchedEffect(permissionRevision) {
        if (MediaLibraryPermissions.canScan(context) &&
            !scanState.running &&
            scanState.lastResult == null
        ) {
            viewModel.scanIfNeeded()
        }
    }

    // Consume the initial deep-link task id once; later list changes never re-scroll.
    LaunchedEffect(initialTaskId) {
        val id = initialTaskId ?: return@LaunchedEffect
        val tasks = viewModel.completed.first { list -> list.any { it.id == id } }
        val index = tasks.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.animateScrollToItem(headerItemCount(viewModel) + index)
            highlightTask(id)
        }
    }

    // Consume each completed conversion once instead of re-scrolling on every list update.
    LaunchedEffect(conversionState.completedTaskId) {
        val id = conversionState.completedTaskId ?: return@LaunchedEffect
        if (id == handledCompletedTaskId) return@LaunchedEffect
        handledCompletedTaskId = id
        val tasks = withTimeoutOrNull(5_000) {
            viewModel.completed.first { list -> list.any { it.id == id } }
        } ?: return@LaunchedEffect
        val index = tasks.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.animateScrollToItem(headerItemCount(viewModel) + index)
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

    val trimTask = completed.firstOrNull { it.id == trimTaskId }
    val trimOutput = trimTask?.outputs?.firstOrNull {
        it.name == trimOutputName && (trimOutputUri == null || it.uri == trimOutputUri)
    } ?: trimTask?.outputs?.firstOrNull { it.name == trimOutputName }
        ?: trimTask?.outputs?.firstOrNull()

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        conversionState.error?.let { message ->
            item {
                Card(colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(message, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("本地媒体", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Download/${scanState.saveFolder ?: "…"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            enabled = !scanState.running,
                            onClick = onScanClick,
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(scanButtonLabel)
                        }
                    }
                    if (scanState.running) {
                        val phase = when (scanState.progress.phase) {
                            MediaScanPhase.WRITING -> "正在写入媒体库…"
                            else -> "正在扫描保存目录…"
                        }
                        Text(phase, style = MaterialTheme.typography.bodySmall)
                        scanState.progress.fraction?.let { fraction ->
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    scanState.lastResult?.let { result ->
                        Text(
                            buildString {
                                append("新增 ${result.added} · 更新 ${result.updated} · 未变化 ${result.unchanged}")
                                if (result.ignored > 0) append(" · 已忽略 ${result.ignored}")
                                if (result.missing > 0) append(" · 缺失 ${result.missing}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    scanState.error?.let { message ->
                        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (conversionState.running) {
            item {
                Card(colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(conversionState.status ?: "正在转换…")
                        conversionState.progress?.let { progress ->
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = viewModel::cancelConversion) { Text("取消") }
                    }
                }
            }
        }
        if (completed.isEmpty()) {
            item {
                Card(colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.VideoLibrary, contentDescription = null, modifier = Modifier.size(40.dp))
                        Text("媒体库为空", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        } else {
            items(completed, key = { it.id }) { task ->
                Card(
                    modifier = Modifier.fillMaxWidth().clickable {
                        val first = task.outputs.firstOrNull()
                        selectedTaskId = task.id
                        selectedOutputName = first?.name
                        selectedOutputUri = first?.uri
                    },
                    border = if (highlight?.first == task.id) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val thumbnailSize = if (maxWidth < 340.dp) 56.dp else 76.dp
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val thumbnail = task.request.thumbnail
                            if (thumbnail != null) {
                                AsyncImage(
                                    model = thumbnail,
                                    contentDescription = null,
                                    modifier = Modifier.size(thumbnailSize).clip(RoundedCornerShape(10.dp)),
                                    contentScale = ContentScale.Crop,
                                )
                            } else {
                                Surface(
                                    modifier = Modifier.size(thumbnailSize),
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
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    task.request.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    listOfNotNull(
                                        task.outputName?.takeIf { it != task.request.title },
                                        task.progress.totalBytes?.let(::formatBytes),
                                        formatDate(task.completedAtEpochMs ?: task.createdAtEpochMs),
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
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
                                            onSelect = {
                                                selectedTaskId = task.id
                                                selectedOutputName = output.name
                                                selectedOutputUri = output.uri
                                            },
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
                            IconButton(onClick = { deleteTargetId = task.id }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除记录")
                            }
                        }
                    }
                }
            }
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
                    trimTaskId = task.id
                    trimOutputName = resolvedOutput.name
                    trimOutputUri = resolvedOutput.uri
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

    trimTask?.let { task ->
        trimOutput?.let { output ->
            MediaTrimEditorDialog(
                task = task,
                output = output,
                onDismiss = {
                    trimTaskId = null
                    trimOutputName = null
                    trimOutputUri = null
                },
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

    deleteTargetId?.let { taskId ->
        AlertDialog(
            onDismissRequest = { deleteTargetId = null },
            title = { Text("删除下载记录") },
            text = { Text("只会删除应用内的记录，不会删除系统相册或 Downloads 中已导出的文件。已删除记录的本地文件不会自动重新加入媒体库。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(taskId)
                    deleteTargetId = null
                }) { Text("删除记录") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetId = null }) { Text("取消") }
            },
        )
    }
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

private fun headerItemCount(viewModel: LibraryViewModel): Int {
    val state = viewModel.conversionState.value
    return 1 + (if (state.error != null) 1 else 0) + (if (state.running) 1 else 0)
}
