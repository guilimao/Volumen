package dev.volumen.android.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.volumen.converter.AnimationCrop
import dev.volumen.converter.AnimationDither
import dev.volumen.converter.AnimationFormat
import dev.volumen.converter.AnimationLoopMode
import dev.volumen.converter.GifOptions
import dev.volumen.converter.MediaMetadata
import dev.volumen.model.DownloadOutput
import java.util.Locale

/** Validated GIF/animation settings owned by the media details UI. */
data class GifConversionConfig(
    val format: AnimationFormat = AnimationFormat.GIF,
    val fullRange: Boolean = true,
    val startSeconds: Double = 0.0,
    val durationSeconds: Double? = null,
    val nativeResolution: Boolean = true,
    val maxSize: Int = GifOptions.DEFAULT_GIF_MAX_SIZE,
    val width: Int? = null,
    val height: Int? = null,
    val exactDimensions: Boolean = false,
    val crop: AnimationCrop? = null,
    val nativeFrameRate: Boolean = true,
    val fps: Double = GifOptions.DEFAULT_GIF_FPS.toDouble(),
    val colors: Int = 256,
    val dither: AnimationDither = AnimationDither.BAYER,
    val loopMode: AnimationLoopMode = AnimationLoopMode.INFINITE,
    val loopCount: Int = 2,
    val speed: Double = 1.0,
    val frameDurationMillis: Long = 200,
) {
    init {
        require(startSeconds.isFinite() && startSeconds >= 0) { "GIF start must be non-negative" }
        require(durationSeconds == null || durationSeconds.isFinite() && durationSeconds > 0) {
            "GIF duration must be positive"
        }
        require(maxSize in 1..4_096) { "GIF size must be between 1 and 4096" }
        require(width == null || width in 1..4_096) { "GIF width must be between 1 and 4096" }
        require(height == null || height in 1..4_096) { "GIF height must be between 1 and 4096" }
        require(fps.isFinite() && fps in 1.0..240.0) { "GIF fps must be between 1 and 240" }
        require(colors in 2..256) { "GIF colors must be between 2 and 256" }
        require(speed.isFinite() && speed in 0.1..10.0) { "GIF speed must be between 0.1 and 10" }
        require(loopCount in 1..65_535) { "GIF loop count must be between 1 and 65535" }
        require(frameDurationMillis in 1..60_000) { "GIF frame duration must be between 1 and 60000 ms" }
        require(format != AnimationFormat.MP4 || loopMode != AnimationLoopMode.INFINITE) {
            "MP4 cannot loop infinitely"
        }
    }

    /**
     * Returns a user-facing error, or null when the settings can be applied. When [sourceMetadata]
     * is available, the crop rectangle and custom range are checked against the source dimensions
     * and duration so invalid values are blocked before FFmpeg is invoked.
     */
    fun validationError(sourceMetadata: MediaMetadata? = null): String? {
        val sourceDurationSeconds = sourceMetadata?.durationSeconds
        val customDurationSeconds = durationSeconds
        return when {
            !fullRange && durationSeconds == null -> "请填写自选时长"
            format == AnimationFormat.MP4 && loopMode == AnimationLoopMode.INFINITE -> "MP4 不支持无限循环"
            format == AnimationFormat.MP4 && loopMode == AnimationLoopMode.CUSTOM && loopCount > 300 ->
                "MP4 最多循环 300 次"
            format == AnimationFormat.MP4 && run {
                val dimensions = if (nativeResolution) emptyList() else listOfNotNull(width, height, maxSize)
                dimensions.any { it % 2 != 0 }
            } ->
                "MP4 宽高必须为偶数"
            format == AnimationFormat.MP4 && crop?.let { it.width % 2 != 0 || it.height % 2 != 0 } == true ->
                "MP4 裁剪宽高必须为偶数"
            crop != null && (crop.x < 0 || crop.y < 0 || crop.width <= 0 || crop.height <= 0) ->
                "裁剪区域必须为有效尺寸"
            crop != null && sourceMetadata == null -> "正在读取源尺寸，暂时无法使用裁剪"
            crop != null && sourceMetadata != null &&
                (crop.x.toLong() + crop.width.toLong() > sourceMetadata.width ||
                    crop.y.toLong() + crop.height.toLong() > sourceMetadata.height) ->
                "裁剪区域超出源尺寸（${sourceMetadata.width}×${sourceMetadata.height}）"
            !fullRange && sourceMetadata != null && !sourceMetadata.isStillImage &&
                sourceDurationSeconds != null && customDurationSeconds != null &&
                startSeconds + customDurationSeconds > sourceDurationSeconds + 0.1 ->
                "所选范围超出源时长"
            else -> null
        }
    }

    fun toGifOptions(): GifOptions = GifOptions(
        format = format,
        fps = fps.takeUnless { nativeFrameRate },
        maxWidth = (width ?: maxSize).takeUnless { nativeResolution },
        maxHeight = (height ?: maxSize).takeUnless { nativeResolution },
        colors = colors,
        frameDurationMillis = frameDurationMillis,
        startSeconds = startSeconds.takeUnless { fullRange },
        // Full-range renders ignore any hidden custom-range values that were entered earlier.
        durationSeconds = durationSeconds.takeUnless { fullRange },
        useNativeFrameRate = nativeFrameRate,
        useNativeResolution = nativeResolution,
        fallbackFps = fps.toInt().coerceIn(1, 240),
        crop = crop,
        dither = dither,
        loopMode = loopMode,
        loopCount = loopCount,
        speed = speed,
        exactDimensions = exactDimensions,
    )

    fun applyTo(config: ConversionConfig): ConversionConfig = config.copy(
        gifSeconds = durationSeconds ?: 3.0,
        gifWidth = width ?: maxSize,
        gifNativeResolution = nativeResolution,
        gifNativeFrameRate = nativeFrameRate,
        gifFps = fps.toInt(),
        gifConfig = this,
    )
}

