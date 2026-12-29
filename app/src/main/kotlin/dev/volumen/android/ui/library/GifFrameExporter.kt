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

internal data class GifTrimFrame(
    val file: File,
    val durationMillis: Long,
)

internal data class GifTrimFrames(
    val frames: List<GifTrimFrame>,
    val averageFps: Int,
)

/** Logical screen dimensions read from the GIF header before any decoder allocates pixels. */
internal data class GifHeader(
    val width: Int,
    val height: Int,
) {
    val pixelCount: Long
        get() = width.toLong() * height.toLong()
}

/** A decodable GIF summary used by the animated-GIF conversion path. */
internal data class GifSourceInfo(
    val header: GifHeader,
    val frameCount: Int,
    val durationMs: Long,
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

/** Reads bytes 6..9 (little-endian logical screen width/height) without constructing GifDrawable. */
internal fun readGifHeader(input: File): GifHeader? = readGifHeader(GifSource.LocalFile(input))

/**
 * Reads the logical screen size directly from the source stream. Works for local files and content
 * URIs without copying the GIF into the cache.
 */
internal fun readGifHeader(input: GifSource): GifHeader? {
    val header = ByteArray(10)
    val count = try {
        input.openInputStream()?.use { stream ->
            var total = 0
            while (total < header.size) {
                val read = stream.read(header, total, header.size - total)
                if (read < 0) break
                total += read
            }
            total
        } ?: 0
    } catch (error: SecurityException) {
        throw error
    } catch (_: IOException) {
        0
    }
    if (count < header.size) return null
    val signature = String(header, 0, 6, Charsets.US_ASCII)
    if (signature != "GIF87a" && signature != "GIF89a") return null
    val width = (header[6].toInt() and 0xFF) or ((header[7].toInt() and 0xFF) shl 8)
    val height = (header[8].toInt() and 0xFF) or ((header[9].toInt() and 0xFF) shl 8)
    return GifHeader(width, height)
}

/**
 * Rejects malformed headers and oversized logical screens before GifDrawable allocates a frame,
 * avoiding native OOM crashes on hostile GIF dimensions.
 */
internal fun validateGifHeader(input: File): GifHeader = validateGifHeader(GifSource.LocalFile(input))

internal fun validateGifHeader(input: GifSource): GifHeader {
    val header = readGifHeader(input) ?: throw MediaTrimException("无法解码 GIF 动画：文件无效")
    if (header.width <= 0 || header.height <= 0) {
        throw MediaTrimException("无法读取 GIF 尺寸")
    }
    if (header.pixelCount > GifFrameExporter.MAX_FRAME_PIXELS) {
        throw MediaTrimException("GIF 单帧分辨率过大，请先压缩后再试")
    }
    return header
}

/**
 * Inspects frame count, dimensions and duration for animated-GIF conversion. Returns null when the
 * source cannot be decoded by GifDrawable so callers can fall back to the FFmpeg path; oversized
 * dimensions and oversized files throw a user-facing MediaTrimException before any decoder
 * allocation. Content URIs are opened directly through the provider.
 */
internal fun inspectGif(input: File): GifSourceInfo? = inspectGif(GifSource.LocalFile(input))

internal fun inspectGif(input: GifSource): GifSourceInfo? {
    if (!input.exists()) return null
    val sizeBytes = input.sizeBytes()
    if (sizeBytes != null && sizeBytes > GifFrameExporter.MAX_INPUT_BYTES) {
        throw MediaTrimException("GIF 文件过大，请先压缩后再试")
    }
    val header = validateGifHeader(input)
    val drawable = try {
        input.openDrawable()
    } catch (_: IOException) {
        return null
    } catch (_: UnsatisfiedLinkError) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    }
    try {
        // Providers may not report a size up front; the decoder knows the source length after open.
        val sourceBytes = runCatching { drawable.inputSourceByteCount }.getOrDefault(0L)
        if (sourceBytes > GifFrameExporter.MAX_INPUT_BYTES) {
            throw MediaTrimException("GIF 文件过大，请先压缩后再试")
        }
        val frameCount = drawable.numberOfFrames
        if (frameCount <= 0) return null
        if (frameCount > GifFrameExporter.MAX_SOURCE_FRAMES) {
            throw MediaTrimException("GIF 帧数过多，请先压缩后再剪辑")
        }
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: header.width
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: header.height
        if (width <= 0 || height <= 0) throw MediaTrimException("无法读取 GIF 尺寸")
        if (width.toLong() * height.toLong() > GifFrameExporter.MAX_FRAME_PIXELS) {
            throw MediaTrimException("GIF 单帧分辨率过大，请先压缩后再试")
        }
        var durationMs = 0L
        for (index in 0 until frameCount) {
            durationMs += drawable.getFrameDuration(index).toLong().takeIf { it > 0 } ?: 100L
        }
        return GifSourceInfo(
            header = GifHeader(width, height),
            frameCount = frameCount,
            durationMs = durationMs,
        )
    } catch (error: MediaTrimException) {
        throw error
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    } finally {
        runCatching { drawable.recycle() }
    }
}

/**
 * Decodes the ordered GIF edit into PNG frames. The bundled FFmpeg build only exposes the first
 * frame of GIF inputs, so animation-preserving exports decode with GifDrawable and let FFmpeg
 * encode the resulting timestamped frame sequence. Segment order and speed are applied here,
 * before the existing converter path writes the GIF.
 */
