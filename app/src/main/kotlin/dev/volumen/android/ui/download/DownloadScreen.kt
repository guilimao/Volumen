package dev.volumen.android.ui.download

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.formatDate
import dev.volumen.android.ui.common.formatEta
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaFormat
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaKind
import dev.volumen.model.QualityMode
import dev.volumen.model.isImage

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadScreen(viewModel: DownloadViewModel) {
    val url by viewModel.url.collectAsStateWithLifecycle()
    val media by viewModel.media.collectAsStateWithLifecycle()
    val quality by viewModel.quality.collectAsStateWithLifecycle()
    val inspecting by viewModel.inspecting.collectAsStateWithLifecycle()
    val enqueuing by viewModel.enqueuing.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ElevatedCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("粘贴媒体链接", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = url,
                        onValueChange = viewModel::setUrl,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("https://") },
                        leadingIcon = { Icon(Icons.Default.Link, contentDescription = null) },
                        trailingIcon = {
                            IconButton(onClick = {
                                clipboard.getText()?.text?.let(viewModel::setUrl)
                            }) {
                                Icon(Icons.Default.ContentPaste, contentDescription = "粘贴")
                            }
                        },
                        supportingText = { Text("支持 yt-dlp 所列平台；请仅下载你有权使用的内容。") },
                    )
                    Button(
                        onClick = { viewModel.inspect() },
                        enabled = url.isNotBlank() && !inspecting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (inspecting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Link, contentDescription = null)
                        }
                        Text(if (inspecting) "正在读取媒体信息…" else "读取媒体信息")
                    }
                }
            }
        }

        error?.let { message ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(
                        message,
                        modifier = Modifier.padding(14.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }

        media?.let { info ->
            item {
                MediaPreviewCard(
                    info = info,
                    quality = quality,
                    enqueuing = enqueuing,
                    onQuality = viewModel::selectQuality,
                    onDownload = viewModel::download,
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("下载队列", style = MaterialTheme.typography.titleLarge)
                if (tasks.any { it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.FAILED || it.status == DownloadStatus.CANCELLED }) {
                    TextButton(onClick = viewModel::clearFinished) { Text("清理已结束") }
                }
            }
        }

        if (tasks.isEmpty()) {
            item { EmptyQueue() }
        } else {
            items(tasks, key = { it.id }) { task ->
                DownloadTaskCard(
                    task = task,
                    onPause = viewModel::pause,
                    onResume = viewModel::resume,
                    onCancel = viewModel::cancel,
                    onRetry = viewModel::retry,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaPreviewCard(
    info: MediaInfo,
    quality: QualityMode,
    enqueuing: Boolean,
    onQuality: (QualityMode) -> Unit,
    onDownload: () -> Unit,
) {
    var showFormats by remember { mutableStateOf(false) }
    val imageMode = info.isImage
    val previewModel = if (imageMode) {
        info.directUrl ?: info.items.firstOrNull()?.url ?: info.thumbnail
    } else {
        info.thumbnail
    }
    ElevatedCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    modifier = Modifier
                        .size(width = 132.dp, height = 84.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .let { it },
                    contentAlignment = Alignment.Center,
                ) {
                    if (previewModel != null) {
                        AsyncImage(
                            model = previewModel,
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                            contentScale = if (imageMode) ContentScale.Fit else ContentScale.Crop,
                        )
                    } else {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                            Icon(
                                if (imageMode) Icons.Outlined.Image else Icons.Outlined.VideoLibrary,
                                contentDescription = null,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(info.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            info.engine,
                            info.extractor,
                            info.uploader,
                            info.durationSeconds?.let(::formatDuration),
                            if (imageMode) mediaKindLabel(info) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (imageMode) {
                Text(
                    when (info.kind) {
                        MediaKind.GALLERY -> "图集共 ${info.items.size} 项，将按原始顺序下载"
                        MediaKind.GIF -> "GIF 动图 · 保留原始动画"
                        else -> "原始图片 · ${info.extension?.uppercase() ?: "IMAGE"}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text("下载质量", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QualityMode.entries.forEach { mode ->
                        FilterChip(
                            selected = quality == mode,
                            onClick = { onQuality(mode) },
                            label = { Text(qualityLabel(mode)) },
                        )
                    }
                }
            }
            if (!imageMode && info.formats.isNotEmpty()) {
                TextButton(onClick = { showFormats = !showFormats }) {
                    Text(if (showFormats) "收起可用格式" else "查看可用格式（${info.formats.size}）")
                }
            }
            if (showFormats && !imageMode) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    info.formats.take(12).forEach { format -> FormatRow(format) }
                }
            }
            Button(onClick = onDownload, enabled = !enqueuing, modifier = Modifier.fillMaxWidth()) {
                if (enqueuing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Download, contentDescription = null)
                }
                Text(
                    when {
                        info.kind == MediaKind.GALLERY -> "下载全部 ${info.items.size} 项"
                        info.kind == MediaKind.GIF -> "下载 GIF"
                        imageMode -> "下载原图"
                        else -> "加入下载队列"
                    },
                )
            }
        }
    }
}

@Composable
private fun FormatRow(format: MediaFormat) {
    val video = listOfNotNull(format.height?.let { "${it}p" }, format.videoCodec).joinToString(" · ")
    val audio = format.audioCodec
    val size = format.sizeBytes?.let(::formatBytes)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                listOfNotNull(video.ifBlank { null }, audio, format.extension.uppercase()).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            size?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    task.request.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                StatusChip(task.status)
            }
            Text(
                "${task.request.formatLabel} · ${formatDate(task.createdAtEpochMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) {
                val fraction = task.progress.fraction
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    buildString {
                        append(formatBytes(task.progress.downloadedBytes))
                        task.progress.totalBytes?.let { append(" / ${formatBytes(it)}") }
                        task.progress.speedBytesPerSecond?.takeIf { it > 0 }?.let {
                            append(" · ${formatBytes(it.toLong())}/s")
                        }
                        task.progress.etaSeconds?.takeIf { it > 0 }?.let { append(" · ${formatEta(it)}") }
                        val itemCount = task.progress.fragmentCount
                        if (itemCount != null && itemCount > 1) {
                            append(" · ${task.progress.fragmentIndex ?: 0}/$itemCount 个文件")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            task.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 4)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (task.status) {
                    DownloadStatus.RUNNING -> {
                        TextButton(onClick = { onPause(task.id) }) {
                            Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text("暂停")
                        }
                    }
                    DownloadStatus.PAUSED, DownloadStatus.CANCELLED, DownloadStatus.FAILED -> {
                        TextButton(onClick = { onRetry(task.id) }) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(if (task.status == DownloadStatus.FAILED) "重试" else "继续")
                        }
                    }
                    else -> Unit
                }
                if (task.status in listOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.FAILED, DownloadStatus.CANCELLED)) {
                    TextButton(onClick = { onCancel(task.id) }) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("取消")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(status: DownloadStatus) {
    val (label, container, content) = when (status) {
        DownloadStatus.QUEUED -> Triple("等待中", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        DownloadStatus.RUNNING -> Triple("下载中", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        DownloadStatus.COMPLETED -> Triple("已完成", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        DownloadStatus.FAILED -> Triple("失败", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        DownloadStatus.PAUSED -> Triple("已暂停", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
        DownloadStatus.CANCELLED -> Triple("已取消", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Surface(shape = RoundedCornerShape(50), color = container) {
        Text(label, modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = content)
    }
}

@Composable
private fun EmptyQueue() {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(36.dp))
            Text("队列还是空的", fontWeight = FontWeight.SemiBold)
            Text("读取媒体信息后，选择质量并加入队列。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun qualityLabel(mode: QualityMode): String = when (mode) {
    QualityMode.COMPATIBLE -> "兼容 MP4"
    QualityMode.BEST -> "最佳画质"
    QualityMode.AUDIO_ORIGINAL -> "原始音频"
    QualityMode.AUDIO_M4A -> "音频 M4A"
}

private fun mediaKindLabel(info: MediaInfo): String = when (info.kind) {
    MediaKind.GALLERY -> "${info.items.size} 项"
    MediaKind.GIF -> "GIF"
    MediaKind.IMAGE -> "图片"
    MediaKind.AUDIO -> "音频"
    MediaKind.VIDEO -> "视频"
}

private fun formatDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val minutes = total / 60
    val remaining = total % 60
    return if (minutes >= 60) "%d:%02d:%02d".format(minutes / 60, minutes % 60, remaining) else "%d:%02d".format(minutes, remaining)
}
