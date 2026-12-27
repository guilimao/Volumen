package dev.volumen.android.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.formatDate
import dev.volumen.android.ui.common.openDownload
import dev.volumen.android.ui.common.shareDownload
import dev.volumen.converter.MediaMetadata
import dev.volumen.model.DownloadTask
import dev.volumen.model.DownloadOutput
import kotlinx.coroutines.delay

@Composable
fun LibraryScreen(viewModel: LibraryViewModel = hiltViewModel(), initialTaskId: String? = null) {
    val completed by viewModel.completed.collectAsStateWithLifecycle()
    val conversionState by viewModel.conversionState.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val permissionRevision by MediaLibraryPermissions.revision.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { viewModel.scan() }
    var deleteTarget by remember { mutableStateOf<DownloadTask?>(null) }
    var selectedTask by remember { mutableStateOf<DownloadTask?>(null) }
    var selectedOutput by remember { mutableStateOf<DownloadOutput?>(null) }
    var selectedAction by remember { mutableStateOf<ConversionAction?>(null) }
    var trimTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var trimOutputName by rememberSaveable { mutableStateOf<String?>(null) }
    var trimOutputUri by rememberSaveable { mutableStateOf<String?>(null) }
    var gifMetadata by remember(selectedOutput) { mutableStateOf<MediaMetadata?>(null) }
    var gifProbeRequested by remember(selectedOutput) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var highlightedTask by remember { mutableStateOf(initialTaskId) }

    LaunchedEffect(permissionRevision) {
        if (MediaLibraryPermissions.missing(context).isEmpty() &&
            !scanState.running &&
            scanState.lastResult == null
        ) {
            viewModel.scan()
        }
    }

    LaunchedEffect(initialTaskId, completed) {
        val index = completed.indexOfFirst { it.id == initialTaskId }
        if (index >= 0) {
            listState.animateScrollToItem(index)
            highlightedTask = initialTaskId
            delay(3_000)
            highlightedTask = null
        }
    }

    LaunchedEffect(conversionState.completedTaskId, completed) {
        val id = conversionState.completedTaskId ?: return@LaunchedEffect
        val index = completed.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.animateScrollToItem(index)
            highlightedTask = id
        }
    }

    LaunchedEffect(selectedAction, selectedOutput, gifProbeRequested) {
        if (gifProbeRequested || selectedAction == ConversionAction.MAKE_GIF) {
            gifMetadata = selectedOutput?.let { viewModel.probeGifMetadata(it) }
        }
    }

    val trimTask = completed.firstOrNull { it.id == trimTaskId }
    val trimOutput = trimTask?.outputs?.firstOrNull {
        it.name == trimOutputName && (trimOutputUri == null || it.uri == trimOutputUri)
    } ?: trimTask?.outputs?.firstOrNull { it.name == trimOutputName }
        ?: trimTask?.outputs?.firstOrNull()

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(16.dp),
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
                            onClick = {
                                val missing = MediaLibraryPermissions.missing(context)
                                if (missing.isEmpty()) {
                                    viewModel.scan()
                                } else {
                                    permissionLauncher.launch(missing)
                                }
                            },
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(if (MediaLibraryPermissions.missing(context).isNotEmpty()) "授权并扫描" else "扫描")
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
                        selectedTask = task
                        selectedOutput = task.outputs.firstOrNull()
                    },
                    border = if (highlightedTask == task.id) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = task.request.thumbnail,
                            contentDescription = null,
                            modifier = Modifier.size(76.dp).clip(RoundedCornerShape(10.dp)),
                            contentScale = ContentScale.Crop,
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(task.request.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(task.outputName, task.progress.totalBytes?.let(::formatBytes), formatDate(task.completedAtEpochMs ?: task.createdAtEpochMs))
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row {
                                TextButton(onClick = { openDownload(context, task) }) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("打开")
                                }
                                TextButton(onClick = { shareDownload(context, task) }) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("分享")
                                }
                            }
                            if (task.outputs.size > 1) {
                                Text("共 ${task.outputs.size} 个文件", style = MaterialTheme.typography.labelMedium)
                                task.outputs.forEach { output ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            output.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).clickable {
                                                selectedTask = task
                                                selectedOutput = output
                                            },
                                        )
                                        IconButton(onClick = {
                                            openDownload(context, task.copy(outputName = output.name, outputUri = output.uri))
                                        }) {
                                            Icon(Icons.Default.FolderOpen, contentDescription = "打开 ${output.name}", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(onClick = {
                                            shareDownload(context, task.copy(outputName = output.name, outputUri = output.uri))
                                        }) {
                                            Icon(Icons.Default.Share, contentDescription = "分享 ${output.name}", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                        IconButton(onClick = { deleteTarget = task }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除记录")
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
                    selectedTask = null
                    selectedOutput = null
                },
                onConvert = { action, resolvedOutput ->
                    selectedOutput = resolvedOutput
                    selectedAction = action
                },
                onTrim = { resolvedOutput ->
                    selectedTask = null
                    selectedOutput = null
                    trimTaskId = task.id
                    trimOutputName = resolvedOutput.name
                    trimOutputUri = resolvedOutput.uri
                },
                sourceMetadata = gifMetadata,
                onStartGif = { config, outputs ->
                    viewModel.convert(
                        task,
                        outputs,
                        ConversionAction.MAKE_GIF,
                        config.applyTo(ConversionConfig(format = config.format.extension)),
                    )
                    selectedTask = null
                    selectedOutput = null
                },
                onGifSettingsOpened = { gifProbeRequested = true },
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
                    viewModel.convert(task, output, action, config)
                    selectedAction = null
                    selectedTask = null
                    selectedOutput = null
                },
            )
        }
    }

    deleteTarget?.let { task ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除下载记录") },
            text = { Text("只会删除应用内的记录，不会删除系统相册或 Downloads 中已导出的文件。已删除记录的本地文件不会自动重新加入媒体库。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(task.id)
                    deleteTarget = null
                }) { Text("删除记录") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}
