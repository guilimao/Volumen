package dev.volumen.android.ui.library

import android.graphics.Bitmap
import android.graphics.Canvas
import dev.volumen.converter.ConversionCancellation
import dev.volumen.converter.ConversionException
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.droidsonroids.gif.GifDrawable

internal data class GifTrimFrame(
    val file: File,
    val durationMillis: Long,
)

internal data class GifTrimFrames(
    val frames: List<GifTrimFrame>,
    val averageFps: Int,
)

/** Maps one source-frame overlap using cumulative segment boundaries, avoiding per-frame round drift. */
internal fun gifFrameOutputRange(
    segment: TrimSegment,
    segmentOutputStartMs: Long,
    overlapStartMs: Long,
    overlapEndMs: Long,
): LongRange? {
    val startMs = segmentOutputStartMs + (
        (overlapStartMs - segment.sourceStartMs).toDouble() / segment.speed
        ).roundToLong()
    val endMs = if (overlapEndMs == segment.sourceEndMs) {
        segmentOutputStartMs + segment.outputDurationMs
    } else {
        segmentOutputStartMs + (
            (overlapEndMs - segment.sourceStartMs).toDouble() / segment.speed
            ).roundToLong()
    }
    return if (endMs > startMs) startMs until endMs else null
}

/**
 * Decodes the ordered GIF edit into PNG frames. The bundled FFmpeg build only exposes the first
 * frame of GIF inputs, so animation-preserving exports decode with GifDrawable and let FFmpeg
 * encode the resulting timestamped frame sequence. Segment order and speed are applied here,
 * before the existing converter path writes the GIF.
 */
internal object GifFrameExporter {
    internal const val MAX_SOURCE_FRAMES = 10_000
    private const val MAX_INPUT_BYTES = 256L * 1024 * 1024
    private const val MAX_SELECTED_FRAMES = 300
    private const val MAX_FRAME_PIXELS = 16_777_216L
    private const val MAX_TOTAL_PIXELS = 268_435_456L
    private const val BASE_EPOCH_MS = 1_600_000_000_000L

    suspend fun extract(
        input: File,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem> = emptyList(),
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
    ): GifTrimFrames {
        require(segments.isNotEmpty()) { "Invalid empty GIF edit" }
        return extractFrames(input, outputDirectory, segments, canvasItems, fallbackFps, cancellation)
    }

    suspend fun extract(
        input: File,
        outputDirectory: File,
        startPositionMs: Long,
        endPositionMs: Long,
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
    ): GifTrimFrames = extract(
        input = input,
        outputDirectory = outputDirectory,
        segments = listOf(TrimSegment("legacy", startPositionMs, endPositionMs)),
        fallbackFps = fallbackFps,
        cancellation = cancellation,
    )