fun ConversionConfig.asGifConfig(): GifConversionConfig = gifConfig ?: GifConversionConfig(
    fullRange = false,
    durationSeconds = gifSeconds,
    nativeResolution = gifNativeResolution,
    nativeFrameRate = gifNativeFrameRate,
    maxSize = gifWidth,
    fps = gifFps.toDouble(),
)

data class GifSequenceSelection(
    val orderedOutputs: List<DownloadOutput> = emptyList(),
    val selectedKeys: Set<String> = orderedOutputs.map(::gifOutputKey).toSet(),
) {
    fun selectedOutputs(): List<DownloadOutput> = orderedOutputs.filter { gifOutputKey(it) in selectedKeys }
}

fun gifOutputKey(output: DownloadOutput): String = "${output.name}\n${output.uri}"

/** Advanced animation section shared by the inline media-details panel and the legacy dialog. */
@Composable
fun GifConversionConfigSection(
    config: GifConversionConfig,
    onConfigChange: (GifConversionConfig) -> Unit,
    modifier: Modifier = Modifier,
    sourceMetadata: MediaMetadata? = null,
    sequenceOutputs: List<DownloadOutput> = emptyList(),
    sequenceSelection: GifSequenceSelection? = null,
    onSequenceSelectionChange: (GifSequenceSelection) -> Unit = {},
    onFieldValidityChange: (Boolean) -> Unit = {},
) {
    // Numeric text fields keep their raw text locally; invalid input is hoisted here so the
    // parent dialog/sheet can block Start instead of silently using the previous valid value.
    val fieldErrors = remember { mutableStateMapOf<String, Boolean>() }
    val reportFieldValidity: (String, Boolean) -> Unit = { label, invalid ->
        if (invalid) fieldErrors[label] = true else fieldErrors.remove(label)
    }
    LaunchedEffect(fieldErrors.isEmpty()) {
        onFieldValidityChange(fieldErrors.isEmpty())
    }
    Column(
        modifier = modifier.fillMaxWidth().testTag("gif-advanced-settings"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("输出格式", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(AnimationFormat.entries) { format ->
                FilterChip(
                    selected = config.format == format,
                    onClick = {
                        onConfigChange(
                            config.copy(
                                format = format,
                                loopMode = if (format == AnimationFormat.MP4 && config.loopMode == AnimationLoopMode.INFINITE) {
                                    AnimationLoopMode.ONCE
                                } else {
                                    config.loopMode
                                },
                            ),
                        )
                    },
                    label = { Text(format.extension.uppercase(Locale.US)) },
                )
            }
        }

        Text("片段范围", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = config.fullRange,
                    onClick = {
                        onConfigChange(
                            config.copy(fullRange = true, startSeconds = 0.0, durationSeconds = null),
                        )
                    },
                    label = { Text("完整渲染") },
                )
            }
            item {
                FilterChip(
                    selected = !config.fullRange,
                    onClick = { onConfigChange(config.copy(fullRange = false)) },
                    label = { Text("自选范围") },
                )
            }
        }
        if (config.fullRange) {
            Text(
                sourceMetadata?.durationSeconds?.let { "完整渲染 · 源时长 ${formatSeconds(it)}" }
                    ?: "完整渲染 · 使用源文件全部时长",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sourceMetadata?.isStillImage == true) {
                Text("静态图片没有完整时长，将按 3 秒生成。", style = MaterialTheme.typography.bodySmall)
            }
        } else {
            if (sourceMetadata?.isStillImage == true) {
                Text("静态图片没有时间轴，开始时间不适用。", style = MaterialTheme.typography.bodySmall)
            }
            DecimalField(
                label = "开始（秒）",
                value = config.startSeconds,
                valueRange = 0.0..86_400.0,
                onValueChange = { onConfigChange(config.copy(startSeconds = it)) },
                onValidityChange = { reportFieldValidity("开始（秒）", it) },
            )
            DecimalField(
                label = "时长（秒）",
                value = config.durationSeconds,
                valueRange = 0.001..86_400.0,
                onValueChange = { onConfigChange(config.copy(durationSeconds = it)) },
                onValidityChange = { reportFieldValidity("时长（秒）", it) },
            )
        }

        Text("尺寸", style = MaterialTheme.typography.labelLarge)
        LazyRow(
            modifier = Modifier.testTag("gif-size-options"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FilterChip(
                    selected = config.nativeResolution,
                    onClick = { onConfigChange(config.copy(nativeResolution = true)) },
                    label = { Text(sourceMetadata?.let { "原生分辨率（${it.resolutionLabel}）" } ?: "原生分辨率") },
                )
            }
            items(listOf(360, 480, 720, 1_080)) { value ->
                FilterChip(
                    selected = !config.nativeResolution && (config.width ?: config.maxSize) == value,
                    onClick = {
                        onConfigChange(
                            config.copy(
                                nativeResolution = false,
                                width = value,
                                height = value,
                                maxSize = value,
                            ),
                        )
                    },
                    label = { Text("${value}p") },
                )
            }
        }
        if (!config.nativeResolution) {
            IntegerField(
                label = "宽度",
                value = config.width ?: config.maxSize,
                valueRange = 1..4_096,
                onValueChange = { onConfigChange(config.copy(width = it)) },
                onValidityChange = { reportFieldValidity("宽度", it) },
            )
            IntegerField(
                label = "高度",
                value = config.height ?: config.maxSize,
                valueRange = 1..4_096,
                onValueChange = { onConfigChange(config.copy(height = it)) },
                onValidityChange = { reportFieldValidity("高度", it) },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = config.exactDimensions,
                    onCheckedChange = { onConfigChange(config.copy(exactDimensions = it)) },
                )
                Text(
                    "精确宽高（不保持比例）",
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Text("裁剪", style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 300.dp
            val cropToggle: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = config.crop != null,
                        enabled = sourceMetadata != null,
                        onCheckedChange = { enabled ->
                            sourceMetadata?.let { metadata ->
                                onConfigChange(
                                    config.copy(
                                        crop = if (enabled) {
                                            AnimationCrop(
                                                x = 0,
                                                y = 0,
                                                width = metadata.width.coerceIn(1, 16_384),
                                                height = metadata.height.coerceIn(1, 16_384),
                                            )
                                        } else {
                                            null
                                        },
                                    ),
                                )
                            }
                        },
                    )
                    Text("启用矩形裁剪")
                }
            }
            val useFullButton: @Composable () -> Unit = {
                TextButton(
                    enabled = sourceMetadata != null,
                    onClick = {
                        sourceMetadata?.let {
                            onConfigChange(config.copy(crop = AnimationCrop(0, 0, it.width, it.height)))
                        }
                    },
                ) { Text("使用完整画面") }
            }
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    cropToggle()
                    useFullButton()
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    cropToggle()
                    useFullButton()
                }
            }
        }
        if (sourceMetadata == null) {
            Text(
                "读取源尺寸后才能启用裁剪。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        config.crop?.let { crop ->
            IntegerField(
                "X",
                crop.x,
                0..16_384,
                onValidityChange = { reportFieldValidity("X", it) },
            ) { onConfigChange(config.copy(crop = crop.copy(x = it))) }
            IntegerField(
                "Y",
                crop.y,
                0..16_384,
                onValidityChange = { reportFieldValidity("Y", it) },
            ) { onConfigChange(config.copy(crop = crop.copy(y = it))) }
            IntegerField(
                "裁剪宽度",
                crop.width,
                1..16_384,
                onValidityChange = { reportFieldValidity("裁剪宽度", it) },
            ) { onConfigChange(config.copy(crop = crop.copy(width = it))) }
            IntegerField(
                "裁剪高度",
                crop.height,
                1..16_384,
                onValidityChange = { reportFieldValidity("裁剪高度", it) },
            ) { onConfigChange(config.copy(crop = crop.copy(height = it))) }
        }

        Text("帧率", style = MaterialTheme.typography.labelLarge)
        LazyRow(
            modifier = Modifier.testTag("gif-fps-options"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FilterChip(
                    selected = config.nativeFrameRate,
                    onClick = { onConfigChange(config.copy(nativeFrameRate = true)) },
                    label = { Text(nativeFrameRateLabel(config, sourceMetadata)) },
                )
            }
            items(listOf(10.0, 12.0, 15.0, 24.0, 25.0, 30.0, 60.0)) { value ->
                FilterChip(
                    selected = !config.nativeFrameRate && config.fps == value,
                    onClick = { onConfigChange(config.copy(nativeFrameRate = false, fps = value)) },
                    label = { Text("${formatFps(value)} fps") },
                )
            }
            item {
                FilterChip(
                    selected = !config.nativeFrameRate,
                    onClick = { onConfigChange(config.copy(nativeFrameRate = false)) },
                    label = { Text("手动") },
                )
            }
        }
        if (!config.nativeFrameRate) {
            DecimalField(
                label = "自定义帧率",
                value = config.fps,
                valueRange = 1.0..240.0,
                onValueChange = { onConfigChange(config.copy(fps = it)) },
                onValidityChange = { reportFieldValidity("自定义帧率", it) },
            )
        }

        Text("颜色数（GIF）", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf(16, 32, 64, 128, 256)) { value ->
                FilterChip(
                    selected = config.colors == value,
                    onClick = { onConfigChange(config.copy(colors = value)) },
                    label = { Text("$value 色") },
                )
            }
        }
        IntegerField(
            "自定义颜色数",
            config.colors,
            2..256,
            onValidityChange = { reportFieldValidity("自定义颜色数", it) },
        ) { onConfigChange(config.copy(colors = it)) }

        Text("抖动算法（GIF）", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(AnimationDither.entries) { dither ->
                FilterChip(
                    selected = config.dither == dither,
                    onClick = { onConfigChange(config.copy(dither = dither)) },
                    label = { Text(ditherLabel(dither)) },
                )
            }
        }

        Text("循环方式", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    enabled = config.format != AnimationFormat.MP4,
                    selected = config.loopMode == AnimationLoopMode.INFINITE,
                    onClick = { onConfigChange(config.copy(loopMode = AnimationLoopMode.INFINITE)) },
                    label = { Text("无限循环") },
                )
            }
            item {
                FilterChip(
                    selected = config.loopMode == AnimationLoopMode.ONCE,
                    onClick = { onConfigChange(config.copy(loopMode = AnimationLoopMode.ONCE)) },
                    label = { Text("播放一次") },
                )
            }
            item {
                FilterChip(
                    selected = config.loopMode == AnimationLoopMode.CUSTOM,
                    onClick = { onConfigChange(config.copy(loopMode = AnimationLoopMode.CUSTOM)) },
                    label = { Text("自定义次数") },
                )
            }
        }
        if (config.format == AnimationFormat.MP4) {
            Text("MP4 容器不支持无限循环；宽高与裁剪尺寸需为偶数，自定义次数会重复编码片段。", style = MaterialTheme.typography.bodySmall)
        }
        if (config.loopMode == AnimationLoopMode.CUSTOM) {
            IntegerField(
                "总播放次数",
                config.loopCount,
                1..65_535,
                onValidityChange = { reportFieldValidity("总播放次数", it) },
            ) {
                onConfigChange(config.copy(loopCount = it))
            }
        }

        Text("播放速度", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf(0.25, 0.5, 1.0, 1.5, 2.0, 4.0)) { value ->
                FilterChip(
                    selected = config.speed == value,
                    onClick = { onConfigChange(config.copy(speed = value)) },
                    label = { Text("${formatFps(value)}×") },
                )
            }
        }
        DecimalField(
            label = "自定义速度",
            value = config.speed,
            valueRange = 0.1..10.0,
            onValueChange = { onConfigChange(config.copy(speed = it)) },
            onValidityChange = { reportFieldValidity("自定义速度", it) },
        )

        if (sequenceOutputs.size > 1) {
            Text("图片序列（已选 ${sequenceSelection?.selectedOutputs()?.size ?: 0} 张）", style = MaterialTheme.typography.labelLarge)
            sequenceSelection?.let { selection ->
                selection.orderedOutputs.forEachIndexed { index, output ->
                    GifSequenceOutputRow(
                        output = output,
                        index = index,
                        lastIndex = selection.orderedOutputs.lastIndex,
                        checked = gifOutputKey(output) in selection.selectedKeys,
                        onCheckedChange = { checked ->
                            val selected = selection.selectedKeys.toMutableSet()
                            if (checked) selected += gifOutputKey(output) else selected -= gifOutputKey(output)
                            onSequenceSelectionChange(selection.copy(selectedKeys = selected))
                        },
                        onMoveUp = {
                            val reordered = selection.orderedOutputs.toMutableList()
                            reordered[index] = reordered[index - 1].also { reordered[index - 1] = reordered[index] }
                            onSequenceSelectionChange(selection.copy(orderedOutputs = reordered))
                        },
                        onMoveDown = {
                            val reordered = selection.orderedOutputs.toMutableList()
                            reordered[index] = reordered[index + 1].also { reordered[index + 1] = reordered[index] }
                            onSequenceSelectionChange(selection.copy(orderedOutputs = reordered))
                        },
                    )
                }
            }
            IntegerField(
                "每帧时长（毫秒）",
                config.frameDurationMillis.toInt(),
                1..60_000,
                onValidityChange = { reportFieldValidity("每帧时长（毫秒）", it) },
            ) {
                onConfigChange(config.copy(frameDurationMillis = it.toLong()))
            }
        }
    }
}

