package dev.volumen.converter

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lightweight FFmpeg-backed conversion API.
 *
 * The [Context] constructor resolves the `libffmpeg.so` executable already packaged by
 * `:core:native`. The [File] constructor is useful for host tests or an explicitly supplied
 * executable. Every operation returns only after FFmpeg has exited successfully and the output
 * has been published in the requested directory.
 */
class MediaConverter(private val ffmpegExecutable: File) {
    constructor(context: Context) : this(
        File(context.applicationContext.applicationInfo.nativeLibraryDir, FFMPEG_FILE_NAME),
    )

    private val commandBuilder = FfmpegCommandBuilder
    private val runner = FfmpegRunner(ffmpegExecutable)
    private val metadataProbe = FfmpegMetadataProbe(ffmpegExecutable)

    val isAvailable: Boolean
        get() = ffmpegExecutable.isFile && ffmpegExecutable.canExecute()

    /**
     * Reads display width/height, fps and duration without producing an output file.
     * Returns null when FFmpeg cannot provide reliable video metadata.
     */
    suspend fun probeMetadata(
        input: File,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_PROBE_TIMEOUT_MILLIS,
    ): MediaMetadata? {
        ConversionFiles.validateInput(input, MediaKind.IMAGE, MediaKind.VIDEO)
        return metadataProbe.probe(input.absoluteFile, cancellation, timeoutMillis)
    }

