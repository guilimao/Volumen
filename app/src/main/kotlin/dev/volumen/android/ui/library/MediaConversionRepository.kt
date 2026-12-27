package dev.volumen.android.ui.library

import android.content.Context
import android.net.Uri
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
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.MediaKind
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class MediaConversionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val converter: MediaConverter,
    private val publisher: MediaStorePublisher,
    private val downloads: DownloadRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(ConversionUiState())
    val state = mutableState.asStateFlow()
    private var cancellation: ConversionCancellation? = null

    suspend fun convert(
        task: dev.volumen.model.DownloadTask,
        output: DownloadOutput,
        action: ConversionAction,
        config: ConversionConfig,
    ): String = withContext(Dispatchers.IO) {
        if (mutableState.value.running) error("已有转换任务正在进行")
        val token = ConversionCancellation()
        cancellation = token
        mutableState.value = ConversionUiState(running = true, status = "正在准备媒体…")
        val workDir = File(context.cacheDir, "conversion/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val input = copyInput(output, workDir)
            val kind = detectKind(input, output)
            val outputDir = File(workDir, "output").apply { mkdirs() }
            val result = when (action) {
                ConversionAction.COMPRESS -> when (kind) {
                    MediaKind.IMAGE -> converter.compress(
                        input,
                        outputDir,
                        ImageCompressOptions(
                            outputFormat = parseImageFormat(config.format),
                            quality = config.qualityPreset,
                        ),
                        token,
                        onProgress = ::publishProgress,
                    )
                    MediaKind.VIDEO -> converter.compress(
                        input,
                        outputDir,
                        VideoCompressOptions(
                            outputFormat = parseVideoFormat(config.format),
                            quality = config.qualityPreset,
                        ),
                        token,
                        onProgress = ::publishProgress,
                    )
                    MediaKind.AUDIO -> converter.adjustAudio(
                        input,
                        outputDir,
                        AudioAdjustOptions(
                            outputFormat = parseAudioFormat(config.format),
                            bitrateKbps = 96,
                        ),
                        token,
                        onProgress = ::publishProgress,
                    )
                    else -> error("不支持的媒体类型")
                }
                ConversionAction.TRANSCODE -> when (kind) {
                    MediaKind.IMAGE -> converter.transcode(
                        input,
                        outputDir,
                        ImageTranscodeOptions(parseImageFormat(config.format), quality = 90),
                        token,
                        onProgress = ::publishProgress,
                    )
                    MediaKind.VIDEO -> converter.transcode(
                        input,
                        outputDir,
                        VideoTranscodeOptions(parseVideoFormat(config.format), quality = 90),
                        token,
                        onProgress = ::publishProgress,
                    )
                    MediaKind.AUDIO -> converter.adjustAudio(
                        input,
                        outputDir,
                        AudioAdjustOptions(outputFormat = parseAudioFormat(config.format)),
                        token,
                        onProgress = ::publishProgress,
                    )
                    else -> error("不支持的媒体类型")
                }
                ConversionAction.MAKE_GIF -> converter.makeGif(
                    input,
                    outputDir,
                    config.toGifOptions(),
                    token,
                    onProgress = ::publishProgress,
                )
                ConversionAction.ADJUST_AUDIO -> converter.adjustAudio(
                    input,
                    outputDir,
                    AudioAdjustOptions(
                        volume = config.audioVolume,
                        fadeInMillis = config.fadeSeconds * 1_000L,
                        fadeOutMillis = config.fadeSeconds * 1_000L,
                        outputFormat = parseAudioFormat(config.format),
                    ),
                    token,
                    onProgress = ::publishProgress,
                )
            }
            mutableState.value = mutableState.value.copy(status = "正在导出到媒体库…")
            val uri = publisher.publish(result.outputFile)
            val created = downloads.enqueue(
                DownloadRequest(
                    url = output.uri,
                    title = "${task.request.title} · ${action.label}",
                    formatSelector = "conversion",
                    formatLabel = action.label,
                    thumbnail = task.request.thumbnail,
                    engine = "FFmpeg",
                    mediaKind = when (result.mediaKind) {
                        dev.volumen.converter.MediaKind.IMAGE -> MediaKind.IMAGE
                        dev.volumen.converter.MediaKind.VIDEO -> MediaKind.VIDEO
                        dev.volumen.converter.MediaKind.AUDIO -> MediaKind.AUDIO
                    },
                ),
            )
            downloads.complete(
                created.id,
                listOf(DownloadOutput(result.outputFile.name, uri?.toString().orEmpty())),
            )
            mutableState.value = ConversionUiState(completedTaskId = created.id, status = "转换完成")
            created.id
        } catch (cancelled: CancellationException) {
            mutableState.value = ConversionUiState(error = "转换已取消")
            throw cancelled
        } catch (error: ConversionException) {
            val message = when (error.kind) {
                ConversionException.Kind.CANCELLED -> "转换已取消"
                ConversionException.Kind.FFMPEG_UNAVAILABLE -> "FFmpeg 不可用，无法执行转换"
                ConversionException.Kind.CODEC_UNAVAILABLE -> "当前 FFmpeg 不支持所需的编码或格式"
                ConversionException.Kind.UNSUPPORTED_MEDIA -> "暂不支持处理这种媒体"
                ConversionException.Kind.TIMED_OUT -> "转换超时，请尝试更短的时长或更小的尺寸"
                ConversionException.Kind.PERMISSION_DENIED -> "没有读取或保存媒体的权限"
                ConversionException.Kind.INVALID_INPUT -> "源文件无效或无法读取"
                ConversionException.Kind.INVALID_OUTPUT -> "输出文件已存在或路径无效"
                else -> error.message ?: "转换失败，请稍后重试"
            }
            mutableState.value = ConversionUiState(error = message)
            throw IllegalStateException(message, error)
        } catch (error: Exception) {
            mutableState.value = ConversionUiState(error = error.message ?: "转换失败")
            throw error
        } finally {
            cancellation = null
            workDir.deleteRecursively()
        }
    }

    fun cancel() {
        cancellation?.cancel()
    }

    /** Optional UI probe; conversion itself also probes when native GIF settings need metadata. */
    suspend fun probeGifMetadata(output: DownloadOutput): MediaMetadata? = withContext(Dispatchers.IO) {
        val workDir = File(context.cacheDir, "conversion-probe/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            converter.probeMetadata(copyInput(output, workDir))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            null
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun start(task: dev.volumen.model.DownloadTask, output: DownloadOutput, action: ConversionAction, config: ConversionConfig) {
        if (mutableState.value.running) return
        scope.launch {
            runCatching { convert(task, output, action, config) }
        }
    }

    private fun publishProgress(progress: ConversionProgress) {
        val fraction = progress.fraction
        mutableState.value = mutableState.value.copy(
            progress = fraction,
            status = if (fraction != null) "正在转换 ${(fraction * 100).toInt()}%" else "正在转换…",
        )
    }

    private fun copyInput(output: DownloadOutput, workDir: File): File {
        val extension = output.name.substringAfterLast('.', "").lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "media"
        val destination = File(workDir, "input.$extension")
        val uri = Uri.parse(output.uri)
        if (uri.scheme == "file") {
            val source = File(requireNotNull(uri.path))
            require(source.isFile) { "源文件不存在" }
            source.copyTo(destination, overwrite = true)
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("无法读取源文件")
        }
        return destination
    }

    private fun detectKind(input: File, output: DownloadOutput): MediaKind {
        if (ImageSniffer.detect(input) != null) return MediaKind.IMAGE
        val mime = context.contentResolver.getType(Uri.parse(output.uri)).orEmpty()
        return when {
            mime.startsWith("audio/") -> MediaKind.AUDIO
            mime.startsWith("image/") -> MediaKind.IMAGE
            else -> MediaKind.VIDEO
        }
    }

    private fun parseImageFormat(value: String): ImageFormat =
        ImageFormat.entries.firstOrNull { it.extension.equals(value, true) } ?: ImageFormat.JPEG

    private fun parseVideoFormat(value: String): VideoFormat =
        VideoFormat.entries.firstOrNull { it.extension.equals(value, true) } ?: VideoFormat.MP4

    private fun parseAudioFormat(value: String): AudioFormat =
        AudioFormat.entries.firstOrNull { it.extension.equals(value, true) } ?: AudioFormat.M4A

    private fun ConversionConfig.toGifOptions(): GifOptions = GifOptions(
        fps = gifFps.takeUnless { gifNativeFrameRate },
        maxWidth = gifWidth.takeUnless { gifNativeResolution },
        maxHeight = gifWidth.takeUnless { gifNativeResolution },
        durationSeconds = gifSeconds,
        fallbackFps = gifFps,
    )
}