internal object GifFrameExporter {
    internal const val MAX_SOURCE_FRAMES = 10_000
    internal const val MAX_INPUT_BYTES = 256L * 1024 * 1024
    internal const val MAX_SELECTED_FRAMES = 300
    internal const val MAX_FRAME_PIXELS = 16_777_216L
    internal const val MAX_TOTAL_PIXELS = 268_435_456L
    private const val BASE_EPOCH_MS = 1_600_000_000_000L

    suspend fun extract(
        input: File,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem> = emptyList(),
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
        maxSelectedFrames: Int = MAX_SELECTED_FRAMES,
        maxTotalPixels: Long = MAX_TOTAL_PIXELS,
    ): GifTrimFrames = extract(
        input = GifSource.LocalFile(input),
        outputDirectory = outputDirectory,
        segments = segments,
        canvasItems = canvasItems,
        fallbackFps = fallbackFps,
        cancellation = cancellation,
        maxSelectedFrames = maxSelectedFrames,
        maxTotalPixels = maxTotalPixels,
    )

    suspend fun extract(
        input: GifSource,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem> = emptyList(),
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
        maxSelectedFrames: Int = MAX_SELECTED_FRAMES,
        maxTotalPixels: Long = MAX_TOTAL_PIXELS,
    ): GifTrimFrames {
        require(segments.isNotEmpty()) { "Invalid empty GIF edit" }
        return extractFrames(
            input = input,
            outputDirectory = outputDirectory,
            segments = segments,
            canvasItems = canvasItems,
            fallbackFps = fallbackFps,
            cancellation = cancellation,
            maxSelectedFrames = maxSelectedFrames,
            maxTotalPixels = maxTotalPixels,
        )
    }

    suspend fun extract(
        input: File,
        outputDirectory: File,
        startPositionMs: Long,
        endPositionMs: Long,
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
    ): GifTrimFrames = extract(
        input = GifSource.LocalFile(input),
        outputDirectory = outputDirectory,
        segments = listOf(TrimSegment("legacy", startPositionMs, endPositionMs)),
        fallbackFps = fallbackFps,
        cancellation = cancellation,
    )

    private suspend fun extractFrames(
        input: GifSource,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem>,
        fallbackFps: Int,
        cancellation: ConversionCancellation?,
        maxSelectedFrames: Int,
        maxTotalPixels: Long,
    ): GifTrimFrames = withContext(Dispatchers.IO) {
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            throw MediaTrimException("无法创建 GIF 帧目录")
        }
        val sizeBytes = input.sizeBytes()
        if (sizeBytes != null && sizeBytes > MAX_INPUT_BYTES) {
            throw MediaTrimException("GIF 文件过大，请先压缩后再试")
        }
        validateGifHeader(input)
        val drawable = try {
            input.openDrawable()
        } catch (error: IOException) {
            throw MediaTrimException("无法解码 GIF 动画：${error.message ?: "文件无效"}")
        } catch (error: SecurityException) {
            throw MediaTrimException("没有读取 GIF 文件的权限")
        } catch (error: UnsatisfiedLinkError) {
            throw MediaTrimException("当前设备无法加载 GIF 解码器")
        } catch (error: IllegalArgumentException) {
            throw MediaTrimException("无法解码 GIF 动画：${error.message ?: "文件无效"}")
        } catch (error: OutOfMemoryError) {
            throw MediaTrimException("GIF 过大，内存不足，请先压缩后再试")
        }
        try {
            // Content providers may not expose a size; reject oversized sources after the decoder
            // reports the real source length.
            val sourceBytes = runCatching { drawable.inputSourceByteCount }.getOrDefault(0L)
            if (sourceBytes > MAX_INPUT_BYTES) {
                throw MediaTrimException("GIF 文件过大，请先压缩后再试")
            }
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
                throw MediaTrimException("GIF 单帧分辨率过大，请先压缩后再试")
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
                            // Canvas keyframes can change geometry inside one GIF source frame;
                            // split the frame so each piece samples the interpolated geometry.
                            item.keyframes.forEach { keyframe ->
                                val keyTimeMs = item.startMs + keyframe.timeMs
                                if (keyTimeMs > frameOutputStartMs && keyTimeMs < frameOutputEndMs) {
                                    boundaries += keyTimeMs
                                }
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
            if (selected.size > maxSelectedFrames) {
                throw MediaTrimException("GIF 帧数过多，请缩短范围或先压缩后再试")
            }
            if (framePixels * selected.size > maxTotalPixels) {
                throw MediaTrimException("GIF 解码像素过多，请缩短范围或先压缩后再试")
            }
            val estimatedBytes = framePixels * selected.size * 4L + 16L * 1024 * 1024
            if (outputDirectory.usableSpace < estimatedBytes) {
                throw MediaTrimException("设备剩余空间不足，无法导出 GIF 帧")
            }
            var outputStartMs = 0L
            val frames = selected.mapIndexed { outputIndex, selectedFrame ->
                currentCoroutineContext().ensureActive()
                ensureNotCancelled(cancellation)
                val bitmap = try {
                    drawable.seekToFrameAndGet(selectedFrame.index)
                } catch (error: OutOfMemoryError) {
                    throw MediaTrimException("GIF 过大，内存不足，请先压缩后再试")
                } catch (error: IllegalArgumentException) {
                    throw MediaTrimException("无法解码 GIF 帧：${error.message ?: "文件无效"}")
                }
                val pieceTimeMs = selectedFrame.outputStartMs + selectedFrame.durationMillis / 2L
                val activeCanvasItems = canvasItems
                    .filter { it.isActiveAt(pieceTimeMs) }
                    .map { it.resolvedAt(pieceTimeMs) }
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
            runCatching { drawable.recycle() }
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
