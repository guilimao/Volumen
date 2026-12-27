package dev.volumen.android.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.volumen.converter.GifOptions
import dev.volumen.converter.MediaMetadata
import java.util.Locale

/** UI-owned GIF settings. Native options remain the default for both images and videos. */
data class GifConversionConfig(
    val durationSeconds: Double = 3.0,
    val nativeResolution: Boolean = true,
    val nativeFrameRate: Boolean = true,
    val maxSize: Int = GifOptions.DEFAULT_GIF_MAX_SIZE,
    val fps: Int = GifOptions.DEFAULT_GIF_FPS,
) {
    init {
        require(durationSeconds.isFinite() && durationSeconds > 0) { "GIF duration must be positive" }
        require(maxSize in 1..4_096) { "GIF size must be between 1 and 4096" }
        require(fps in 1..60) { "GIF fps must be between 1 and 60" }
    }

    fun toGifOptions(): GifOptions = GifOptions(
        fps = fps.takeUnless { nativeFrameRate },
        maxWidth = maxSize.takeUnless { nativeResolution },
        maxHeight = maxSize.takeUnless { nativeResolution },
        durationSeconds = durationSeconds,
        fallbackFps = fps,
    )

    fun applyTo(config: ConversionConfig): ConversionConfig = config.copy(
        gifSeconds = durationSeconds,
        gifWidth = maxSize,
        gifNativeResolution = nativeResolution,
        gifNativeFrameRate = nativeFrameRate,
        gifFps = fps,
    )
}

fun ConversionConfig.asGifConfig(): GifConversionConfig = GifConversionConfig(
    durationSeconds = gifSeconds,
    nativeResolution = gifNativeResolution,
    nativeFrameRate = gifNativeFrameRate,
    maxSize = gifWidth,
    fps = gifFps,
)

/** Drop-in GIF section for ConversionConfigDialog; the caller owns the state. */
@Composable
fun GifConversionConfigSection(
    config: GifConversionConfig,
    onConfigChange: (GifConversionConfig) -> Unit,
    modifier: Modifier = Modifier,
    sourceMetadata: MediaMetadata? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("时长", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf(1.0, 2.0, 3.0, 4.0, 6.0)) { value ->
                FilterChip(
                    selected = config.durationSeconds == value,
                    onClick = { onConfigChange(config.copy(durationSeconds = value)) },
                    label = { Text("${value.toInt()} 秒") },
                )
            }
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
                    label = {
                        Text(sourceMetadata?.let { "原生分辨率（${it.resolutionLabel}）" } ?: "原生分辨率")
                    },
                )
            }
            items(listOf(360, 480, 720)) { value ->
                FilterChip(
                    selected = !config.nativeResolution && config.maxSize == value,
                    onClick = { onConfigChange(config.copy(nativeResolution = false, maxSize = value)) },
                    label = { Text("${value}p") },
                )
            }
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
            items(listOf(10, 15, 24, 30)) { value ->
                FilterChip(
                    selected = !config.nativeFrameRate && config.fps == value,
                    onClick = { onConfigChange(config.copy(nativeFrameRate = false, fps = value)) },
                    label = { Text("$value fps") },
                )
            }
        }
    }
}

private fun nativeFrameRateLabel(config: GifConversionConfig, metadata: MediaMetadata?): String {
    val fps = metadata?.fps
    return when {
        metadata == null -> "原生帧率（回退 ${config.fps} fps）"
        metadata.isStillImage -> "原生帧率（静态图 ${config.fps} fps）"
        fps == null || fps !in 1.0..60.0 -> "原生帧率（回退 ${config.fps} fps）"
        else -> "原生帧率（${formatFps(fps)} fps）"
    }
}

private fun formatFps(fps: Double): String =
    String.format(Locale.US, "%.3f", fps).trimEnd('0').trimEnd('.')
