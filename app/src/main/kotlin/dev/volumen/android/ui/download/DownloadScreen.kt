package dev.volumen.android.ui.download

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.volumen.android.SharedUrlRequest
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.formatDate
import dev.volumen.android.ui.common.formatEta
import dev.volumen.android.ui.common.listHorizontalPadding
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.FormatCategory
import dev.volumen.model.FormatChoice
import dev.volumen.model.FormatGroup
import dev.volumen.model.MediaItem
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaKind
import dev.volumen.model.isImage
import kotlinx.coroutines.launch

@Composable
fun DownloadScreen(
    viewModel: DownloadViewModel,
    onOpenTask: (String) -> Unit,
    sharedUrl: SharedUrlRequest? = null,
    onSharedUrlConsumed: () -> Unit = {},
) {
    val url by viewModel.url.collectAsStateWithLifecycle()
    val media by viewModel.media.collectAsStateWithLifecycle()
    val formatGroups by viewModel.formatGroups.collectAsStateWithLifecycle()
    val selectedFormat by viewModel.selectedFormat.collectAsStateWithLifecycle()
    val selectedAudioFormat by viewModel.selectedAudioFormat.collectAsStateWithLifecycle()
    val selectedImageIds by viewModel.selectedImageIds.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val customExpanded by viewModel.customExpanded.collectAsStateWithLifecycle()
    val inspecting by viewModel.inspecting.collectAsStateWithLifecycle()
    val enqueuing by viewModel.enqueuing.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val horizontalPadding = listHorizontalPadding()

    LaunchedEffect(sharedUrl) {
        val request = sharedUrl ?: return@LaunchedEffect
        viewModel.importUrl(request.url)
        onSharedUrlConsumed()
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 16.dp),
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
                    selectedImageIds = selectedImageIds,
                    selectedCategory = selectedCategory,
                    customExpanded = customExpanded,
                    enqueuing = enqueuing,
                    onCategory = viewModel::selectCategory,
                    onFormat = viewModel::selectFormat,
                    onAudioFormat = viewModel::selectAudioFormat,
                    onImageSelected = viewModel::setImageSelected,
                    onSelectAllImages = viewModel::setAllImagesSelected,
                    onToggleCustom = viewModel::toggleCustomFormats,
                    onDownload = viewModel::download,
                )
            }
        }

        item {
            DownloadQueueSection(viewModel = viewModel, onOpenTask = onOpenTask)
        }
    }
}

/**
 * Collects the task list in its own composable so per-second progress updates only recompose
 * the queue instead of the URL input and media preview above it.
 */
