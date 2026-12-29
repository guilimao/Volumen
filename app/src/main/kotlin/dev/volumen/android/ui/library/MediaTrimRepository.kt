@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.media.MediaCodecList
import android.media.metrics.LogSessionId
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.DefaultGlFrameProcessor
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.converter.ConversionCancellation
import dev.volumen.converter.ConversionException
import dev.volumen.converter.AnimationLoopMode
import dev.volumen.converter.GifOptions
import dev.volumen.converter.MediaConverter
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.downloads.MediaStorePublisher
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class MediaTrimPhase {
    IDLE,
    PREPARING,
    EXPORTING,
    PUBLISHING,
    COMPLETED,
    ERROR,
    CANCELLED,
}

data class MediaTrimExportState(
    val phase: MediaTrimPhase = MediaTrimPhase.IDLE,
    val progress: Float? = null,
    val status: String = "",
    val error: String? = null,
    val completedTaskId: String? = null,
    val outputUri: String? = null,
    val outputName: String? = null,
) {
    val running: Boolean
        get() = phase == MediaTrimPhase.PREPARING ||
            phase == MediaTrimPhase.EXPORTING ||
            phase == MediaTrimPhase.PUBLISHING
}

data class MediaTrimSource(
    val output: DownloadOutput,
    val kind: MediaKind,
    val durationMs: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double? = null,
    val hasAudio: Boolean = true,
    val channelCount: Int = 0,
)

/**
 * Owns a single trim export. Transformer is deliberately created and accessed only on the main
 * looper, as required by Media3; metadata reads, file copying and publishing run on IO dispatchers.
 *
 * Video uses one ordered EditedMediaItemSequence with per-item clipping and SpeedParameters.
 * Animated GIF uses the same segment model, but Media3 cannot decode or encode GIF animation, so
 * export explicitly uses the existing GifDrawable + FFmpeg compatibility path.
 */
