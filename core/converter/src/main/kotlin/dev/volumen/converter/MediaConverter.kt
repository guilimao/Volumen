package dev.volumen.converter

import android.content.Context
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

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
        ConversionFiles.validateInput(input, MediaKind.IMAGE)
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
        ConversionFiles.validateInput(input, MediaKind.IMAGE)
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
        val metadata = probeMetadata(input, cancellation)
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
        inputs.forEach { ConversionFiles.validateInput(it, MediaKind.IMAGE) }
        val metadata = probeMetadata(inputs.first(), cancellation)?.let { source ->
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
        val sentinel = if (durations != null && options.format == AnimationFormat.GIF) {
            require(absoluteInputs.mapIndexed { index, file ->
                file.name == String.format(Locale.ROOT, "frame-%04d.png", index)
            }.all { it }) { "Timestamped GIF frames must use sequential frame names" }
            val last = absoluteInputs.last()
            val file = File(requireNotNull(last.parentFile), String.format(Locale.ROOT, "frame-%04d.png", absoluteInputs.size))
            last.copyTo(file, overwrite = true)
            check(file.setLastModified(absoluteInputs.first().lastModified() + baseDuration))
            file
        } else {
            null
        }
        return try {
            val loopMp4Sequence = options.format == AnimationFormat.MP4 &&
                options.loopMode == AnimationLoopMode.CUSTOM && options.loopCount > 1
            val renderOutput = if (loopMp4Sequence) {
                File(requireNotNull(output.parentFile), "${output.nameWithoutExtension}-base.mp4")
            } else {
                output
            }
            val renderOptions = if (loopMp4Sequence) options.copy(loopMode = AnimationLoopMode.ONCE) else options
            val arguments = if (sentinel != null) {
                commandBuilder.gifFromTimestampedImages(absoluteInputs, renderOutput, renderOptions)
            } else {
                commandBuilder.gifFromImages(absoluteInputs, renderOutput, renderOptions, metadata)
            }
            if (loopMp4Sequence) {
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
        } finally {
            sentinel?.delete()
        }
    }

    private fun validateAnimationOptions(
        options: GifOptions,
        metadata: MediaMetadata?,
        sequence: Boolean = false,
    ) {
        val sourceDuration = metadata?.durationSeconds
        val start = options.startSeconds ?: 0.0
        val duration = options.durationSeconds
        if (!sequence && metadata?.isStillImage != true && sourceDuration != null && duration != null &&
            start + duration > sourceDuration + 0.1
        ) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "Selected range exceeds the source duration",
            )
        }
        val crop = options.crop ?: return
        val boundaryWidth = if (sequence) options.maxWidth ?: metadata?.width else metadata?.width
        val boundaryHeight = if (sequence) options.maxHeight ?: metadata?.height else metadata?.height
        if (boundaryWidth != null && boundaryHeight != null &&
            (crop.x + crop.width > boundaryWidth || crop.y + crop.height > boundaryHeight)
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
        val arguments = commandBuilder.audio(input.absoluteFile, output, options)
        return runner.run(arguments, output, MediaKind.AUDIO, cancellation, timeoutMillis, null, onProgress)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 10 * 60 * 1_000L
        const val DEFAULT_PROBE_TIMEOUT_MILLIS: Long = 15_000L
        private const val FFMPEG_FILE_NAME = "libffmpeg.so"
    }
}
