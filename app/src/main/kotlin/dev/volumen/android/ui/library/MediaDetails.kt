package dev.volumen.android.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.openDownload
import dev.volumen.android.ui.common.shareDownload
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaDetailsSheet(
    task: DownloadTask,
    output: DownloadOutput,
    onDismiss: () -> Unit,
    onConvert: (ConversionAction, DownloadOutput) -> Unit,
) {
    val context = LocalContext.current
    val media by produceState<LibraryMediaInfo?>(
        initialValue = null,
        key1 = task.id,
        key2 = output.name,
        key3 = output.uri,
    ) {
        value = LibraryMediaResolver.inspect(context, task, output)
    }
    val resolvedOutput = media?.output ?: output
    val kind = media?.kind ?: LibraryMediaResolver.mediaKind(context, task, resolvedOutput)
    val previewTask = task.copy(outputName = resolvedOutput.name, outputUri = resolvedOutput.uri)
    val previewModel = if (kind == MediaKind.IMAGE || kind == MediaKind.GIF) resolvedOutput.uri else task.request.thumbnail
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(output.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(kind.label, task.progress.totalBytes?.let(::formatBytes)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                media == null -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                media?.exists == false -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            "文件不存在",
                            modifier = Modifier.padding(14.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                else -> {
                    if (previewModel != null) {
                        AsyncImage(
                            model = previewModel,
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.VideoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(56.dp),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { openDownload(context, previewTask) }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("打开")
                        }
                        TextButton(onClick = { shareDownload(context, previewTask) }) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("分享")
                        }
                    }
                    actionsFor(kind).forEach { action ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onConvert(action, resolvedOutput) },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(action.icon(), contentDescription = null)
                                Text(action.label, style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ConversionConfigDialog(
    action: ConversionAction,
    kind: MediaKind,
    onDismiss: () -> Unit,
    onStart: (ConversionConfig) -> Unit,
) {
    var format by remember(action, kind) { mutableStateOf(defaultFormat(action, kind)) }
    var quality by remember(action, kind) { mutableStateOf(80) }
    var gifSeconds by remember(action, kind) { mutableStateOf(3.0) }
    var gifWidth by remember(action, kind) { mutableStateOf(480) }
    var volume by remember(action, kind) { mutableStateOf(1f) }
    var fade by remember(action, kind) { mutableStateOf(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${action.label} · ${kind.label}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (action != ConversionAction.MAKE_GIF) {
                    Text("输出格式", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(formatsFor(action, kind)) { value ->
                            FilterChip(
                                selected = format == value,
                                onClick = { format = value },
                                label = { Text(value.uppercase()) },
                            )
                        }
                    }
                }
                if (action == ConversionAction.COMPRESS || action == ConversionAction.TRANSCODE) {
                    Text("质量", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(90 to "高质量", 80 to "均衡", 60 to "小体积")) { (value, label) ->
                            FilterChip(
                                selected = quality == value,
                                onClick = { quality = value },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                if (action == ConversionAction.MAKE_GIF) {
                    Text("时长", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(2.0, 4.0, 6.0)) { value ->
                            FilterChip(
                                selected = gifSeconds == value,
                                onClick = { gifSeconds = value },
                                label = { Text("${value.toInt()} 秒") },
                            )
                        }
                    }
                    Text("尺寸", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(360, 480, 720)) { value ->
                            FilterChip(
                                selected = gifWidth == value,
                                onClick = { gifWidth = value },
                                label = { Text("${value}p") },
                            )
                        }
                    }
                }
                if (action == ConversionAction.ADJUST_AUDIO) {
                    Text("音量", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(0.5f to "50%", 1f to "100%", 1.5f to "150%")) { (value, label) ->
                            FilterChip(
                                selected = volume == value,
                                onClick = { volume = value },
                                label = { Text(label) },
                            )
                        }
                    }
                    Text("淡入淡出", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(0, 2, 5)) { value ->
                            FilterChip(
                                selected = fade == value,
                                onClick = { fade = value },
                                label = { Text(if (value == 0) "关闭" else "$value 秒") },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onStart(
                    ConversionConfig(
                        format = format,
                        qualityPreset = quality,
                        gifSeconds = gifSeconds,
                        gifWidth = gifWidth,
                        audioVolume = volume,
                        fadeSeconds = fade,
                    ),
                )
            }) { Text("开始") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun actionsFor(kind: MediaKind): List<ConversionAction> = when (kind) {
    MediaKind.IMAGE -> listOf(ConversionAction.COMPRESS, ConversionAction.TRANSCODE, ConversionAction.MAKE_GIF)
    MediaKind.VIDEO -> ConversionAction.entries
    MediaKind.AUDIO -> listOf(ConversionAction.COMPRESS, ConversionAction.TRANSCODE, ConversionAction.ADJUST_AUDIO)
    MediaKind.GIF, MediaKind.GALLERY -> listOf(ConversionAction.COMPRESS, ConversionAction.TRANSCODE, ConversionAction.MAKE_GIF)
}

private fun defaultFormat(action: ConversionAction, kind: MediaKind): String = when (action) {
    ConversionAction.MAKE_GIF -> "gif"
    ConversionAction.ADJUST_AUDIO -> "m4a"
    ConversionAction.COMPRESS -> when (kind) {
        MediaKind.IMAGE, MediaKind.GIF, MediaKind.GALLERY -> "jpg"
        MediaKind.AUDIO -> "m4a"
        else -> "mp4"
    }
    ConversionAction.TRANSCODE -> when (kind) {
        MediaKind.IMAGE, MediaKind.GIF, MediaKind.GALLERY -> "png"
        MediaKind.AUDIO -> "m4a"
        else -> "mp4"
    }
}

private fun formatsFor(action: ConversionAction, kind: MediaKind): List<String> = when (action) {
    ConversionAction.MAKE_GIF -> listOf("gif")
    ConversionAction.ADJUST_AUDIO -> listOf("m4a")
    ConversionAction.COMPRESS -> when (kind) {
        MediaKind.IMAGE, MediaKind.GIF, MediaKind.GALLERY -> listOf("jpg", "png")
        MediaKind.AUDIO -> listOf("m4a")
        else -> listOf("mp4")
    }
    ConversionAction.TRANSCODE -> when (kind) {
        MediaKind.IMAGE, MediaKind.GIF, MediaKind.GALLERY -> listOf("png", "jpg")
        MediaKind.AUDIO -> listOf("m4a")
        else -> listOf("mp4")
    }
}

private fun ConversionAction.icon() = when (this) {
    ConversionAction.COMPRESS -> Icons.Default.Compress
    ConversionAction.TRANSCODE -> Icons.Default.SwapHoriz
    ConversionAction.MAKE_GIF -> Icons.Default.Gif
    ConversionAction.ADJUST_AUDIO -> Icons.Default.VolumeUp
}

private val MediaKind.label: String
    get() = when (this) {
        MediaKind.IMAGE, MediaKind.GIF, MediaKind.GALLERY -> "图像"
        MediaKind.VIDEO -> "视频"
        MediaKind.AUDIO -> "音频"
    }