@Composable
private fun GifSequenceOutputRow(
    output: DownloadOutput,
    index: Int,
    lastIndex: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 340.dp
        if (stacked) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = checked, onCheckedChange = onCheckedChange)
                    Text(
                        output.name,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(enabled = index > 0, onClick = onMoveUp) { Text("上移") }
                    TextButton(enabled = index < lastIndex, onClick = onMoveDown) { Text("下移") }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = onCheckedChange)
                Text(
                    output.name,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(enabled = index > 0, onClick = onMoveUp) { Text("上移") }
                TextButton(enabled = index < lastIndex, onClick = onMoveDown) { Text("下移") }
            }
        }
    }
}

@Composable
private fun DecimalField(
    label: String,
    value: Double?,
    valueRange: ClosedFloatingPointRange<Double>,
    onValueChange: (Double) -> Unit,
    onValidityChange: (Boolean) -> Unit = {},
) {
    var text by remember(label) { mutableStateOf(value?.let(::formatInputNumber).orEmpty()) }
    var invalid by remember(label) { mutableStateOf(false) }
    DisposableEffect(label) {
        onDispose { onValidityChange(false) }
    }
    LaunchedEffect(invalid) {
        onValidityChange(invalid)
    }
    LaunchedEffect(value) {
        if (text.toDoubleOrNull() != value) text = value?.let(::formatInputNumber).orEmpty()
        invalid = false
    }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw
            val parsed = raw.toDoubleOrNull()
            invalid = parsed == null || parsed !in valueRange
            if (!invalid) onValueChange(requireNotNull(parsed))
        },
        label = { Text(label) },
        singleLine = true,
        isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun IntegerField(
    label: String,
    value: Int,
    valueRange: IntRange,
    onValidityChange: (Boolean) -> Unit = {},
    onValueChange: (Int) -> Unit,
) {
    var text by remember(label) { mutableStateOf(value.toString()) }
    var invalid by remember(label) { mutableStateOf(false) }
    DisposableEffect(label) {
        onDispose { onValidityChange(false) }
    }
    LaunchedEffect(invalid) {
        onValidityChange(invalid)
    }
    LaunchedEffect(value) {
        if (text.toIntOrNull() != value) text = value.toString()
        invalid = false
    }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw
            val parsed = raw.toIntOrNull()
            invalid = parsed == null || parsed !in valueRange
            if (!invalid) onValueChange(requireNotNull(parsed))
        },
        label = { Text(label) },
        singleLine = true,
        isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun nativeFrameRateLabel(config: GifConversionConfig, metadata: MediaMetadata?): String {
    val fps = metadata?.fps
    return when {
        metadata == null -> "原生帧率（回退 ${formatFps(config.fps)} fps）"
        metadata.isStillImage -> "原生帧率（静态图 ${formatFps(config.fps)} fps）"
        fps == null || fps !in 1.0..240.0 -> "原生帧率（回退 ${formatFps(config.fps)} fps）"
        else -> "原生帧率（${formatFps(fps)} fps）"
    }
}

private fun ditherLabel(dither: AnimationDither): String = when (dither) {
    AnimationDither.NONE -> "关闭"
    AnimationDither.BAYER -> "Bayer"
    AnimationDither.HECKBERT -> "Heckbert"
    AnimationDither.FLOYD_STEINBERG -> "Floyd–Steinberg"
    AnimationDither.SIERRA_2 -> "Sierra 2"
    AnimationDither.SIERRA_2_4A -> "Sierra 2.4A"
    AnimationDither.SIERRA_3 -> "Sierra 3"
    AnimationDither.BURKES -> "Burkes"
    AnimationDither.ATKINSON -> "Atkinson"
}

private fun formatInputNumber(value: Double): String =
    String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

private fun formatFps(value: Double): String = formatInputNumber(value)

private fun formatSeconds(value: Double): String = "${formatInputNumber(value)} 秒"
