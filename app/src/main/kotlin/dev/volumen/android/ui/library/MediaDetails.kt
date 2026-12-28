package dev.volumen.android.ui.library

import android.net.Uri
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.filled.ContentCut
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.openDownload
import dev.volumen.android.ui.common.shareDownload
import dev.volumen.converter.MediaMetadata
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
    onTrim: (DownloadOutput) -> Unit = {},
    sourceMetadata: MediaMetadata? = null,
    onStartGif: (GifConversionConfig, List<DownloadOutput>) -> Unit = { _, _ -> },
    onGifSettingsOpened: () -> Unit = {},
    conversionRunning: Boolean = false,
) {
    val context = LocalContext.current
    MediaDetailsSheet(
        task = task,
        output = output,
        onDismiss = onDismiss,
        onConvert = onConvert,
        onTrim = onTrim,
        sourceMetadata = sourceMetadata,
        onStartGif = onStartGif,
        onGifSettingsOpened = onGifSettingsOpened,
        conversionRunning = conversionRunning,
        mediaLoader = { selectedTask, selectedOutput ->
            LibraryMediaResolver.inspect(context, selectedTask, selectedOutput)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaDetailsSheet(
    task: DownloadTask,
    output: DownloadOutput,
    onDismiss: () -> Unit,
    onConvert: (ConversionAction, DownloadOutput) -> Unit,
    mediaLoader: suspend (DownloadTask, DownloadOutput) -> LibraryMediaInfo?,
    onTrim: (DownloadOutput) -> Unit = {},
    sourceMetadata: MediaMetadata? = null,
    onStartGif: (GifConversionConfig, List<DownloadOutput>) -> Unit = { _, _ -> },
    onGifSettingsOpened: () -> Unit = {},
    conversionRunning: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = false,
        dragHandle = null,
    ) {
        // Metadata and image loading must not change the sheet's measured height. A short
        // loading frame otherwise becomes the anchor for the whole open animation, leaving
        // the sheet partially expanded even after its content grows.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .testTag(MEDIA_DETAILS_SHEET_TAG),
        ) {
            // A new media identity also gets a fresh media state and scroll position. In
            // particular, do not show the previous item's resolved output while the new
            // inspection is running.
            key(task.id, output.name, output.uri) {
                var media by remember { mutableStateOf<LibraryMediaInfo?>(null) }
                val scrollState = rememberScrollState()
                LaunchedEffect(task.id, output.name, output.uri) {
                    media = mediaLoader(task, output)
                }
                MediaDetailsSheetContent(
                    task = task,
                    output = output,
                    media = media,
                    scrollState = scrollState,
                    onConvert = onConvert,
                    onTrim = onTrim,
                    sourceMetadata = sourceMetadata,
                    onStartGif = onStartGif,
                    onGifSettingsOpened = onGifSettingsOpened,
                    conversionRunning = conversionRunning,
                )
            }
        }
    }
}

@Composable
private fun MediaDetailsSheetContent(
    task: DownloadTask,
    output: DownloadOutput,
    media: LibraryMediaInfo?,
    scrollState: ScrollState,
    onConvert: (ConversionAction, DownloadOutput) -> Unit,
    onTrim: (DownloadOutput) -> Unit,
    sourceMetadata: MediaMetadata?,
    onStartGif: (GifConversionConfig, List<DownloadOutput>) -> Unit,
    onGifSettingsOpened: () -> Unit,
    conversionRunning: Boolean,
) {
    val context = LocalContext.current
    val resolvedOutput = media?.output ?: output
    // While metadata is loading, avoid a main-thread ContentResolver.getType query; extension and
    // task kind are enough for the initial action list and are replaced by the resolved kind.
    val kind = media?.kind ?: remember(task.id, output.name, output.uri) {
        fallbackMediaKind(task, resolvedOutput)
    }
    val previewTask = task.copy(outputName = resolvedOutput.name, outputUri = resolvedOutput.uri)
    val previewModel = if (kind == MediaKind.IMAGE || kind == MediaKind.GIF) resolvedOutput.uri else task.request.thumbnail
    var showGifSettings by remember { mutableStateOf(false) }
    var gifConfig by remember { mutableStateOf(GifConversionConfig()) }
    var gifFieldsValid by remember { mutableStateOf(true) }
    val sequenceCandidates = remember(task.outputs, kind) {
        if (kind == MediaKind.IMAGE || kind == MediaKind.GALLERY) {
            task.outputs.filter { output ->
                output.name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp")
            }
        } else {
            emptyList()
        }
    }
    var sequenceSelection by remember(sequenceCandidates) {
        mutableStateOf(GifSequenceSelection(sequenceCandidates))
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MEDIA_DETAILS_SCROLL_TAG)
            .verticalScroll(scrollState)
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
                if (kind == MediaKind.VIDEO || kind == MediaKind.GIF) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("media-trim-action")
                            .clickable { onTrim(resolvedOutput) },
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.ContentCut, contentDescription = null)
                            Text("剪辑", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                actionsFor(kind).forEach { action ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !conversionRunning) {
                                if (action == ConversionAction.MAKE_GIF) {
                                    gifFieldsValid = true
                                    onGifSettingsOpened()
                                    showGifSettings = true
                                } else {
                                    onConvert(action, resolvedOutput)
                                }
                            },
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
                if (conversionRunning) {
                    Text(
                        "已有转换任务正在进行，请等待完成后再试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (showGifSettings) {
                    val selectedSequence = sequenceSelection.selectedOutputs()
                    val gifError = gifConfig.validationError(sourceMetadata)
                    Card(
                        modifier = Modifier.fillMaxWidth().testTag("gif-settings-card"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("动图高级设置", style = MaterialTheme.typography.titleMedium)
                            GifConversionConfigSection(
                                config = gifConfig,
                                onConfigChange = { gifConfig = it },
                                sourceMetadata = sourceMetadata,
                                sequenceOutputs = sequenceCandidates,
                                sequenceSelection = sequenceSelection,
                                onSequenceSelectionChange = { sequenceSelection = it },
                                onFieldValidityChange = { gifFieldsValid = it },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { showGifSettings = false }) { Text("收起") }
                                TextButton(
                                    enabled = !conversionRunning && gifError == null && gifFieldsValid &&
                                        (sequenceCandidates.size <= 1 || selectedSequence.isNotEmpty()),
                                    onClick = {
                                        val outputs = if (sequenceCandidates.size > 1) selectedSequence else listOf(resolvedOutput)
                                        onStartGif(gifConfig, outputs)
                                    },
                                ) { Text("开始制作") }
                            }
                            gifError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (!gifFieldsValid) {
                                Text("请修正标红的数值输入", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal const val MEDIA_DETAILS_SHEET_TAG = "media_details_sheet"
internal const val MEDIA_DETAILS_SCROLL_TAG = "media_details_scroll"

@Composable
fun ConversionConfigDialog(
    action: ConversionAction,
    kind: MediaKind,
    onDismiss: () -> Unit,
    onStart: (ConversionConfig) -> Unit,
    sourceMetadata: MediaMetadata? = null,
    conversionRunning: Boolean = false,
) {
    var format by remember(action, kind) { mutableStateOf(defaultFormat(action, kind)) }
    var quality by remember(action, kind) { mutableStateOf(80) }
    var gifConfig by remember(action, kind) { mutableStateOf(GifConversionConfig()) }
    var volume by remember(action, kind) { mutableStateOf(1f) }
    var fade by remember(action, kind) { mutableStateOf(0) }
    var gifFieldsValid by remember(action, kind) { mutableStateOf(true) }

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
                if (conversionRunning) {
                    Text(
                        "已有转换任务正在进行，请等待完成后再试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if ((action == ConversionAction.COMPRESS || action == ConversionAction.TRANSCODE) &&
                    kind != MediaKind.AUDIO
                ) {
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
                    GifConversionConfigSection(
                        config = gifConfig,
                        onConfigChange = { gifConfig = it },
                        sourceMetadata = sourceMetadata,
                        onFieldValidityChange = { gifFieldsValid = it },
                    )
                    gifConfig.validationError(sourceMetadata)?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                    if (!gifFieldsValid) {
                        Text("请修正标红的数值输入", color = MaterialTheme.colorScheme.error)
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
                    gifConfig.applyTo(
                        ConversionConfig(
                            format = if (action == ConversionAction.MAKE_GIF) gifConfig.format.extension else format,
                            qualityPreset = quality,
                            audioVolume = volume,
                            fadeSeconds = fade,
                        ),
                    ),
                )
            },
                enabled = !conversionRunning && (
                    action != ConversionAction.MAKE_GIF ||
                        (gifConfig.validationError(sourceMetadata) == null && gifFieldsValid)
                    ),
            ) { Text("开始") }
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

/** Pure extension-based fallback used before the asynchronous media inspection completes. */
private fun fallbackMediaKind(task: DownloadTask, output: DownloadOutput): MediaKind {
    val extension = output.name.substringAfterLast('.', "").lowercase().ifBlank {
        Uri.parse(output.uri).lastPathSegment.orEmpty()
            .substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase()
    }
    return when (extension) {
        "gif" -> MediaKind.GIF
        "jpg", "jpeg", "jpe", "jfif", "png", "apng", "webp", "bmp", "heic", "heif" -> MediaKind.IMAGE
        "m4a", "m4b", "mp3", "aac", "ogg", "oga", "opus", "flac", "wav", "mka", "weba" -> MediaKind.AUDIO
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "mpeg", "mpg", "3gp", "ts" -> MediaKind.VIDEO
        else -> task.request.mediaKind
    }
}