class MediaTrimRepository(
    @ApplicationContext private val context: Context,
    private val converter: MediaConverter,
    private val publisher: MediaStorePublisher,
    private val downloads: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    private val reverseRenderer: NleReverseRenderer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(MediaTrimExportState())
    val state = mutableState.asStateFlow()
    private val reservedExportNames = ConcurrentHashMap.newKeySet<String>()
    private val exportActive = AtomicBoolean(false)
    @Volatile
    private var activeTrim: ActiveTrim? = null

    suspend fun inspectSource(task: DownloadTask, output: DownloadOutput): MediaTrimSource {
        val inspected = LibraryMediaResolver.inspect(context, task, output)
        if (!inspected.exists) throw MediaTrimException("源文件不存在或无法读取")
        if (inspected.kind != MediaKind.VIDEO && inspected.kind != MediaKind.GIF) {
            throw MediaTrimException("只有视频和 GIF 动图可以裁剪")
        }
        if (inspected.kind == MediaKind.VIDEO) {
            return inspectVideo(inspected.output)
        }

        // GIF metadata comes from GifDrawable directly; the source is never copied into the cache.
        val gifSource = GifSource.from(context, inspected.output)
            ?: throw MediaTrimException("不支持的 GIF 源地址")
        val info = withContext(Dispatchers.IO) {
            val inspectedGif = try {
                inspectGif(gifSource)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: MediaTrimException) {
                throw error
            } catch (error: ConversionException) {
                throw error
            } catch (error: SecurityException) {
                throw MediaTrimException("没有读取 GIF 文件的权限")
            } catch (error: OutOfMemoryError) {
                throw MediaTrimException("GIF 过大，内存不足，请先压缩后再试")
            } catch (error: Exception) {
                throw MediaTrimException("无法读取 GIF 元数据：${error.message ?: "文件无效"}")
            }
            inspectedGif ?: throw MediaTrimException("无法解码 GIF 动画：文件无效")
        }
        if (info.frameCount <= 1) throw MediaTrimException("这是单帧 GIF，不是可裁剪的动画")
        if (info.frameCount > GifFrameExporter.MAX_SOURCE_FRAMES) {
            throw MediaTrimException("GIF 帧数过多，请先压缩后再剪辑")
        }
        if (info.durationMs <= 0L) throw MediaTrimException("无法读取 GIF 动画时长")
        if (info.header.width <= 0 || info.header.height <= 0) {
            throw MediaTrimException("无法读取 GIF 原生尺寸")
        }
        val averageFps = info.frameCount * 1_000.0 / info.durationMs
        return MediaTrimSource(
            output = inspected.output,
            kind = MediaKind.GIF,
            durationMs = info.durationMs,
            width = info.header.width,
            height = info.header.height,
            fps = averageFps.takeIf { it.isFinite() && it > 0.0 },
            hasAudio = false,
        )
    }

    private suspend fun inspectVideo(output: DownloadOutput): MediaTrimSource = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        return@withContext try {
            retriever.setDataSource(context, Uri.parse(output.uri))
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: throw MediaTrimException("无法读取视频时长")
            if (durationMs < MEDIA_TRIM_MIN_SEGMENT_MS) {
                throw MediaTrimException("媒体时长过短，无法选择有效裁剪区间")
            }
            val encodedWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val encodedHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val swapped = rotation % 180 != 0
            val width = (if (swapped) encodedHeight else encodedWidth).coerceAtLeast(0)
            val height = (if (swapped) encodedWidth else encodedHeight).coerceAtLeast(0)
            val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it > 0 }
            val (hasAudio, channelCount) = runCatching {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(context, Uri.parse(output.uri), null)
                    var foundAudio = false
                    var channels = 0
                    for (index in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(index)
                        if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/", ignoreCase = true) == true) {
                            foundAudio = true
                            channels = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(0)
                            break
                        }
                    }
                    foundAudio to channels
                } finally {
                    extractor.release()
                }
            }.getOrDefault(true to 0)
            MediaTrimSource(
                output = output,
                kind = MediaKind.VIDEO,
                durationMs = durationMs,
                width = width,
                height = height,
                fps = fps,
                hasAudio = hasAudio,
                channelCount = channelCount,
            )
        } catch (error: MediaTrimException) {
            throw error
        } catch (error: Exception) {
            throw MediaTrimException("无法读取视频元数据：${error.message ?: "文件无效"}")
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun start(task: DownloadTask, output: DownloadOutput, startPositionMs: Long, endPositionMs: Long) {
        start(
            task,
            output,
            MediaTrimRequest(
                segments = listOf(TrimSegment("legacy", startPositionMs, endPositionMs)),
                exportKind = MediaTrimExportKind.EDIT,
            ),
        )
    }

    fun start(task: DownloadTask, output: DownloadOutput, request: MediaTrimRequest) {
        if (!exportActive.compareAndSet(false, true)) return
        mutableState.value = MediaTrimExportState(
            phase = MediaTrimPhase.PREPARING,
            status = "正在准备媒体…",
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val active = requireNotNull(activeTrim)
            var result: MediaTrimExportState? = null
            try {
                validateTrimRequest(request)
                result = performTrim(active, task, output, request)
            } catch (cancelled: CancellationException) {
                result = MediaTrimExportState(
                    phase = MediaTrimPhase.CANCELLED,
                    status = "已取消导出",
                )
            } catch (error: Throwable) {
                result = if (active.cancelledByUser ||
                    (error is ConversionException && error.kind == ConversionException.Kind.CANCELLED)
                ) {
                    MediaTrimExportState(
                        phase = MediaTrimPhase.CANCELLED,
                        status = "已取消导出",
                    )
                } else {
                    MediaTrimExportState(
                        phase = MediaTrimPhase.ERROR,
                        error = userMessage(error),
                    )
                }
            } finally {
                if (activeTrim === active) activeTrim = null
                exportActive.set(false)
                // Safety net: an Error or unexpected exit must never leave the editor stuck in a
                // running phase with no active job. Publish the terminal state only after the
                // active flag is released so an immediate follow-up export cannot be dropped.
                mutableState.value = result ?: if (active.cancelledByUser) {
                        MediaTrimExportState(phase = MediaTrimPhase.CANCELLED, status = "已取消导出")
                    } else {
                        MediaTrimExportState(phase = MediaTrimPhase.ERROR, error = "导出失败，请重试")
                    }
            }
        }
        activeTrim = ActiveTrim(job)
        job.start()
    }

    fun cancel() {
        scope.launch {
            val active = activeTrim
            if (active == null) {
                if (mutableState.value.running) {
                    mutableState.value = MediaTrimExportState(
                        phase = MediaTrimPhase.CANCELLED,
                        status = "已取消导出",
                    )
                }
                exportActive.set(false)
                return@launch
            }
            // Cancellation is best effort during PUBLISHING as well: the job rolls back any
            // published MediaStore entry and database task if it observes the cancellation.
            active.cancelledByUser = true
            active.conversionCancellation.cancel()
            runCatching { active.transformer?.cancel() }
            active.job.cancel()
        }
    }

    fun clearResult() {
        scope.launch {
            if (activeTrim?.job?.isActive == true) return@launch
            mutableState.value = MediaTrimExportState()
        }
    }

    private suspend fun performTrim(
        active: ActiveTrim,
        task: DownloadTask,
        output: DownloadOutput,
        request: MediaTrimRequest,
    ): MediaTrimExportState {
        mutableState.value = MediaTrimExportState(
            phase = MediaTrimPhase.PREPARING,
            status = "正在准备媒体…",
        )
        val inspected = request.project?.let { project ->
            MediaTrimSource(
                output = output,
                kind = MediaKind.VIDEO,
                durationMs = project.durationMs,
                width = project.width,
                height = project.height,
                hasAudio = project.sources.any { it.hasAudio },
            )
        } ?: inspectSource(task, output)
        val source = inspected.output
        val kind = inspected.kind
        val sourceDurationMs = requireNotNull(inspected.durationMs)
        if (request.project == null) {
            validateTrimRequest(request, sourceDurationMs)
        } else {
            validateTrimRequest(request)
        }
        val workDirectory = File(context.cacheDir, "media-trim/${UUID.randomUUID()}")
        var publishedUri: Uri? = null
        var createdTaskId: String? = null
        return try {
            val input = if (request.project == null && kind != MediaKind.GIF) {
                withContext(Dispatchers.IO) {
                    copyInput(
                        output = source,
                        directory = workDirectory,
                        forcedExtension = null,
                        cancellation = active.conversionCancellation,
                    )
                }
            } else {
                null
            }
            currentCoroutineContext().ensureActive()
            val outputDirectory = File(workDirectory, "output").apply { mkdirs() }
            val extension = if (kind == MediaKind.GIF) "gif" else "mp4"
            val outputBaseName = request.projectName?.takeIf { it.isNotBlank() } ?: source.name
            val outputName = withContext(Dispatchers.IO) {
                mediaTrimOutputFileName(
                    originalName = outputBaseName,
                    extension = extension,
                    exportKind = request.exportKind,
                    existingNames = existingDownloadNames() + reservedExportNames,
                )
            }
            val outputFile = when {
                request.project != null && kind == MediaKind.VIDEO -> exportNleProject(
                    active = active,
                    project = request.project,
                    workDirectory = workDirectory,
                    outputName = outputName,
                    options = request.exportOptions,
                )
                kind == MediaKind.GIF -> exportGif(
                    active = active,
                    source = GifSource.from(context, source)
                        ?: throw MediaTrimException("不支持的 GIF 源地址"),
                    outputDirectory = outputDirectory,
                    segments = request.segments,
                    canvasItems = request.canvasItems,
                    outputName = outputName,
                    options = request.exportOptions,
                )
                kind == MediaKind.VIDEO -> exportVideo(
                    active = active,
                    input = requireNotNull(input),
                    outputDirectory = outputDirectory,
                    segments = request.segments,
                    canvasItems = request.canvasItems,
                    sourceDurationMs = sourceDurationMs,
                    hasAudio = inspected.hasAudio,
                    maximumFrameRate = inspected.fps?.roundToInt()?.coerceIn(1, 60) ?: 60,
                    outputName = outputName,
                )
                else -> throw MediaTrimException("不支持的媒体类型")
            }
            currentCoroutineContext().ensureActive()
            mutableState.value = mutableState.value.copy(
                phase = MediaTrimPhase.PUBLISHING,
                progress = 1f,
                status = "正在保存到下载目录…",
            )
            val saveFolder = settingsRepository.settings.first().saveFolder
            val published = publisher.publish(outputFile, saveFolder, kind)
            publishedUri = published.uri
            currentCoroutineContext().ensureActive()
            val publishedName = published.displayName.ifBlank { outputName }
            reservedExportNames += publishedName
            val created = downloads.enqueue(
                DownloadRequest(
                    url = source.uri,
                    title = "${request.projectName?.takeIf { it.isNotBlank() } ?: task.request.title} · " +
                        if (request.exportKind == MediaTrimExportKind.CLIP) "片段" else "剪辑",
                    formatSelector = "media3-trim",
                    formatLabel = if (request.project != null) {
                        "Media3 Composition 多轨剪辑"
                    } else if (kind == MediaKind.GIF) {
                        "Media3 时间轴 · GIF 多段兼容导出"
                    } else {
                        "Media3 Composition 多段剪辑"
                    },
                    thumbnail = task.request.thumbnail,
                    engine = if (kind == MediaKind.GIF) "FFmpeg (GIF compatibility)" else "AndroidX Media3 Transformer",
                    mediaKind = kind,
                    directUrl = published.uri.toString(),
                    directExtension = outputFile.extension,
                ),
            )
            createdTaskId = created.id
            downloads.complete(
                created.id,
                listOf(DownloadOutput(publishedName, published.uri.toString())),
            )
            val exportLabel = if (request.exportKind == MediaTrimExportKind.CLIP) "片段" else "剪辑"
            MediaTrimExportState(
                phase = MediaTrimPhase.COMPLETED,
                progress = 1f,
                status = if (kind == MediaKind.GIF) "GIF ${exportLabel}完成" else "视频${exportLabel}完成",
                completedTaskId = created.id,
                outputUri = published.uri.toString(),
                outputName = publishedName,
            )
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                createdTaskId?.let { id -> runCatching { downloads.delete(id) } }
                publishedUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
            }
            throw error
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                workDirectory.deleteRecursively()
            }
        }
    }

    private suspend fun exportVideo(
        active: ActiveTrim,
        input: File,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem>,
        sourceDurationMs: Long,
        hasAudio: Boolean,
        maximumFrameRate: Int,
        outputName: String,
    ): File {
        val output = File(outputDirectory, outputName)
        mutableState.value = mutableState.value.copy(
            phase = MediaTrimPhase.EXPORTING,
            progress = 0f,
            status = "Media3 正在导出视频…",
        )
        exportWithTransformer(
            active = active,
            composition = mediaTrimComposition(
                uri = Uri.fromFile(input),
                segments = segments,
                canvasItems = canvasItems,
                sourceDurationMs = sourceDurationMs,
                hasAudio = hasAudio,
                maximumFrameRate = maximumFrameRate,
            ),
            output = output,
        )
        if (!output.isFile || output.length() <= 0) throw MediaTrimException("Media3 未生成有效输出")
        return output
    }

    private suspend fun exportNleProject(
        active: ActiveTrim,
        project: NleProject,
        workDirectory: File,
        outputName: String,
        options: NleExportOptions,
    ): File {
        val outputDirectory = File(workDirectory, "output").apply { mkdirs() }
        val output = File(outputDirectory, outputName)
        mutableState.value = mutableState.value.copy(
            phase = MediaTrimPhase.EXPORTING,
            progress = 0f,
            status = "Media3 正在导出多轨视频…",
        )
        val sourceUris = withContext(Dispatchers.IO) {
            val usedSourceIds = project.clips.map(NleClip::sourceId).toSet()
            project.sources.filter { it.id in usedSourceIds }.mapIndexed { index, source ->
                val copied = copyInput(
                    output = DownloadOutput(source.name, source.uri),
                    directory = File(workDirectory, "sources/$index"),
                    forcedExtension = null,
                    cancellation = active.conversionCancellation,
                )
                source.id to Uri.fromFile(copied)
            }.toMap()
        }
        currentCoroutineContext().ensureActive()
        val normalizedOptions = options.normalized(project.width, project.height)
        if (normalizedOptions.videoCodec == NleVideoCodec.HEVC && !isHevcEncoderAvailable()) {
            throw MediaTrimException("当前设备不支持 H.265 编码，请改用 H.264")
        }
        val targetWidth = normalizedOptions.width.takeIf { it > 0 } ?: project.width
        val targetHeight = normalizedOptions.height.takeIf { it > 0 } ?: project.height
        val compositionProject = if (
            targetWidth != project.width || targetHeight != project.height
        ) {
            project.copy(width = targetWidth, height = targetHeight)
        } else {
            project
        }
        val reversedMediaUris = if (project.clips.any { it.reversed }) {
            mutableState.update {
                it.copy(
                    phase = MediaTrimPhase.EXPORTING,
                    progress = 0f,
                    status = "正在准备倒放片段…",
                )
            }
            reverseRenderer.prepareReversedVideos(project) { fraction ->
                mutableState.update {
                    it.copy(
                        phase = MediaTrimPhase.EXPORTING,
                        progress = fraction.coerceIn(0f, 1f),
                        status = "正在准备倒放片段 ${(fraction * 100).toInt()}%",
                    )
                }
            }.mapValues { (_, uri) -> Uri.parse(uri) }
        } else {
            emptyMap()
        }
        val reversedVideoUris = reversedMediaUris.filterKeys { clipId ->
            project.clip(clipId)?.videoEnabled == true
        }
        val reversedAudioUris = reversedMediaUris.filterKeys { clipId ->
            project.clip(clipId)?.audioEnabled == true
        }
        val composition = NleCompositionBuilder.build(
            project = compositionProject,
            sourceUris = sourceUris,
            canvasItems = project.canvasItems,
            maximumFrameRate = normalizedOptions.frameRate.takeIf { it > 0 } ?: 60,
            frameRate = normalizedOptions.frameRate.takeIf { it > 0 },
            reversedVideoUris = reversedVideoUris,
            reversedAudioUris = reversedAudioUris,
        )
        exportWithTransformer(
            active = active,
            composition = composition,
            output = output,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            options = normalizedOptions,
        )
        if (!output.isFile || output.length() <= 0) throw MediaTrimException("Media3 未生成有效输出")
        return output
    }

    private suspend fun exportGif(
        active: ActiveTrim,
        source: GifSource,
        outputDirectory: File,
        segments: List<TrimSegment>,
        canvasItems: List<MediaCanvasItem>,
        outputName: String,
        options: NleExportOptions,
    ): File {
        mutableState.value = mutableState.value.copy(
            phase = MediaTrimPhase.EXPORTING,
            progress = 0f,
            status = "正在解码 GIF 动画帧…",
        )
        val frameDirectory = File(outputDirectory, "frames").apply { mkdirs() }
        val extracted = GifFrameExporter.extract(
            input = source,
            outputDirectory = frameDirectory,
            segments = segments,
            canvasItems = canvasItems,
            fallbackFps = 15,
            cancellation = active.conversionCancellation,
        )
        currentCoroutineContext().ensureActive()
        mutableState.value = mutableState.value.copy(status = "GIF 兼容导出（FFmpeg）正在处理…")
        val result = withContext(Dispatchers.IO) {
            converter.makeGif(
                inputs = extracted.frames.map { it.file },
                outputDirectory = outputDirectory,
                options = GifOptions(
                    frameDurationsMillis = extracted.frames.map { it.durationMillis },
                    outputFileName = outputName,
                    fallbackFps = extracted.averageFps,
                    maxWidth = options.gifMaxWidth.takeIf { it > 0 },
                    maxHeight = options.gifMaxHeight.takeIf { it > 0 },
                    colors = options.gifColors.coerceIn(2, 256),
                    loopMode = when (options.gifLoopMode) {
                        NleGifLoopMode.INFINITE -> AnimationLoopMode.INFINITE
                        NleGifLoopMode.ONCE -> AnimationLoopMode.ONCE
                        NleGifLoopMode.CUSTOM -> AnimationLoopMode.CUSTOM
                    },
                    loopCount = options.gifLoopCount.coerceIn(1, 100),
                ),
                cancellation = active.conversionCancellation,
                onProgress = { publishConversionProgress(active, it) },
            )
        }
        currentCoroutineContext().ensureActive()
        if (!result.outputFile.isFile || result.outputFile.length() <= 0) {
            throw MediaTrimException("GIF 兼容导出未生成有效输出")
        }
        return result.outputFile
    }

    private suspend fun exportWithTransformer(
        active: ActiveTrim,
        composition: Composition,
        output: File,
        targetWidth: Int = 0,
        targetHeight: Int = 0,
        options: NleExportOptions = NleExportOptions(),
    ): ExportResult = coroutineScope {
        val progressJob = launch(Dispatchers.Main.immediate) {
            val holder = ProgressHolder()
            while (isActive) {
                if (active.cancelledByUser) break
                val transformer = active.transformer
                if (transformer == null) {
                    delay(50)
                    continue
                }
                when (transformer.getProgress(holder)) {
                    Transformer.PROGRESS_STATE_AVAILABLE -> {
                        val fraction = (holder.progress / 100f).coerceIn(0f, 1f)
                        mutableState.value = mutableState.value.copy(
                            phase = MediaTrimPhase.EXPORTING,
                            progress = fraction,
                            status = "Media3 正在导出 ${(fraction * 100).toInt()}%",
                        )
                    }
                    Transformer.PROGRESS_STATE_UNAVAILABLE -> {
                        mutableState.value = mutableState.value.copy(
                            phase = MediaTrimPhase.EXPORTING,
                            progress = null,
                            status = "Media3 正在导出视频…",
                        )
                    }
                }
                delay(200)
            }
        }
        try {
            suspendCancellableCoroutine { continuation ->
                val transformerBuilder = Transformer.Builder(context)
                if (targetWidth > 0 && targetHeight > 0) {
                    // Project exports always write MP4. The codec is explicit so encoder fallbacks
                    // cannot silently change the output; bitrates follow the user's export options.
                    transformerBuilder.setVideoMimeType(
                        when (options.videoCodec) {
                            NleVideoCodec.H264 -> "video/avc"
                            NleVideoCodec.HEVC -> "video/hevc"
                        },
                    )
                    val delegateBuilder = DefaultEncoderFactory.Builder(context)
                    if (options.videoBitrateKbps > 0) {
                        delegateBuilder.setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder()
                                .setBitrate(options.videoBitrateKbps * 1_000)
                                .build(),
                        )
                    }
                    if (options.audioBitrateKbps > 0) {
                        delegateBuilder.setRequestedAudioEncoderSettings(
                            AudioEncoderSettings.Builder()
                                .setBitrate(options.audioBitrateKbps * 1_000)
                                .build(),
                        )
                    }
                    transformerBuilder.setEncoderFactory(
                        ProjectSizeEncoderFactory(
                            delegate = delegateBuilder.build(),
                            width = targetWidth,
                            height = targetHeight,
                        ),
                    )
                    if (options.frameRate > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        // Frame-rate retiming (drop/reuse frames to a constant target rate) is
                        // applied by the FrameProcessor export pipeline through
                        // Composition.videoFrameAggregationParameters; without an explicit
                        // FrameProcessor factory the legacy VideoSampleExporter ignores it.
                        transformerBuilder.setFrameProcessorFactory(
                            DefaultGlFrameProcessor.Factory.Builder(context).build(),
                        )
                    }
                }
                val transformer = transformerBuilder
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            if (continuation.isActive) continuation.resume(result)
                        }

                        override fun onError(
                            composition: Composition,
                            result: ExportResult,
                            exception: ExportException,
                        ) {
                            if (continuation.isActive) continuation.resumeWithException(exception)
                        }
                    })
                    .build()
                active.transformer = transformer
                continuation.invokeOnCancellation {
                    scope.launch {
                        runCatching { transformer.cancel() }
                        if (active.transformer === transformer) active.transformer = null
                    }
                }
                try {
                    transformer.start(composition, output.absolutePath)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        } finally {
            progressJob.cancel()
            active.transformer = null
        }
    }

    private fun isHevcEncoderAvailable(): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) }
        }
    }.getOrDefault(false)

    private fun publishConversionProgress(
        active: ActiveTrim,
        progress: dev.volumen.converter.ConversionProgress,
    ) {
        // FFmpeg reports from its IO stdout reader. Marshal to the main looper and ignore
        // callbacks from a finished or superseded export.
        scope.launch {
            if (activeTrim !== active || !active.job.isActive) return@launch
            mutableState.update { current ->
                if (current.phase != MediaTrimPhase.EXPORTING) {
                    current
                } else {
                    val fraction = progress.fraction?.coerceIn(0f, 1f)
                    current.copy(
                        progress = fraction,
                        status = if (fraction != null) {
                            "GIF 兼容导出（FFmpeg）${(fraction * 100).toInt()}%"
                        } else {
                            "GIF 兼容导出（FFmpeg）正在处理…"
                        },
                    )
                }
            }
        }
    }

    private suspend fun copyInput(
        output: DownloadOutput,
        directory: File,
        forcedExtension: String?,
        maxBytes: Long = MAX_COPY_BYTES,
        cancellation: ConversionCancellation? = null,
    ): File {
        if (!directory.exists() && !directory.mkdirs()) throw MediaTrimException("无法创建裁剪临时目录")
        val extension = forcedExtension ?: output.name.substringAfterLast('.', "")
            .lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
            ?: "mp4"
        val destination = File(directory, "source.$extension")
        val uri = Uri.parse(output.uri)
        try {
            when (uri.scheme) {
                "file" -> {
                    val source = File(requireNotNull(uri.path))
                    if (!source.isFile) throw MediaTrimException("源文件不存在")
                    val length = source.length()
                    if (length > maxBytes) throw MediaTrimException("源文件过大，无法裁剪")
                    ensureCopySpace(directory, length)
                    source.inputStream().use { input ->
                        copyCancellable(input, destination, maxBytes, cancellation)
                    }
                }
                "content" -> {
                    val knownSize = queryContentSize(uri)
                    if (knownSize != null && knownSize > maxBytes) {
                        throw MediaTrimException("源文件过大，无法裁剪")
                    }
                    ensureCopySpace(directory, knownSize ?: 0L)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        copyCancellable(input, destination, maxBytes, cancellation)
                    } ?: throw MediaTrimException("无法读取源文件")
                }
                else -> throw MediaTrimException("不支持的源文件地址")
            }
        } catch (error: MediaTrimException) {
            throw error
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ConversionException) {
            throw error
        } catch (error: Exception) {
            if (cancellation?.isCancelled == true) {
                throw ConversionException(ConversionException.Kind.CANCELLED, "裁剪已取消", error)
            }
            throw MediaTrimException("无法读取源文件：${error.message ?: "未知错误"}")
        }
        if (!destination.isFile || destination.length() <= 0L) {
            throw MediaTrimException("源文件为空或无法读取")
        }
        return destination
    }

    private suspend fun copyCancellable(
        input: InputStream,
        destination: File,
        maxBytes: Long = MAX_COPY_BYTES,
        cancellation: ConversionCancellation? = null,
    ) {
        var totalBytes = 0L
        try {
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (cancellation?.isCancelled == true) {
                        throw ConversionException(ConversionException.Kind.CANCELLED, "裁剪已取消")
                    }
                    val read = input.read(buffer)
                    if (read < 0) break
                    totalBytes += read
                    if (totalBytes > maxBytes) throw MediaTrimException("源文件过大，无法裁剪")
                    output.write(buffer, 0, read)
                }
            }
        } catch (error: ConversionException) {
            throw error
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (cancellation?.isCancelled == true) {
                throw ConversionException(ConversionException.Kind.CANCELLED, "裁剪已取消", error)
            }
            throw error
        }
    }

    private fun ensureCopySpace(directory: File, requiredBytes: Long) {
        if (requiredBytes <= 0L) return
        if (directory.usableSpace < requiredBytes + MIN_FREE_BYTES) {
            throw MediaTrimException("设备剩余空间不足，无法复制源文件")
        }
    }

    private fun queryContentSize(uri: Uri): Long? {
        val fromColumns = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index)
            }
        }.getOrNull()
        if (fromColumns != null && fromColumns >= 0L) return fromColumns
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length.takeIf { it >= 0L }
            }
        }.getOrNull()
    }

    private fun validateTrimRequest(request: MediaTrimRequest, sourceDurationMs: Long? = null) {
        if (request.segments.isEmpty()) throw MediaTrimException("请至少保留一个选段")
        if (sourceDurationMs != null && request.segments.any { it.sourceEndMs > sourceDurationMs }) {
            throw MediaTrimException("选段超出了源媒体时长，请重新裁切")
        }
        request.project?.let { project ->
            if (project.clips.none { clip ->
                    clip.videoEnabled &&
                        project.track(clip.trackId)?.type == NleTrackType.VIDEO &&
                        project.track(clip.trackId)?.hidden == false &&
                        project.source(clip.sourceId)?.hasVideo == true
                }
            ) {
                throw MediaTrimException("时间轴上没有可见的视频片段")
            }
            if (project.clips.any { clip -> project.source(clip.sourceId) == null }) {
                throw MediaTrimException("时间轴引用了不存在的素材")
            }
        }
    }

    /**
     * Scoped Storage does not guarantee that every Downloads row is visible to an app. This query
     * is therefore best-effort; the publisher still performs its own duplicate protection.
     */
    private fun existingDownloadNames(): Set<String> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                buildSet {
                    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        cursor.getString(nameColumn)?.let(::add)
                    }
                }
            } ?: emptySet()
        }.getOrDefault(emptySet())
    }

    private fun userMessage(error: Throwable): String = when (error) {
        is MediaTrimException -> error.message ?: "裁剪失败"
        is ConversionException -> {
            error.diagnostics?.let { Log.w("MediaTrim", it) }
            when (error.kind) {
                ConversionException.Kind.FFMPEG_UNAVAILABLE -> "FFmpeg 不可用，无法导出 GIF"
                ConversionException.Kind.CODEC_UNAVAILABLE -> "当前设备无法编码裁剪后的 GIF"
                ConversionException.Kind.UNSUPPORTED_MEDIA -> "暂不支持裁剪这种媒体"
                ConversionException.Kind.TIMED_OUT -> "GIF 导出超时，请尝试更短的时长"
                ConversionException.Kind.PERMISSION_DENIED -> "没有读取或保存媒体的权限"
                ConversionException.Kind.INVALID_INPUT -> "GIF 源文件无效或无法读取"
                else -> error.message ?: "GIF 兼容导出失败"
            }
        }
        is ExportException -> when (error.errorCode) {
            ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            ExportException.ERROR_CODE_DECODER_INIT_FAILED -> "当前设备不支持解码此视频"
            ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED,
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED -> "当前设备没有可用的视频编码器"
            ExportException.ERROR_CODE_IO_FILE_NOT_FOUND -> "源文件不存在"
            ExportException.ERROR_CODE_IO_NO_PERMISSION -> "没有读取或保存媒体的权限"
            ExportException.ERROR_CODE_MUXING_TIMEOUT -> "导出超时，请尝试更短的时长"
            else -> error.message ?: "Media3 导出失败"
        }
        is SecurityException -> "没有读取或保存媒体的权限"
        is OutOfMemoryError -> "内存不足，导出失败，请尝试更短的时长或更小的尺寸"
        is IOException -> error.message ?: "读写文件失败"
        else -> error.message ?: "裁剪失败，请稍后重试"
    }

    private data class ActiveTrim(
        val job: Job,
        var transformer: Transformer? = null,
        var cancelledByUser: Boolean = false,
        val conversionCancellation: ConversionCancellation = ConversionCancellation(),
    )

    private companion object {
        const val MAX_COPY_BYTES = 2L * 1024 * 1024 * 1024
        const val MIN_FREE_BYTES = 32L * 1024 * 1024
    }
}