    private suspend fun extractFrames(
        input: File,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem>,
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
    ): GifTrimFrames = withContext(Dispatchers.IO) {
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            throw MediaTrimException("无法创建 GIF 帧目录")
        }
        if (input.length() > MAX_INPUT_BYTES) {
            throw MediaTrimException("GIF 文件过大，请先压缩后再裁剪")
        }
        val drawable = try {
            GifDrawable(input)
        } catch (error: IOException) {
            throw MediaTrimException("无法解码 GIF 动画：${error.message ?: "文件无效"}")
        } catch (error: UnsatisfiedLinkError) {
            throw MediaTrimException("当前设备无法加载 GIF 解码器")
        }
        try {
            val frameCount = drawable.numberOfFrames
            if (frameCount <= 0) throw MediaTrimException("GIF 中没有可用的动画帧")
            if (frameCount > MAX_SOURCE_FRAMES) {
                throw MediaTrimException("GIF 帧数过多，请先压缩后再剪辑")
            }
            val width = drawable.intrinsicWidth
            val height = drawable.intrinsicHeight
            if (width <= 0 || height <= 0) throw MediaTrimException("无法读取 GIF 尺寸")
            val framePixels = width.toLong() * height.toLong()
            if (framePixels > MAX_FRAME_PIXELS) {
                throw MediaTrimException("GIF 单帧分辨率过大，请先压缩后再裁剪")
            }
            // Keep the preview and exporter on the same timeline for malformed zero-delay GIFs.
            val fallbackDurationMs = 100L
            val sourceFrames = buildList {
                var frameStartMs = 0L
                for (index in 0 until frameCount) {
                    currentCoroutineContext().ensureActive()
                    val frameDurationMs = drawable.getFrameDuration(index).toLong()
                        .takeIf { it > 0 }
                        ?: fallbackDurationMs
                    add(SourceFrame(index, frameStartMs, frameStartMs + frameDurationMs))
                    frameStartMs += frameDurationMs
                }
            }
            val selected = mutableListOf<SelectedFrame>()
            var segmentOutputStartMs = 0L
            for (segment in segments) {
                val segmentOutputEndMs = segmentOutputStartMs + segment.outputDurationMs
                for (sourceFrame in sourceFrames) {
                    currentCoroutineContext().ensureActive()
                    ensureNotCancelled(cancellation)
                    val overlapStartMs = maxOf(sourceFrame.startMs, segment.sourceStartMs)
                    val overlapEndMs = minOf(sourceFrame.endMs, segment.sourceEndMs)
                    if (overlapEndMs > overlapStartMs) {
                        val outputRange = gifFrameOutputRange(
                            segment = segment,
                            segmentOutputStartMs = segmentOutputStartMs,
                            overlapStartMs = overlapStartMs,
                            overlapEndMs = overlapEndMs,
                        ) ?: continue
                        val frameOutputStartMs = outputRange.first
                        val frameOutputEndMs = outputRange.last + 1
                        val outputDurationMs = frameOutputEndMs - frameOutputStartMs
                        if (outputDurationMs <= 0L) continue
                        if (outputDurationMs > 60_000L) {
                            throw MediaTrimException("GIF 单帧显示时长不能超过 60 秒，请缩短选段")
                        }
                        val boundaries = sortedSetOf(frameOutputStartMs, frameOutputEndMs)
                        for (item in canvasItems) {
                            if (item.startMs > frameOutputStartMs && item.startMs < frameOutputEndMs) {
                                boundaries += item.startMs
                            }
                            if (item.endMs > frameOutputStartMs && item.endMs < frameOutputEndMs) {
                                boundaries += item.endMs
                            }
                        }
                        val boundaryList = boundaries.toList()
                        for (index in 0 until boundaryList.lastIndex) {
                            val pieceStartMs = boundaryList[index]
                            val pieceEndMs = boundaryList[index + 1]
                            selected += SelectedFrame(
                                index = sourceFrame.index,
                                durationMillis = pieceEndMs - pieceStartMs,
                                outputStartMs = pieceStartMs,
                            )
                        }
                    }
                    if (sourceFrame.startMs >= segment.sourceEndMs) break
                }
                segmentOutputStartMs = segmentOutputEndMs
            }
            if (selected.isEmpty()) throw MediaTrimException("所选区间不包含 GIF 动画帧")
            if (selected.size > MAX_SELECTED_FRAMES) {
                throw MediaTrimException("所选区间帧数过多，请缩短裁剪范围")
            }
            if (framePixels * selected.size > MAX_TOTAL_PIXELS) {
                throw MediaTrimException("所选区间解码像素过多，请缩短裁剪范围")
            }
            val estimatedBytes = framePixels * selected.size * 4L + 16L * 1024 * 1024
            if (outputDirectory.usableSpace < estimatedBytes) {
                throw MediaTrimException("设备剩余空间不足，无法导出 GIF 帧")
            }
            var outputStartMs = 0L
            val frames = selected.mapIndexed { outputIndex, selectedFrame ->
                currentCoroutineContext().ensureActive()
                ensureNotCancelled(cancellation)
                val bitmap = drawable.seekToFrameAndGet(selectedFrame.index)
                val activeCanvasItems = canvasItems.filter {
                    it.isActiveAt(selectedFrame.outputStartMs + selectedFrame.durationMillis / 2L)
                }
                val renderedBitmap = if (activeCanvasItems.isEmpty()) {
                    bitmap
                } else {
                    val composed = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: bitmap
                    try {
                        MediaCanvasRenderer.draw(Canvas(composed), activeCanvasItems, width, height)
                    } catch (error: Exception) {
                        if (composed !== bitmap) composed.recycle()
                        bitmap.recycle()
                        throw error
                    }
                    composed
                }
                val frameFile = File(
                    outputDirectory,
                    String.format(Locale.US, "frame-%04d.png", outputIndex),
                )
                try {
                    val wrote = frameFile.outputStream().use { output ->
                        renderedBitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                    }
                    if (!wrote) throw MediaTrimException("无法导出 GIF 帧")
                    check(frameFile.setLastModified(BASE_EPOCH_MS + outputStartMs))
                } finally {
                    renderedBitmap.recycle()
                    if (renderedBitmap !== bitmap) bitmap.recycle()
                }
                outputStartMs += selectedFrame.durationMillis
                GifTrimFrame(frameFile, selectedFrame.durationMillis)
            }
            val totalDurationMs = frames.sumOf { it.durationMillis }
            val averageFps = (frames.size * 1_000.0 / totalDurationMs).roundToInt().coerceIn(1, 60)
            GifTrimFrames(frames, averageFps)
        } finally {
            drawable.recycle()
        }
    }

    private suspend fun ensureNotCancelled(cancellation: ConversionCancellation?) {
        if (cancellation?.isCancelled == true) {
            throw ConversionException(
                ConversionException.Kind.CANCELLED,
                "GIF frame extraction was cancelled",
            )
        }
    }

    private data class SourceFrame(
        val index: Int,
        val startMs: Long,
        val endMs: Long,
    )

    private data class SelectedFrame(
        val index: Int,
        val durationMillis: Long,
        val outputStartMs: Long,
    )
}
