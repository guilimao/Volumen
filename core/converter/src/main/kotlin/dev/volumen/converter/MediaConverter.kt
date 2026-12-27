package dev.volumen.converter

import android.content.Context
import java.io.File
import java.util.Locale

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
        val output = ConversionFiles.resolveOutput(
            input = input,
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = "gif",
            suffix = "animation",
        )
        val metadata = if (options.useNativeResolution || options.useNativeFrameRate) {
            probeMetadata(input, cancellation)
        } else {
            null
        }
        val arguments = commandBuilder.gifFromMedia(input.absoluteFile, output, options, metadata)
        val knownDuration = options.durationSeconds?.let { (it * 1_000).toLong() }
        return runner.run(arguments, output, MediaKind.IMAGE, cancellation, timeoutMillis, knownDuration, onProgress)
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
        val output = ConversionFiles.resolveOutput(
            input = inputs.first(),
            outputDirectory = outputDirectory,
            outputFileName = options.outputFileName,
            extension = "gif",
            suffix = "animation",
        )
        val durations = options.frameDurationsMillis
        val metadata = if (durations == null && (options.useNativeResolution || options.useNativeFrameRate)) {
            probeMetadata(inputs.first(), cancellation)
        } else {
            null
        }
        val absoluteInputs = inputs.map(File::getAbsoluteFile)
        val knownDuration = durations?.sum() ?: (inputs.size * options.frameDurationMillis)
        val sentinel = if (durations != null) {
            require(absoluteInputs.mapIndexed { index, file ->
                file.name == String.format(Locale.ROOT, "frame-%04d.png", index)
            }.all { it }) { "Timestamped GIF frames must use sequential frame names" }
            val last = absoluteInputs.last()
            val file = File(requireNotNull(last.parentFile), String.format(Locale.ROOT, "frame-%04d.png", absoluteInputs.size))
            last.copyTo(file, overwrite = true)
            check(file.setLastModified(absoluteInputs.first().lastModified() + knownDuration))
            file
        } else {
            null
        }
        return try {
            val arguments = if (sentinel != null) {
                commandBuilder.gifFromTimestampedImages(absoluteInputs, output, options)
            } else {
                commandBuilder.gifFromImages(absoluteInputs, output, options, metadata)
            }
            runner.run(arguments, output, MediaKind.IMAGE, cancellation, timeoutMillis, knownDuration, onProgress)
        } finally {
            sentinel?.delete()
        }
    }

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