internal class MediaTrimException(message: String) : Exception(message)

/**
 * The single Media3 edit graph used by CompositionPlayer and Transformer. CompositionPlayer
 * requires an explicit original duration for every item; Transformer also accepts it for files.
 * A speed cap avoids pathologically high output frame rates when speeding footage up.
 */
internal fun mediaTrimComposition(uri: Uri, startPositionMs: Long, endPositionMs: Long): Composition {
    return mediaTrimComposition(
        uri = uri,
        segments = listOf(TrimSegment("legacy", startPositionMs, endPositionMs)),
        sourceDurationMs = endPositionMs,
    )
}

internal fun mediaTrimComposition(
    uri: Uri,
    segments: List<TrimSegment>,
    sourceDurationMs: Long,
    hasAudio: Boolean = true,
    maximumFrameRate: Int = 60,
    canvasItems: List<MediaCanvasItem> = emptyList(),
): Composition {
    require(segments.isNotEmpty()) { "A Composition needs at least one trim segment" }
    require(sourceDurationMs > 0L) { "A Composition needs a source duration" }
    require(segments.all { it.sourceEndMs <= sourceDurationMs }) {
        "Trim segments must fit inside the source duration"
    }
    val editedMediaItems = segments.map { segment ->
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(segment.sourceStartMs)
            .setEndPositionMs(segment.sourceEndMs)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setClippingConfiguration(clipping)
            .build()
        val builder = EditedMediaItem.Builder(mediaItem)
            .setDurationUs(sourceDurationMs * 1_000L)
        if (segment.speed != 1f) {
            val speedProvider = object : SpeedProvider {
                override fun getSpeed(timeUs: Long): Float = segment.speed

                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
            }
            builder.setSpeed(
                SpeedParameters(speedProvider, /* shouldMaintainPitch= */ true),
            )
            if (maximumFrameRate > 0) builder.setFrameRate(maximumFrameRate)
        }
        builder.build()
    }
    val trackTypes = if (hasAudio) {
        setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)
    } else {
        setOf(C.TRACK_TYPE_VIDEO)
    }
    val sequence = EditedMediaItemSequence.Builder(trackTypes)
        .addItems(editedMediaItems)
        .build()
    val compositionBuilder = Composition.Builder(sequence)
    if (canvasItems.isNotEmpty()) {
        // Composition-level effects run after sequence compositing and receive the same global
        // output timestamp in CompositionPlayer and Transformer. One overlay also avoids rebuilding
        // the GL effect pipeline at every trim-segment boundary.
        compositionBuilder.setEffects(
            Effects(
                emptyList(),
                listOf<Effect>(OverlayEffect(listOf(MediaCanvasOverlay(canvasItems)))),
            ),
        )
    }
    return compositionBuilder.build()
}

/**
 * Forces the exported video encoder to the project frame size.
 *
 * For a multi-track composition whose first sequence starts with a gap, Media3 derives the
 * encoder's initial format from the first real clip (which may be a small imported clip) before the
 * composition's Presentation effect is applied, and the encoder is not resized afterwards. The
 * project size is the actual output contract, so keep it fixed here while delegating codec
 * selection and fallback to Media3's default encoder factory.
 */
private class ProjectSizeEncoderFactory(
    private val delegate: Codec.EncoderFactory,
    private val width: Int,
    private val height: Int,
) : Codec.EncoderFactory {
    private fun sized(format: Format): Format = format.buildUpon()
        .setWidth(width)
        .setHeight(height)
        .build()

    override fun createForAudioEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        delegate.createForAudioEncoding(format, logSessionId)

    override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        delegate.createForVideoEncoding(sized(format), logSessionId)

    override fun isVideoFormatSupported(format: Format): Boolean =
        delegate.isVideoFormatSupported(sized(format))

    override fun audioNeedsEncoding(): Boolean = delegate.audioNeedsEncoding()

    override fun videoNeedsEncoding(): Boolean = delegate.videoNeedsEncoding()
}