    suspend fun compress(
        input: File,
        outputDirectory: File,
        options: ImageCompressOptions,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateImageCapableInput(input)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "compressed",
        )
        val arguments = commandBuilder.image(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.IMAGE, cancellation, timeoutMillis, null, onProgress)
    }

    suspend fun compress(
        input: File,
        outputDirectory: File,
        options: VideoCompressOptions,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateInput(input, MediaKind.VIDEO)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "compressed",
        )
        val arguments = commandBuilder.video(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.VIDEO, cancellation, timeoutMillis, null, onProgress)
    }

    suspend fun compress(
        input: File,
        outputDirectory: File,
        options: AudioCompressOptions,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateInput(input, MediaKind.AUDIO)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "compressed",
        )
        val arguments = commandBuilder.audio(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.AUDIO, cancellation, timeoutMillis, null, onProgress)
    }

    suspend fun transcode(
        input: File,
        outputDirectory: File,
        options: ImageTranscodeOptions,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateImageCapableInput(input)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "transcoded",
        )
        val arguments = commandBuilder.image(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.IMAGE, cancellation, timeoutMillis, null, onProgress)
    }

    suspend fun transcode(
        input: File,
        outputDirectory: File,
        options: VideoTranscodeOptions,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateInput(input, MediaKind.VIDEO)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "transcoded",
        )
        val arguments = commandBuilder.video(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.VIDEO, cancellation, timeoutMillis, null, onProgress)
    }

    suspend fun transcode(
        input: File,
        outputDirectory: File,
        options: AudioTranscodeOptions,
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateInput(input, MediaKind.AUDIO)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "transcoded",
        )
        val arguments = commandBuilder.audio(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.AUDIO, cancellation, timeoutMillis, null, onProgress)
    }

    /** Makes a GIF from a short video or an animated/multi-frame image file. */
    suspend fun makeGif(
        input: File,
        outputDirectory: File,
        options: GifOptions = GifOptions(),
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateInput(input, MediaKind.IMAGE, MediaKind.VIDEO)
        val metadata = probeMetadata(input, cancellation, timeoutMillis)
        metadata?.let { source ->
            if (source.width.toLong() * source.height > MAX_SOURCE_PIXELS) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Source dimensions are too large for animation",
                )
            }
        }
        validateAnimationOptions(options, metadata)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.format.extension,
            suffix = "animation",
        )
        val arguments = commandBuilder.gifFromMedia(input.absoluteFile, output, options, metadata)
        val knownDuration = animationDurationMillis(options, metadata, input)
        val outputKind = animationOutputKind(options)
        return runner.run(arguments, output, outputKind, cancellation, timeoutMillis, knownDuration, onProgress)
    }

    /** Makes a GIF from an ordered sequence of JPEG, PNG, or WebP still images. */
    suspend fun makeGif(
        inputs: List<File>,
        outputDirectory: File,
        options: GifOptions = GifOptions(),
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        if (inputs.isEmpty()) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "GIF image sequences require at least one image",
            )
        }
        if (inputs.size > MAX_SEQUENCE_FRAMES) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "Image sequence must contain at most $MAX_SEQUENCE_FRAMES frames",
            )
        }
        inputs.forEach { ConversionFiles.validateInput(it, MediaKind.IMAGE) }
        val sourceMetadata = probeMetadata(inputs.first(), cancellation, timeoutMillis)
        sourceMetadata?.let { source ->
            val pixels = source.width.toLong() * source.height
            if (pixels > MAX_SOURCE_PIXELS) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Source frame dimensions are too large for animation",
                )
            }
            if (pixels * inputs.size > MAX_SEQUENCE_PIXELS) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Image sequence is too large for animation",
                )
            }
        }
        val metadata = sourceMetadata?.let { source ->
            if (options.format == AnimationFormat.MP4) {
                source.copy(
                    width = source.width.roundDownToEven(),
                    height = source.height.roundDownToEven(),
                )
            } else {
                source
            }
        }
        validateAnimationOptions(options, metadata, sequence = true)
        validateSequenceDurations(options, inputs.size)
        val output = ConversionFiles.resolveOutput(
            input = inputs.first(),
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.format.extension,
            suffix = "animation",
        )
        val durations = options.frameDurationsMillis
        val absoluteInputs = inputs.map(File::getAbsoluteFile)
        val baseDuration = durations?.sum() ?: (inputs.size * options.frameDurationMillis)
        val rangeStartMillis = (options.startSeconds ?: 0.0) * 1_000
        if (rangeStartMillis >= baseDuration ||
            options.durationSeconds?.let { rangeStartMillis + it * 1_000 > baseDuration + 100 } == true
        ) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "Selected range exceeds the image sequence duration",
            )
        }
        val knownDuration = (
            (options.durationSeconds?.times(1_000) ?: baseDuration.toDouble()) /
                options.speed * loopMultiplier(options)
            ).toLong()
        if (durations != null && options.format == AnimationFormat.GIF) {
            return renderTimestampedGif(
                inputs = absoluteInputs,
                durations = durations,
                output = output,
                options = options,
                cancellation = cancellation,
                timeoutMillis = timeoutMillis,
                totalDurationMillis = knownDuration,
                onProgress = onProgress,
            )
        }
        val loopMp4Sequence = options.format == AnimationFormat.MP4 &&
            options.loopMode == AnimationLoopMode.CUSTOM && options.loopCount > 1
        val renderOutput = if (loopMp4Sequence) {
            File(requireNotNull(output.parentFile), "${output.nameWithoutExtension}-base.mp4")
        } else {
            output
        }
        val renderOptions = if (loopMp4Sequence) options.copy(loopMode = AnimationLoopMode.ONCE) else options
        val arguments = commandBuilder.gifFromImages(absoluteInputs, renderOutput, renderOptions, metadata)
        return if (loopMp4Sequence) {
            val renderDurationMillis = (
                (options.durationSeconds?.times(1_000) ?: baseDuration.toDouble()) / options.speed
                ).toLong()
            runner.run(
                arguments,
                renderOutput,
                MediaKind.VIDEO,
                cancellation,
                timeoutMillis,
                renderDurationMillis,
                onProgress,
            )
            try {
                val loopArguments = commandBuilder.mp4Loop(renderOutput, output, options.loopCount)
                runner.run(
                    loopArguments,
                    output,
                    MediaKind.VIDEO,
                    cancellation,
                    timeoutMillis,
                    knownDuration,
                    onProgress,
                )
            } finally {
                renderOutput.delete()
            }
        } else {
            runner.run(arguments, output, animationOutputKind(options), cancellation, timeoutMillis, knownDuration, onProgress)
        }
    }

    /**
     * Timestamped GIFs need files named frame-%04d.<ext> whose mtimes encode frame durations.
     * Frames are staged into a converter-owned temporary directory so the caller's input
     * directory is never modified, then removed in finally.
     */
    private suspend fun renderTimestampedGif(
        inputs: List<File>,
        durations: List<Long>,
        output: File,
        options: GifOptions,
        cancellation: ConversionCancellation?,
        timeoutMillis: Long,
        totalDurationMillis: Long,
        onProgress: (ConversionProgress) -> Unit,
    ): ConversionResult = withContext(Dispatchers.IO) {
        val outputParent = output.parentFile
            ?: throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file has no parent directory",
            )
        val extension = inputs.map { it.extension.lowercase(Locale.ROOT) }.distinct().singleOrNull()
            ?: throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "Timestamped GIF frames must share the same image format",
            )
        val stagingDirectory = try {
            Files.createTempDirectory(outputParent.toPath(), ".volumen-frames-").toFile()
        } catch (error: IOException) {
            throw ConversionException(
                ConversionException.Kind.IO_ERROR,
                "Could not create temporary frame directory: ${error.message ?: error.javaClass.simpleName}",
                cause = error,
            )
        } catch (error: SecurityException) {
            throw ConversionException(
                ConversionException.Kind.IO_ERROR,
                "Could not create temporary frame directory: ${error.message ?: error.javaClass.simpleName}",
                cause = error,
            )
        }
        try {
            val staged = ArrayList<File>(inputs.size)
            var timestampMillis = STAGING_BASE_EPOCH_MILLIS
            inputs.forEachIndexed { index, input ->
                if (cancellation?.isCancelled == true) {
                    throw ConversionException(ConversionException.Kind.CANCELLED, "Conversion was cancelled")
                }
                val target = File(stagingDirectory, String.format(Locale.ROOT, "frame-%04d.%s", index, extension))
                try {
                    input.copyTo(target, overwrite = true)
                } catch (error: IOException) {
                    throw ConversionException(
                        ConversionException.Kind.IO_ERROR,
                        "Could not stage GIF frame: ${error.message ?: error.javaClass.simpleName}",
                        cause = error,
                    )
                }
                if (!target.setLastModified(timestampMillis)) {
                    throw ConversionException(
                        ConversionException.Kind.IO_ERROR,
                        "Could not set GIF frame timestamp",
                    )
                }
                staged += target
                timestampMillis += durations[index]
            }
            // The sentinel lives in the converter-owned staging directory so FFmpeg can derive
            // the last frame's duration without touching the caller's files.
            val sentinel = File(
                stagingDirectory,
                String.format(Locale.ROOT, "frame-%04d.%s", inputs.size, extension),
            )
            try {
                inputs.last().copyTo(sentinel, overwrite = true)
            } catch (error: IOException) {
                throw ConversionException(
                    ConversionException.Kind.IO_ERROR,
                    "Could not stage GIF frame: ${error.message ?: error.javaClass.simpleName}",
                    cause = error,
                )
            }
            if (!sentinel.setLastModified(timestampMillis)) {
                throw ConversionException(
                    ConversionException.Kind.IO_ERROR,
                    "Could not set GIF frame timestamp",
                )
            }
            if (cancellation?.isCancelled == true) {
                throw ConversionException(ConversionException.Kind.CANCELLED, "Conversion was cancelled")
            }
            val arguments = commandBuilder.gifFromTimestampedImages(staged, output, options)
            runner.run(
                arguments,
                output,
                MediaKind.IMAGE,
                cancellation,
                timeoutMillis,
                totalDurationMillis,
                onProgress,
            )
        } finally {
            runCatching { stagingDirectory.deleteRecursively() }
        }
    }

    private fun animationDurationMillis(options: GifOptions, metadata: MediaMetadata?, input: File): Long? {
        val seconds = if (metadata?.isStillImage == true || ConversionFiles.isStillImage(input)) {
            options.durationSeconds ?: 3.0
        } else {
            options.durationSeconds ?: metadata?.durationSeconds
        }
        val resolvedSeconds = seconds ?: return null
        return (resolvedSeconds / options.speed * loopMultiplier(options) * 1_000).toLong()
    }

    private fun animationOutputKind(options: GifOptions): MediaKind =
        if (options.format == AnimationFormat.MP4) MediaKind.VIDEO else MediaKind.IMAGE

    private fun loopMultiplier(options: GifOptions): Int =
        if (options.format == AnimationFormat.MP4 && options.loopMode == AnimationLoopMode.CUSTOM) {
            options.loopCount
        } else {
            1
        }

    private fun Int.roundDownToEven(): Int = (this / 2 * 2).coerceAtLeast(2)

    /**
     * Adjusts volume/fades and encodes M4A. Video inputs are accepted and only their first
     * audio stream is mapped, which also covers audio extraction.
     */
    suspend fun adjustAudio(
        input: File,
        outputDirectory: File,
        options: AudioAdjustOptions = AudioAdjustOptions(),
        cancellation: ConversionCancellation? = null,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (ConversionProgress) -> Unit = {},
    ): ConversionResult {
        ConversionFiles.validateInput(input, MediaKind.AUDIO, MediaKind.VIDEO)
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = options.outputFormat.extension,
            suffix = "adjusted",
        )
        val durationSeconds = if (options.fadeOutMillis > 0) {
            val probed = metadataProbe.probeDuration(input.absoluteFile, cancellation, timeoutMillis)
            if (probed == null || !probed.isFinite() || probed <= 0.0) {
                if (cancellation?.isCancelled == true) {
                    throw ConversionException(ConversionException.Kind.CANCELLED, "Conversion was cancelled")
                }
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "无法确定媒体时长，无法应用淡出",
                )
            }
            probed
        } else {
            null
        }
        val arguments = commandBuilder.audio(input.absoluteFile, output, options, durationSeconds)
        return runner.run(arguments, output, MediaKind.AUDIO, cancellation, timeoutMillis, null, onProgress)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 10 * 60 * 1_000L
        const val DEFAULT_PROBE_TIMEOUT_MILLIS: Long = 15_000L
        private const val FFMPEG_FILE_NAME = "libffmpeg.so"
        private const val MAX_SOURCE_PIXELS = 64_000_000L
        private const val MAX_SEQUENCE_PIXELS = 268_000_000L
        private const val MAX_SEQUENCE_FRAMES = 1_000
        private const val MAX_ANIMATION_SECONDS = 86_400.0
        private const val MAX_CROP_DIMENSION = 16_384
        private const val STAGING_BASE_EPOCH_MILLIS = 1_600_000_000_000L

        internal fun validateAnimationOptions(
            options: GifOptions,
            metadata: MediaMetadata?,
            sequence: Boolean = false,
        ) {
            val start = options.startSeconds ?: 0.0
            val duration = options.durationSeconds
            if (!start.isFinite() || start < 0.0 || start > MAX_ANIMATION_SECONDS) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Animation start must be a finite number between 0 and $MAX_ANIMATION_SECONDS seconds",
                )
            }
            if (duration != null && (!duration.isFinite() || duration <= 0.0 || duration > MAX_ANIMATION_SECONDS)) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Animation duration must be a finite number greater than 0 and no greater than $MAX_ANIMATION_SECONDS seconds",
                )
            }
            if (options.frameDurationMillis !in 1..60_000) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "GIF frame duration must be between 1 and 60000 ms",
                )
            }
            options.frameDurationsMillis?.forEach { frameDuration ->
                if (frameDuration !in 1..60_000) {
                    throw ConversionException(
                        ConversionException.Kind.INVALID_INPUT,
                        "GIF frame durations must be between 1 and 60000 ms",
                    )
                }
            }
            options.fps?.let { fps ->
                if (!fps.isFinite() || fps !in 1.0..240.0) {
                    throw ConversionException(
                        ConversionException.Kind.INVALID_INPUT,
                        "Animation fps must be between 1 and 240",
                    )
                }
            }
            if (!options.speed.isFinite() || options.speed !in 0.1..10.0) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Animation speed must be between 0.1 and 10",
                )
            }
            if (options.loopCount !in 1..65_535) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Animation loop count must be between 1 and 65535",
                )
            }
            val sourceDuration = metadata?.durationSeconds
            if (!sequence && metadata?.isStillImage != true && sourceDuration != null && duration != null &&
                (!sourceDuration.isFinite() || sourceDuration < 0.0 ||
                    start > sourceDuration + 0.1 || duration > sourceDuration - start + 0.1)
            ) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Selected range exceeds the source duration",
                )
            }
            val crop = options.crop ?: return
            if (crop.x < 0 || crop.y < 0 || crop.width <= 0 || crop.height <= 0) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Crop x/y must be non-negative and width/height must be positive",
                )
            }
            if (crop.width > MAX_CROP_DIMENSION || crop.height > MAX_CROP_DIMENSION ||
                crop.x > MAX_CROP_DIMENSION || crop.y > MAX_CROP_DIMENSION ||
                crop.x.toLong() + crop.width > MAX_CROP_DIMENSION ||
                crop.y.toLong() + crop.height > MAX_CROP_DIMENSION
            ) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Crop rectangle must stay within ${MAX_CROP_DIMENSION}x${MAX_CROP_DIMENSION}",
                )
            }
            val boundaryWidth = if (sequence) options.maxWidth ?: metadata?.width else metadata?.width
            val boundaryHeight = if (sequence) options.maxHeight ?: metadata?.height else metadata?.height
            if (boundaryWidth != null && boundaryHeight != null &&
                (crop.x.toLong() + crop.width > boundaryWidth.toLong() ||
                    crop.y.toLong() + crop.height > boundaryHeight.toLong())
            ) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "Crop rectangle must stay inside the source frame",
                )
            }
            if (options.format == AnimationFormat.MP4 && (crop.width % 2 != 0 || crop.height % 2 != 0)) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "MP4 crop dimensions must be even",
                )
            }
        }

        private fun validateSequenceDurations(options: GifOptions, frameCount: Int) {
            val durations = options.frameDurationsMillis ?: return
            if (durations.size != frameCount) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_INPUT,
                    "GIF frame duration count must match the image count",
                )
            }
        }
    }
}
