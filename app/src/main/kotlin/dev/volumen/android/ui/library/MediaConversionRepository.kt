package dev.volumen.android.ui.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.converter.AudioAdjustOptions
import dev.volumen.converter.AudioFormat
import dev.volumen.converter.ConversionCancellation
import dev.volumen.converter.ConversionException
import dev.volumen.converter.ConversionProgress
import dev.volumen.converter.GifOptions
import dev.volumen.converter.ImageCompressOptions
import dev.volumen.converter.ImageFormat
import dev.volumen.converter.ImageTranscodeOptions
import dev.volumen.converter.MediaMetadata
import dev.volumen.converter.MediaConverter
import dev.volumen.converter.VideoCompressOptions
import dev.volumen.converter.VideoFormat
import dev.volumen.converter.VideoTranscodeOptions
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.downloads.MediaStorePublisher
import dev.volumen.data.images.ImageSniffer
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.MediaKind
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class MediaConversionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val converter: MediaConverter,
    private val publisher: MediaStorePublisher,
    private val downloads: DownloadRepository,
    private val settingsRepository: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(ConversionUiState())
    val state = mutableState.asStateFlow()
    private val cancellation = AtomicReference<ConversionCancellation?>(null)
    private val running = AtomicBoolean(false)
    private val conversionMutex = Mutex()

    suspend fun convert(
        task: dev.volumen.model.DownloadTask,
        output: DownloadOutput,
        action: ConversionAction,
        config: ConversionConfig,
    ): String = convert(task, listOf(output), action, config)

    suspend fun convert(
        task: dev.volumen.model.DownloadTask,
        outputs: List<DownloadOutput>,
        action: ConversionAction,
        config: ConversionConfig,
    ): String {
        require(outputs.isNotEmpty()) { "没有可转换的媒体文件" }
        if (!running.compareAndSet(false, true)) error("已有转换任务正在进行")
        val token = ConversionCancellation()
        cancellation.set(token)
        mutableState.value = ConversionUiState(running = true, status = "正在准备媒体…")
        return convertClaimed(task, outputs, action, config, token)
    }

    /**
     * Starts a conversion in the repository scope. Returns false when another conversion is
     * already running so callers can keep their dialog open instead of closing it silently.
     */
    fun start(
        task: dev.volumen.model.DownloadTask,
        output: DownloadOutput,
        action: ConversionAction,
        config: ConversionConfig,
    ): Boolean = start(task, listOf(output), action, config)

    fun start(
        task: dev.volumen.model.DownloadTask,
        outputs: List<DownloadOutput>,
        action: ConversionAction,
        config: ConversionConfig,
    ): Boolean {
        if (outputs.isEmpty()) {
            mutableState.update { it.copy(error = "没有可转换的媒体文件") }
            return false
        }
        if (!running.compareAndSet(false, true)) {
            mutableState.update { current ->
                if (current.running) current.copy(error = "已有转换任务正在进行") else current
            }
            return false
        }
        val token = ConversionCancellation()
        cancellation.set(token)
        mutableState.value = ConversionUiState(running = true, status = "正在准备媒体…")
        scope.launch {
            runCatching { convertClaimed(task, outputs, action, config, token) }
        }
        return true
    }

    private suspend fun convertClaimed(
        task: dev.volumen.model.DownloadTask,
        outputs: List<DownloadOutput>,
        action: ConversionAction,
        config: ConversionConfig,
        token: ConversionCancellation,
    ): String {
        try {
            return withContext(Dispatchers.IO) {
                conversionMutex.withLock {
                    runConversion(task, outputs, action, config, token)
                }
            }
        } finally {
            if (cancellation.compareAndSet(token, null)) {
                running.set(false)
                mutableState.update { current ->
                    if (current.running) {
                        current.copy(
                            running = false,
                            error = current.error ?: if (token.isCancelled) {
                                "转换已取消"
                            } else {
                                "转换失败，请稍后重试"
                            },
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    private suspend fun runConversion(
        task: dev.volumen.model.DownloadTask,
        outputs: List<DownloadOutput>,
        action: ConversionAction,
        config: ConversionConfig,
        token: ConversionCancellation,
    ): String {
        val workDir = File(context.cacheDir, "conversion/${UUID.randomUUID()}").apply { mkdirs() }
        var publishedUri: Uri? = null
        var createdTaskId: String? = null
        try {
            checkCancelled(token)
            // A single GIF is read straight from its source (local file or content URI), so large
            // animated GIFs are never copied into the conversion cache.
            val singleOutput = outputs.singleOrNull()
            val directGifSource = if (action == ConversionAction.MAKE_GIF && singleOutput != null) {
                GifSource.from(context, singleOutput)?.takeIf { source ->
                    try {
                        readGifHeader(source) != null
                    } catch (error: SecurityException) {
                        throw error
                    } catch (_: Exception) {
                        false
                    }
                }
            } else {
                null
            }
            val inputs = when {
                directGifSource != null -> emptyList()
                action == ConversionAction.MAKE_GIF && outputs.size > 1 -> copyInputs(outputs, workDir, token)
                else -> listOf(
                    copyInput(
                        output = outputs.single(),
                        workDir = workDir,
                        token = token,
                        onProgress = { copiedBytes, totalBytes ->
                            publishCopyProgress(token, "正在准备媒体…", copiedBytes, totalBytes)
                        },
                    ),
                )
            }
            currentCoroutineContext().ensureActive()
            checkCancelled(token)
            val input = inputs.firstOrNull()
            val outputDir = File(workDir, "output").apply { mkdirs() }
            val result = if (directGifSource != null) {
                // FFmpeg only decodes the first frame of GIF inputs, so animated GIFs are decoded
                // frame-by-frame and re-encoded from timestamped PNGs.
                makeGifFromAnimatedGif(
                    source = directGifSource,
                    outputDirectory = outputDir,
                    workDir = workDir,
                    options = config.toGifOptions(),
                    token = token,
                    materializeFallback = {
                        materializeGifFallback(
                            source = directGifSource,
                            output = requireNotNull(singleOutput),
                            workDir = workDir,
                            token = token,
                        )
                    },
                )
            } else {
                val inputFile = requireNotNull(input)
                val kind = detectKind(inputFile, outputs.first())
                when (action) {
                    ConversionAction.COMPRESS -> when (kind) {
                        MediaKind.IMAGE -> converter.compress(
                            inputFile,
                            outputDir,
                            ImageCompressOptions(
                                outputFormat = parseImageFormat(config.format),
                                quality = config.qualityPreset,
                            ),
                            token,
                            onProgress = { publishProgress(token, it) },
                        )
                        MediaKind.VIDEO -> converter.compress(
                            inputFile,
                            outputDir,
                            VideoCompressOptions(
                                outputFormat = parseVideoFormat(config.format),
                                quality = config.qualityPreset,
                            ),
                            token,
                            onProgress = { publishProgress(token, it) },
                        )
                        MediaKind.AUDIO -> converter.adjustAudio(
                            inputFile,
                            outputDir,
                            AudioAdjustOptions(
                                outputFormat = parseAudioFormat(config.format),
                                bitrateKbps = 96,
                            ),
                            token,
                            onProgress = { publishProgress(token, it) },
                        )
                        else -> error("不支持的媒体类型")
                    }
                    ConversionAction.TRANSCODE -> when (kind) {
                        MediaKind.IMAGE -> converter.transcode(
                            inputFile,
                            outputDir,
                            ImageTranscodeOptions(parseImageFormat(config.format), quality = 90),
                            token,
                            onProgress = { publishProgress(token, it) },
                        )
                        MediaKind.VIDEO -> converter.transcode(
                            inputFile,
                            outputDir,
                            VideoTranscodeOptions(parseVideoFormat(config.format), quality = 90),
                            token,
                            onProgress = { publishProgress(token, it) },
                        )
                        MediaKind.AUDIO -> converter.adjustAudio(
                            inputFile,
                            outputDir,
                            AudioAdjustOptions(outputFormat = parseAudioFormat(config.format)),
                            token,
                            onProgress = { publishProgress(token, it) },
                        )
                        else -> error("不支持的媒体类型")
                    }
                    ConversionAction.MAKE_GIF -> {
                        val options = config.toGifOptions()
                        if (inputs.size > 1) {
                            validateImageSequence(inputs, token)
                            converter.makeGif(
                                inputs,
                                outputDir,
                                options,
                                token,
                                onProgress = { publishProgress(token, it) },
                            )
                        } else {
                            converter.makeGif(
                                inputFile,
                                outputDir,
                                options,
                                token,
                                onProgress = { publishProgress(token, it) },
                            )
                        }
                    }
                    ConversionAction.ADJUST_AUDIO -> converter.adjustAudio(
                        inputFile,
                        outputDir,
                        AudioAdjustOptions(
                            volume = config.audioVolume,
                            fadeInMillis = config.fadeSeconds * 1_000L,
                            fadeOutMillis = config.fadeSeconds * 1_000L,
                            outputFormat = parseAudioFormat(config.format),
                        ),
                        token,
                        onProgress = { publishProgress(token, it) },
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            checkCancelled(token)
            publishStatus(token, "正在导出到媒体库…")
            val saveFolder = settingsRepository.settings.first().saveFolder
            val preferredKind = result.mediaKind.toModelKind()
            val published = publisher.publish(result.outputFile, saveFolder, preferredKind)
            publishedUri = published.uri
            currentCoroutineContext().ensureActive()
            checkCancelled(token)
            val created = downloads.enqueue(
                DownloadRequest(
                    url = outputs.first().uri,
                    title = "${task.request.title} · ${action.label}",
                    formatSelector = "conversion",
                    formatLabel = action.label,
                    thumbnail = task.request.thumbnail,
                    engine = "FFmpeg",
                    mediaKind = preferredKind,
                ),
            )
            createdTaskId = created.id
            downloads.complete(
                created.id,
                listOf(DownloadOutput(published.displayName, published.uri.toString())),
            )
            createdTaskId = null
            publishedUri = null
            if (cancellation.get() === token) {
                mutableState.value = ConversionUiState(completedTaskId = created.id, status = "转换完成")
            }
            return created.id
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { rollback(publishedUri, createdTaskId) }
            if (cancellation.get() === token) {
                mutableState.value = ConversionUiState(error = "转换已取消")
            }
            throw cancelled
        } catch (error: ConversionException) {
            withContext(NonCancellable) { rollback(publishedUri, createdTaskId) }
            val message = if (token.isCancelled) "转换已取消" else conversionErrorMessage(error)
            if (cancellation.get() === token) {
                mutableState.value = ConversionUiState(error = message)
            }
            throw IllegalStateException(message, error)
        } catch (error: Throwable) {
            withContext(NonCancellable) { rollback(publishedUri, createdTaskId) }
            val message = when {
                token.isCancelled -> "转换已取消"
                error is OutOfMemoryError -> "内存不足，转换失败"
                error is MediaTrimException -> error.message ?: "转换失败"
                error is SecurityException -> "没有读取或保存媒体的权限"
                else -> error.message ?: "转换失败"
            }
            if (cancellation.get() === token) {
                mutableState.value = ConversionUiState(error = message)
            }
            if (error is Error && error !is OutOfMemoryError) throw error
            throw IllegalStateException(message, error)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private suspend fun rollback(publishedUri: Uri?, createdTaskId: String?) {
        createdTaskId?.let { id -> runCatching { downloads.delete(id) } }
        publishedUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
    }

    fun cancel() {
        cancellation.get()?.cancel()
    }

    /** Optional UI probe; conversion itself also probes when native GIF settings need metadata. */
    suspend fun probeGifMetadata(output: DownloadOutput): MediaMetadata? = withContext(Dispatchers.IO) {
        val token = ConversionCancellation()
        val cancellationHandle = currentCoroutineContext().job.invokeOnCompletion { token.cancel() }
        var workDir: File? = null
        try {
            // GIF sources are inspected through GifDrawable directly; never copy them to the cache.
            val gifSource = GifSource.from(context, output)
            if (gifSource != null &&
                runCatching { readGifHeader(gifSource) != null }.getOrDefault(false)
            ) {
                // A valid GIF header means this is a GIF; never fall back to copying the whole
                // file into the cache just because the optional metadata probe failed.
                return@withContext runCatching { gifSourceMetadata(gifSource) }.getOrNull()
            }
            val uri = Uri.parse(output.uri)
            val file = if (uri.scheme == "file") {
                val source = uri.path?.let(::File)
                if (source == null || !source.isFile) return@withContext null
                if (source.length() > MAX_COPY_BYTES) return@withContext null
                source
            } else {
                val directory = File(context.cacheDir, "conversion-probe/${UUID.randomUUID()}").apply { mkdirs() }
                workDir = directory
                copyInput(output, directory, baseName = "probe", token = token)
            }
            converter.probeMetadata(file, token)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        } finally {
            cancellationHandle.dispose()
            workDir?.let { directory -> runCatching { directory.deleteRecursively() } }
        }
    }

    private fun gifSourceMetadata(source: GifSource): MediaMetadata? {
        val info = inspectGif(source) ?: return null
        if (info.header.width <= 0 || info.header.height <= 0) return null
        val durationSeconds = info.durationMs / 1_000.0
        val fps = if (info.durationMs > 0L) info.frameCount * 1_000.0 / info.durationMs else null
        return MediaMetadata(
            width = info.header.width,
            height = info.header.height,
            fps = fps?.takeIf { it.isFinite() && it > 0.0 },
            durationSeconds = durationSeconds.takeIf { it.isFinite() && it >= 0.0 },
            // GIF sources always go through the animated path, matching the FFmpeg probe.
            isStillImage = false,
        )
    }

    private fun checkCancelled(token: ConversionCancellation) {
        if (token.isCancelled) {
            throw ConversionException(ConversionException.Kind.CANCELLED, "转换已取消")
        }
    }

    private fun publishStatus(token: ConversionCancellation, status: String) {
        mutableState.update { current ->
            if (cancellation.get() === token && current.running) current.copy(status = status) else current
        }
    }

    private fun publishProgress(token: ConversionCancellation, progress: ConversionProgress) {
        if (cancellation.get() !== token) return
        val fraction = progress.fraction?.coerceIn(0f, 1f)
        mutableState.update { current ->
            if (cancellation.get() !== token || !current.running) {
                current
            } else {
                current.copy(
                    progress = fraction,
                    status = if (fraction != null) "正在转换 ${(fraction * 100).toInt()}%" else "正在转换…",
                )
            }
        }
    }

    /** Reports cache-copy progress through the existing progress/status fields. */
    private fun publishCopyProgress(
        token: ConversionCancellation,
        label: String,
        copiedBytes: Long,
        totalBytes: Long?,
        baseFraction: Float = 0f,
        spanFraction: Float = 1f,
    ) {
        if (cancellation.get() !== token) return
        val fileFraction = totalBytes?.takeIf { it > 0L }?.let { total ->
            (copiedBytes.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()
        }
        val fraction = fileFraction?.let { (baseFraction + it * spanFraction).coerceIn(0f, 1f) }
        val status = if (fileFraction != null) {
            "$label ${(fileFraction * 100).toInt()}%"
        } else {
            "$label ${formatByteCount(copiedBytes)}"
        }
        mutableState.update { current ->
            if (cancellation.get() !== token || !current.running) {
                current
            } else {
                current.copy(progress = fraction, status = status)
            }
        }
    }

    private fun formatByteCount(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        val megabytes = safeBytes / (1024.0 * 1024.0)
        return if (megabytes >= 1.0) {
            String.format(Locale.ROOT, "%.1f MB", megabytes)
        } else {
            "${safeBytes / 1024L} KB"
        }
    }

    private suspend fun makeGifFromAnimatedGif(
        source: GifSource,
        outputDirectory: File,
        workDir: File,
        options: GifOptions,
        token: ConversionCancellation,
        materializeFallback: suspend () -> File,
    ): dev.volumen.converter.ConversionResult {
        publishStatus(token, "正在读取 GIF 信息…")
        val info = inspectGif(source)
        if (info == null || info.durationMs <= 0L) {
            // Files the native decoder rejects keep the old FFmpeg behavior; only this fallback
            // materializes a local copy when the source is a content URI.
            val fallbackInput = materializeFallback()
            return withContext(Dispatchers.IO) {
                converter.makeGif(
                    fallbackInput,
                    outputDirectory,
                    options,
                    token,
                    onProgress = { publishProgress(token, it) },
                )
            }
        }
        checkCancelled(token)
        publishStatus(token, "正在解码 GIF 动画帧…")
        val framesDirectory = File(workDir, "gif-frames").apply { mkdirs() }
        val extracted = GifFrameExporter.extract(
            input = source,
            outputDirectory = framesDirectory,
            segments = listOf(TrimSegment("all", 0L, info.durationMs)),
            canvasItems = emptyList(),
            fallbackFps = GifOptions.DEFAULT_GIF_FPS,
            cancellation = token,
            maxSelectedFrames = MAX_CONVERSION_GIF_FRAMES,
            maxTotalPixels = MAX_CONVERSION_GIF_PIXELS,
        )
        currentCoroutineContext().ensureActive()
        checkCancelled(token)
        val gifOptions = options.copy(
            frameDurationsMillis = extracted.frames.map { it.durationMillis },
            outputFileName = options.outputFileName,
            fallbackFps = extracted.averageFps,
        )
        return withContext(Dispatchers.IO) {
            converter.makeGif(
                inputs = extracted.frames.map { it.file },
                outputDirectory = outputDirectory,
                options = gifOptions,
                cancellation = token,
                onProgress = { publishProgress(token, it) },
            )
        }
    }

    private suspend fun materializeGifFallback(
        source: GifSource,
        output: DownloadOutput,
        workDir: File,
        token: ConversionCancellation,
    ): File = when (source) {
        is GifSource.LocalFile -> source.file
        is GifSource.ContentUri -> copyInput(
            output = output,
            workDir = workDir,
            token = token,
            onProgress = { copiedBytes, totalBytes ->
                publishCopyProgress(token, "正在准备媒体…", copiedBytes, totalBytes)
            },
        )
    }

    private suspend fun copyInputs(
        outputs: List<DownloadOutput>,
        workDir: File,
        token: ConversionCancellation,
    ): List<File> {
        if (outputs.size > MAX_IMAGE_SEQUENCE_INPUTS) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "图片序列最多支持 $MAX_IMAGE_SEQUENCE_INPUTS 张",
            )
        }
        return outputs.mapIndexed { index, output ->
            currentCoroutineContext().ensureActive()
            checkCancelled(token)
            val label = "正在准备第 ${index + 1}/${outputs.size} 张图片…"
            publishStatus(token, label)
            val baseFraction = index.toFloat() / outputs.size
            val spanFraction = 1f / outputs.size
            copyInput(
                output = output,
                workDir = workDir,
                baseName = "input-${String.format(Locale.ROOT, "%04d", index)}",
                token = token,
                onProgress = { copiedBytes, totalBytes ->
                    publishCopyProgress(
                        token = token,
                        label = label,
                        copiedBytes = copiedBytes,
                        totalBytes = totalBytes,
                        baseFraction = baseFraction,
                        spanFraction = spanFraction,
                    )
                },
            )
        }
    }

    private suspend fun validateImageSequence(inputs: List<File>, token: ConversionCancellation) {
        inputs.forEach { file ->
            currentCoroutineContext().ensureActive()
            checkCancelled(token)
            val format = ImageSniffer.detect(file)
            if (format == null || format == dev.volumen.data.images.ImageFormat.GIF ||
                format == dev.volumen.data.images.ImageFormat.APNG
            ) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "图片序列只支持静态 JPEG、PNG 或 WebP 图片",
                )
            }
            val metadata = converter.probeMetadata(file, token)
            if (metadata?.isStillImage != true) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "图片序列不能包含动画图片",
                )
            }
        }
    }

    private suspend fun copyInput(
        output: DownloadOutput,
        workDir: File,
        baseName: String? = null,
        token: ConversionCancellation? = null,
        onProgress: (copiedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> },
    ): File {
        currentCoroutineContext().ensureActive()
        token?.let(::checkCancelled)
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw ConversionException(ConversionException.Kind.IO_ERROR, "无法创建转换临时目录")
        }
        val extension = output.name.substringAfterLast('.', "")
            .lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "media"
        val destination = File(workDir, "${baseName ?: "input"}.$extension")
        val uri = Uri.parse(output.uri)
        try {
            when (uri.scheme) {
                "file" -> {
                    val source = File(requireNotNull(uri.path))
                    if (!source.isFile) {
                        throw ConversionException(ConversionException.Kind.INVALID_INPUT, "源文件不存在")
                    }
                    val length = source.length()
                    if (length > MAX_COPY_BYTES) {
                        throw ConversionException(
                            ConversionException.Kind.INVALID_INPUT,
                            "源文件过大，无法转换",
                        )
                    }
                    ensureSpace(workDir, length, token)
                    source.inputStream().use { input ->
                        copyStream(input, destination, token, length, onProgress)
                    }
                }
                "content" -> {
                    val knownSize = queryContentSize(uri)
                    if (knownSize != null && knownSize > MAX_COPY_BYTES) {
                        throw ConversionException(
                            ConversionException.Kind.INVALID_INPUT,
                            "源文件过大，无法转换",
                        )
                    }
                    ensureSpace(workDir, knownSize ?: 0L, token)
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw ConversionException(ConversionException.Kind.INVALID_INPUT, "无法读取源文件")
                    input.use { stream ->
                        copyStream(stream, destination, token, knownSize, onProgress)
                    }
                }
                else -> throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "不支持的源文件地址",
                )
            }
        } catch (error: ConversionException) {
            throw error
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (token?.isCancelled == true) {
                throw ConversionException(ConversionException.Kind.CANCELLED, "转换已取消", error)
            }
            throw ConversionException(
                ConversionException.Kind.IO_ERROR,
                "无法读取源文件：${error.message ?: "未知错误"}",
                error,
            )
        }
        if (!destination.isFile || destination.length() <= 0L) {
            throw ConversionException(ConversionException.Kind.INVALID_INPUT, "源文件为空或无法读取")
        }
        return destination
    }

    private suspend fun copyStream(
        input: InputStream,
        destination: File,
        token: ConversionCancellation?,
        totalBytes: Long? = null,
        onProgress: (copiedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> },
    ) {
        var copiedBytes = 0L
        var lastReportedBytes = 0L
        var lastReportedAt = 0L
        fun report(force: Boolean = false) {
            val now = System.nanoTime()
            if (force ||
                copiedBytes - lastReportedBytes >= COPY_PROGRESS_BYTES ||
                now - lastReportedAt >= COPY_PROGRESS_INTERVAL_NANOS
            ) {
                lastReportedBytes = copiedBytes
                lastReportedAt = now
                runCatching { onProgress(copiedBytes, totalBytes) }
            }
        }
        try {
            report(force = true)
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    token?.let(::checkCancelled)
                    val read = input.read(buffer)
                    if (read < 0) break
                    copiedBytes += read
                    if (copiedBytes > MAX_COPY_BYTES) {
                        throw ConversionException(
                            ConversionException.Kind.INVALID_INPUT,
                            "源文件过大，无法转换",
                        )
                    }
                    output.write(buffer, 0, read)
                    report()
                }
            }
            report(force = true)
        } catch (error: ConversionException) {
            throw error
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (token?.isCancelled == true) {
                throw ConversionException(ConversionException.Kind.CANCELLED, "转换已取消", error)
            }
            throw error
        }
    }

    private fun ensureSpace(directory: File, requiredBytes: Long, token: ConversionCancellation?) {
        if (requiredBytes <= 0L) return
        token?.let(::checkCancelled)
        if (directory.usableSpace < requiredBytes + MIN_FREE_BYTES) {
            throw ConversionException(ConversionException.Kind.IO_ERROR, "设备剩余空间不足，无法转换")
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

    private fun detectKind(input: File, output: DownloadOutput): MediaKind {
        if (ImageSniffer.detect(input) != null) return MediaKind.IMAGE
        val uri = Uri.parse(output.uri)
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val extension = output.name.substringAfterLast('.', "")
            .lowercase()
            .ifBlank {
                uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
            }
        return when {
            mime.startsWith("audio/") -> MediaKind.AUDIO
            mime.startsWith("image/") -> MediaKind.IMAGE
            mime.startsWith("video/") -> MediaKind.VIDEO
            extension in AUDIO_EXTENSIONS -> MediaKind.AUDIO
            extension in IMAGE_EXTENSIONS -> MediaKind.IMAGE
            else -> MediaKind.VIDEO
        }
    }

    private fun parseImageFormat(value: String): ImageFormat =
        ImageFormat.entries.firstOrNull { it.extension.equals(value, true) } ?: ImageFormat.JPEG

    private fun parseVideoFormat(value: String): VideoFormat =
        VideoFormat.entries.firstOrNull { it.extension.equals(value, true) } ?: VideoFormat.MP4

    private fun parseAudioFormat(value: String): AudioFormat =
        AudioFormat.entries.firstOrNull { it.extension.equals(value, true) } ?: AudioFormat.M4A

    private fun dev.volumen.converter.MediaKind.toModelKind(): MediaKind = when (this) {
        dev.volumen.converter.MediaKind.IMAGE -> MediaKind.IMAGE
        dev.volumen.converter.MediaKind.VIDEO -> MediaKind.VIDEO
        dev.volumen.converter.MediaKind.AUDIO -> MediaKind.AUDIO
    }

    private fun conversionErrorMessage(error: ConversionException): String = when (error.kind) {
        ConversionException.Kind.CANCELLED -> "转换已取消"
        ConversionException.Kind.FFMPEG_UNAVAILABLE -> "FFmpeg 不可用，无法执行转换"
        ConversionException.Kind.CODEC_UNAVAILABLE -> "当前 FFmpeg 不支持所需的编码或格式"
        ConversionException.Kind.UNSUPPORTED_MEDIA -> "暂不支持处理这种媒体"
        ConversionException.Kind.TIMED_OUT -> "转换超时，请尝试更短的时长或更小的尺寸"
        ConversionException.Kind.PERMISSION_DENIED -> "没有读取或保存媒体的权限"
        ConversionException.Kind.INVALID_INPUT -> error.message ?: "转换参数无效"
        ConversionException.Kind.INVALID_OUTPUT -> "输出文件已存在或路径无效"
        else -> error.message ?: "转换失败，请稍后重试"
    }

    private companion object {
        const val MAX_IMAGE_SEQUENCE_INPUTS = 300
        const val MAX_COPY_BYTES = 2L * 1024 * 1024 * 1024
        const val MIN_FREE_BYTES = 32L * 1024 * 1024
        const val MAX_CONVERSION_GIF_FRAMES = 1_200
        const val MAX_CONVERSION_GIF_PIXELS = 512L * 1024 * 1024
        const val COPY_PROGRESS_BYTES = 512L * 1024
        const val COPY_PROGRESS_INTERVAL_NANOS = 100_000_000L

        val AUDIO_EXTENSIONS = setOf("m4a", "mp3", "aac", "opus", "ogg", "flac", "wav", "mka", "weba")
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "apng", "webp", "bmp", "heic", "heif", "gif")
    }
}
