package dev.volumen.android.ui.download

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import dev.volumen.model.FormatCategory
import dev.volumen.model.FormatChoice
import dev.volumen.model.FormatGroup
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaKind
import dev.volumen.model.isImage

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadScreen(viewModel: DownloadViewModel, onOpenTask: (String) -> Unit) {
    val url by viewModel.url.collectAsStateWithLifecycle()
    val media by viewModel.media.collectAsStateWithLifecycle()
    val formatGroups by viewModel.formatGroups.collectAsStateWithLifecycle()
    val selectedFormat by viewModel.selectedFormat.collectAsStateWithLifecycle()
    val selectedAudioFormat by viewModel.selectedAudioFormat.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val customExpanded by viewModel.customExpanded.collectAsStateWithLifecycle()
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
                    formatGroups = formatGroups,
                    selectedFormat = selectedFormat,
                    selectedAudioFormat = selectedAudioFormat,
                    selectedCategory = selectedCategory,
                    customExpanded = customExpanded,
                    enqueuing = enqueuing,
                    onCategory = viewModel::selectCategory,
                    onFormat = viewModel::selectFormat,
                    onAudioFormat = viewModel::selectAudioFormat,
                    onToggleCustom = viewModel::toggleCustomFormats,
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
                    TextButton(onClick = viewModel::clearFinished) { Text("清理") }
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
                    onOpenTask = onOpenTask,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaPreviewCard(
    info: MediaInfo,
    formatGroups: List<FormatGroup>,
    selectedFormat: FormatChoice?,
    selectedAudioFormat: FormatChoice?,
    selectedCategory: FormatCategory?,
    customExpanded: Boolean,
    enqueuing: Boolean,
    onCategory: (FormatCategory) -> Unit,
    onFormat: (FormatChoice) -> Unit,
    onAudioFormat: (FormatChoice) -> Unit,
    onToggleCustom: () -> Unit,
    onDownload: () -> Unit,
) {
    val imageMode = info.isImage || selectedFormat?.category == FormatCategory.IMAGE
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
            FormatSelectionSection(
                groups = formatGroups,
                selectedFormat = selectedFormat,
                selectedAudioFormat = selectedAudioFormat,
                selectedCategory = selectedCategory,
                customExpanded = customExpanded,
                onCategory = onCategory,
                onFormat = onFormat,
                onAudioFormat = onAudioFormat,
                onToggleCustom = onToggleCustom,
            )
            Button(onClick = onDownload, enabled = !enqueuing, modifier = Modifier.fillMaxWidth()) {
                if (enqueuing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Download, contentDescription = null)
                }
                Text(
                    when {
                        selectedFormat?.mediaKind == MediaKind.GALLERY -> "下载全部 ${info.items.size} 项"
                        selectedFormat?.mediaKind == MediaKind.GIF -> "下载 GIF"
                        selectedFormat?.needsAudio == true && selectedAudioFormat == null -> "下载无声视频"
                        imageMode -> "下载原图"
                        else -> "加入下载队列"
                    },
                )
            }
        }
    }
}

@Composable
internal fun FormatSelectionSection(
    groups: List<FormatGroup>,
    selectedFormat: FormatChoice?,
    selectedAudioFormat: FormatChoice?,
    selectedCategory: FormatCategory?,
    customExpanded: Boolean,
    onCategory: (FormatCategory) -> Unit,
    onFormat: (FormatChoice) -> Unit,
    onAudioFormat: (FormatChoice) -> Unit,
    onToggleCustom: () -> Unit,
) {
    if (groups.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.forEach { group ->
                FilterChip(
                    selected = selectedCategory == group.category,
                    onClick = { onCategory(group.category) },
                    label = { Text("${group.category.label} (${group.choices.size + group.customChoices.size})") },
                )
            }
        }
        val group = groups.firstOrNull { it.category == selectedCategory }
        group?.choices?.forEach { choice -> FormatChoiceRow(choice, selectedFormat?.id == choice.id, onFormat) }
        if (group != null && group.customChoices.isNotEmpty()) {
            TextButton(onClick = onToggleCustom) {
                Text(if (customExpanded) "收起自定义格式" else "自定义格式（${group.customChoices.size}）")
            }
            if (customExpanded) {
                group.customChoices.forEach { choice -> FormatChoiceRow(choice, selectedFormat?.id == choice.id, onFormat) }
                val audioGroup = groups.firstOrNull { it.category == FormatCategory.AUDIO }
                if (group.category == FormatCategory.VIDEO) {
                    Text("音轨", style = MaterialTheme.typography.labelLarge)
                    val audioChoices = audioGroup?.customChoices.orEmpty()
                    if (audioChoices.isEmpty()) {
                        Text(
                            if (selectedFormat?.needsAudio == true) "该来源未提供独立音轨，将下载无声视频" else "该来源未提供独立音轨",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        audioChoices.forEach { choice ->
                            FormatChoiceRow(choice, selectedAudioFormat?.id == choice.id, onAudioFormat)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormatChoiceRow(choice: FormatChoice, selected: Boolean, onSelect: (FormatChoice) -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
        modifier = Modifier.fillMaxWidth().clickable { onSelect(choice) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(choice.title, style = MaterialTheme.typography.bodyMedium)
                if (choice.subtitle.isNotBlank()) {
                    Text(
                        choice.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
    onOpenTask: (String) -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = task.status == DownloadStatus.COMPLETED) { onOpenTask(task.id) },
    ) {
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
            Text("暂无任务", fontWeight = FontWeight.SemiBold)
        }
    }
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