@Composable
private fun DownloadQueueSection(viewModel: DownloadViewModel, onOpenTask: (String) -> Unit) {
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("下载队列", style = MaterialTheme.typography.titleLarge)
            if (tasks.any { it.status == DownloadStatus.FAILED || it.status == DownloadStatus.CANCELLED }) {
                TextButton(onClick = viewModel::clearFinished) { Text("清理失败/取消") }
            }
        }
        if (tasks.isEmpty()) {
            EmptyQueue()
        } else {
            tasks.forEach { task ->
                key(task.id) {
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
}

@Composable
private fun MediaPreviewCard(
    info: MediaInfo,
    formatGroups: List<FormatGroup>,
    selectedFormat: FormatChoice?,
    selectedAudioFormat: FormatChoice?,
    selectedImageIds: Set<String>,
    selectedCategory: FormatCategory?,
    customExpanded: Boolean,
    enqueuing: Boolean,
    onCategory: (FormatCategory) -> Unit,
    onFormat: (FormatChoice) -> Unit,
    onAudioFormat: (FormatChoice) -> Unit,
    onImageSelected: (FormatChoice, Boolean) -> Unit,
    onSelectAllImages: (Boolean) -> Unit,
    onToggleCustom: () -> Unit,
    onDownload: () -> Unit,
) {
    val downloadCategory = selectedCategory ?: selectedFormat?.category
    val imageMode = when (downloadCategory) {
        FormatCategory.IMAGE -> true
        FormatCategory.VIDEO, FormatCategory.AUDIO -> false
        null -> info.isImage || selectedFormat?.category == FormatCategory.IMAGE
    }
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
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val previewWidth = if (maxWidth < 300.dp) 96.dp else 132.dp
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(previewWidth)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (previewModel != null) {
                            AsyncImage(
                                model = previewModel,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = if (imageMode) ContentScale.Fit else ContentScale.Crop,
                            )
                        } else {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        if (imageMode) Icons.Outlined.Image else Icons.Outlined.VideoLibrary,
                                        contentDescription = null,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            info.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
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
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            FormatSelectionSection(
                groups = formatGroups,
                selectedFormat = selectedFormat,
                selectedAudioFormat = selectedAudioFormat,
                selectedImageIds = selectedImageIds,
                imageItems = info.items,
                selectedCategory = selectedCategory,
                customExpanded = customExpanded,
                onCategory = onCategory,
                onFormat = onFormat,
                onAudioFormat = onAudioFormat,
                onImageSelected = onImageSelected,
                onSelectAllImages = onSelectAllImages,
                onToggleCustom = onToggleCustom,
            )
            Button(
                onClick = onDownload,
                enabled = !enqueuing && (downloadCategory != FormatCategory.IMAGE || selectedImageIds.isNotEmpty()),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (enqueuing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Download, contentDescription = null)
                }
                Text(
                    when {
                        downloadCategory == FormatCategory.IMAGE && selectedImageIds.isEmpty() -> "请选择图像"
                        downloadCategory == FormatCategory.IMAGE && selectedImageIds.size > 1 -> "下载已选 ${selectedImageIds.size} 张图像"
                        downloadCategory == FormatCategory.IMAGE && selectedFormat?.mediaKind == MediaKind.GIF -> "下载 GIF"
                        downloadCategory == FormatCategory.IMAGE -> "下载原图"
                        selectedFormat?.needsAudio == true && selectedAudioFormat == null -> "下载无声视频"
                        else -> "加入下载队列"
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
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
    onImageSelected: (FormatChoice, Boolean) -> Unit = { _, _ -> },
    onSelectAllImages: (Boolean) -> Unit = {},
    selectedImageIds: Set<String> = emptySet(),
    imageItems: List<MediaItem> = emptyList(),
) {
    if (groups.isEmpty()) return
    val categories = remember(groups) { groups.map { it.category }.distinct() }
    val groupsByCategory = remember(groups) { groups.associateBy { it.category } }
    val imageItemsById = remember(imageItems) { imageItems.associateBy { it.id } }
    val initialPage = categories.indexOf(selectedCategory).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { categories.size })
    val currentCategory by rememberUpdatedState(selectedCategory)
    val coroutineScope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val maxPagerHeight = (configuration.screenHeightDp.dp * 0.45f).coerceIn(120.dp, 420.dp)

    LaunchedEffect(pagerState, categories, currentCategory) {
        val targetPage = categories.indexOf(currentCategory).coerceAtLeast(0)
        if (pagerState.currentPage != targetPage) {
            pagerState.scrollToPage(targetPage)
        }
    }
    LaunchedEffect(pagerState, categories) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            val category = categories.getOrNull(page)
            if (category != null && category != currentCategory) {
                onCategory(category)
            }
        }
    }
    val activeCategory = categories.getOrNull(pagerState.currentPage)
    val pagerHeight by animateDpAsState(
        targetValue = formatPagerHeight(
            category = activeCategory,
            group = activeCategory?.let(groupsByCategory::get),
            audioGroup = groupsByCategory[FormatCategory.AUDIO],
            customExpanded = customExpanded,
            maxHeight = maxPagerHeight,
        ),
        label = "format-pager-height",
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryScrollableTabRow(
            selectedTabIndex = pagerState.currentPage,
            edgePadding = 0.dp,
        ) {
            categories.forEachIndexed { index, category ->
                val group = groupsByCategory[category]
                Tab(
                    selected = pagerState.currentPage == index,
                    onClick = { coroutineScope.launch { pagerState.animateScrollToPage(index) } },
                    text = {
                        Text(
                            "${category.label} (${group?.choices.orEmpty().size + group?.customChoices.orEmpty().size})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .height(pagerHeight)
                .testTag("format-pager"),
        ) { page ->
            val category = categories.getOrNull(page)
            val group = category?.let { groupsByCategory[it] }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (category) {
                    FormatCategory.IMAGE -> {
                        val choices = group?.choices.orEmpty()
                        val selectedCount = choices.count { it.id in selectedImageIds }
                        item(key = "image-selection-header") {
                            ImageSelectionHeader(
                                selectedCount = selectedCount,
                                totalCount = choices.size,
                                onSelectAll = { onSelectAllImages(selectedCount != choices.size) },
                            )
                        }
                        items(choices, key = { it.id }) { choice ->
                            ImageChoiceRow(
                                choice = choice,
                                item = imageItemsById[choice.mediaItemId],
                                selected = choice.id in selectedImageIds,
                                onSelect = { selected -> onImageSelected(choice, selected) },
                            )
                        }
                    }
                    FormatCategory.VIDEO -> {
                        formatGroupItems(group, selectedFormat, customExpanded, onFormat, onToggleCustom)
                        if (group != null && group.customChoices.isNotEmpty() && customExpanded) {
                            val audioGroup = groupsByCategory[FormatCategory.AUDIO]
                            val audioChoices = audioGroup?.customChoices.orEmpty()
                            item(key = "audio-track-header") {
                                Text("音轨", style = MaterialTheme.typography.labelLarge)
                            }
                            if (audioChoices.isEmpty()) {
                                item(key = "audio-track-empty") {
                                    Text(
                                        if (selectedFormat?.needsAudio == true) "该来源未提供独立音轨，将下载无声视频" else "该来源未提供独立音轨",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                items(audioChoices, key = { "audio:${it.id}" }) { choice ->
                                    FormatChoiceRow(
                                        choice = choice,
                                        selected = selectedAudioFormat?.id == choice.id,
                                        onSelect = onAudioFormat,
                                        tagPrefix = "audio-track",
                                    )
                                }
                            }
                        }
                    }
                    FormatCategory.AUDIO -> {
                        formatGroupItems(group, selectedFormat, customExpanded, onFormat, onToggleCustom)
                    }
                    null -> Unit
                }
            }
        }
    }
}

private fun formatPagerHeight(
    category: FormatCategory?,
    group: FormatGroup?,
    audioGroup: FormatGroup?,
    customExpanded: Boolean,
    maxHeight: Dp,
): Dp {
    val rowHeight = 80.dp
    val spacing = 8.dp
    val choices = group?.choices.orEmpty()
    val customChoices = group?.customChoices.orEmpty()
    val audioChoices = audioGroup?.customChoices.orEmpty()
    val contentHeight = when (category) {
        FormatCategory.IMAGE -> {
            48.dp + rowHeight * choices.size + spacing * (choices.size - 1).coerceAtLeast(0)
        }
        FormatCategory.VIDEO -> {
            val base = rowHeight * choices.size + spacing * (choices.size - 1).coerceAtLeast(0)
            val custom = if (customChoices.isNotEmpty()) {
                48.dp + if (customExpanded) {
                    rowHeight * customChoices.size + spacing * (customChoices.size - 1) + spacing
                } else {
                    0.dp
                }
            } else {
                0.dp
            }
            val audio = if (customExpanded && customChoices.isNotEmpty()) {
                24.dp + if (audioChoices.isEmpty()) {
                    40.dp
                } else {
                    rowHeight * audioChoices.size + spacing * (audioChoices.size - 1)
                }
            } else {
                0.dp
            }
            base + custom + audio
        }
        FormatCategory.AUDIO -> {
            val base = rowHeight * choices.size + spacing * (choices.size - 1).coerceAtLeast(0)
            val custom = if (customChoices.isNotEmpty()) {
                48.dp + if (customExpanded) {
                    rowHeight * customChoices.size + spacing * (customChoices.size - 1) + spacing
                } else {
                    0.dp
                }
            } else {
                0.dp
            }
            base + custom
        }
        null -> 120.dp
    }
    return (contentHeight + 16.dp).coerceIn(120.dp, maxHeight)
}

private fun LazyListScope.formatGroupItems(
    group: FormatGroup?,
    selectedFormat: FormatChoice?,
    customExpanded: Boolean,
    onFormat: (FormatChoice) -> Unit,
    onToggleCustom: () -> Unit,
) {
    val choices = group?.choices.orEmpty()
    items(choices, key = { it.id }) { choice ->
        FormatChoiceRow(choice, selectedFormat?.id == choice.id, onFormat)
    }
    val customChoices = group?.customChoices.orEmpty()
    if (customChoices.isNotEmpty()) {
        item(key = "custom-formats-toggle") {
            TextButton(onClick = onToggleCustom) {
                Text(if (customExpanded) "收起自定义格式" else "自定义格式（${customChoices.size}）")
            }
        }
        if (customExpanded) {
            items(customChoices, key = { it.id }) { choice ->
                FormatChoiceRow(choice, selectedFormat?.id == choice.id, onFormat)
            }
        }
    }
}

@Composable
private fun ImageSelectionHeader(selectedCount: Int, totalCount: Int, onSelectAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("已选 $selectedCount / $totalCount 项", style = MaterialTheme.typography.labelLarge)
        if (totalCount > 1) {
            TextButton(onClick = onSelectAll) {
                Text(if (selectedCount == totalCount) "取消全选" else "全选")
            }
        }
    }
}

@Composable
private fun ImageChoiceRow(
    choice: FormatChoice,
    item: MediaItem?,
    selected: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("image-choice:${choice.id}")
            .clickable { onSelect(!selected) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = selected, onCheckedChange = null)
            val preview = item?.thumbnail ?: choice.directUrl
            if (preview != null) {
                AsyncImage(
                    model = preview,
                    contentDescription = choice.title,
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    choice.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (choice.subtitle.isNotBlank()) {
                    Text(
                        choice.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun FormatChoiceRow(
    choice: FormatChoice,
    selected: Boolean,
    onSelect: (FormatChoice) -> Unit,
    tagPrefix: String = "format-choice",
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("$tagPrefix:${choice.id}")
            .clickable { onSelect(choice) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    choice.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (choice.subtitle.isNotBlank()) {
                    Text(
                        choice.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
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
