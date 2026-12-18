package dev.volumen.converter

import java.io.File
import java.util.Locale

/** Builds FFmpeg argument arrays. No argument is ever interpreted by a shell. */
internal object FfmpegCommandBuilder {
    fun image(input: File, output: File, options: ImageCompressOptions): List<String> {
        validateImageOptions(options.quality, options.pngCompressionLevel, options.maxWidth, options.maxHeight)
        return imageCommand(input, output, options.outputFormat, options)
    }

    fun image(input: File, output: File, options: ImageTranscodeOptions): List<String> {
        validateImageOptions(options.quality, options.pngCompressionLevel, options.maxWidth, options.maxHeight)
        return imageCommand(input, output, options.outputFormat, options)
    }

    fun video(input: File, output: File, options: VideoCompressOptions): List<String> {
        validateVideoOptions(options.quality, options.maxWidth, options.maxHeight, options.audioBitrateKbps)
        return videoCommand(input, output, options)
    }

    fun video(input: File, output: File, options: VideoTranscodeOptions): List<String> {
        validateVideoOptions(options.quality, options.maxWidth, options.maxHeight, options.audioBitrateKbps)
        return videoCommand(input, output, options)
    }

    fun audio(input: File, output: File, options: AudioCompressOptions): List<String> = audio(
        input,
        output,
        AudioAdjustOptions(
            outputFormat = options.outputFormat,
            bitrateKbps = options.bitrateKbps,
        ),
    )

    fun audio(input: File, output: File, options: AudioTranscodeOptions): List<String> = audio(
        input,
        output,
        AudioAdjustOptions(
            outputFormat = options.outputFormat,
            bitrateKbps = options.bitrateKbps,
        ),
    )

    fun gifFromMedia(input: File, output: File, options: GifOptions): List<String> {
        validateGifOptions(options)
        val arguments = baseCommand()
        options.startSeconds?.let {
            requireNonNegative(it, "startSeconds")
            arguments += listOf("-ss", decimal(it))
        }
        val stillImage = input.extension.lowercase(Locale.US) in setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
        if (stillImage) {
            arguments += listOf("-loop", "1")
            options.durationSeconds?.let {
                requirePositive(it, "durationSeconds")
                arguments += listOf("-t", decimal(it))
            }
        }
        arguments += listOf("-i", input.absolutePath)
        if (!stillImage) {
            options.durationSeconds?.let {
                requirePositive(it, "durationSeconds")
                arguments += listOf("-t", decimal(it))
            }
        }

        val sourceFilter = buildString {
            append("[0:v]fps=").append(options.fps)
            append(',')
            append(scaleFilter(options.maxWidth, options.maxHeight))
            append(",setsar=1,split[palette_in][gif_in];")
            append("[palette_in]palettegen=max_colors=").append(options.colors).append("[palette];")
            append("[gif_in][palette]paletteuse=dither=bayer[out]")
        }
        arguments += listOf("-filter_complex", sourceFilter, "-map", "[out]")
        arguments += listOf("-an", "-c:v", "gif", "-loop", "0", output.absolutePath)
        return arguments
    }

    fun gifFromImages(images: List<File>, output: File, options: GifOptions): List<String> {
        validateGifOptions(options)
        if (images.size < 2) {
            throw invalidInput("GIF image sequences require at least two images")
        }

        val arguments = baseCommand()
        val frameDuration = decimal(options.frameDurationMillis / 1_000.0)
        images.forEach { image ->
            arguments += listOf("-loop", "1", "-t", frameDuration, "-i", image.absolutePath)
        }

        val graph = buildString {
            images.indices.forEach { index ->
                append('[').append(index).append(":v]")
                append("fps=").append(options.fps)
                append(',')
                append(fixedCanvasFilter(options.maxWidth, options.maxHeight))
                append(",setsar=1,format=rgba[v").append(index).append("];")
            }
            images.indices.forEach { index ->
                append("[v").append(index).append(']')
            }
            append("concat=n=").append(images.size).append(":v=1:a=0,")
            append("split[palette_in][gif_in];")
            append("[palette_in]palettegen=max_colors=").append(options.colors).append("[palette];")
            append("[gif_in][palette]paletteuse=dither=bayer[out]")
        }
        arguments += listOf("-filter_complex", graph, "-map", "[out]")
        arguments += listOf("-an", "-c:v", "gif", "-loop", "0", output.absolutePath)
        return arguments
    }

    fun audio(input: File, output: File, options: AudioAdjustOptions): List<String> {
        if (!options.volume.isFinite() || options.volume <= 0f || options.volume > 100f) {
            throw invalidInput("volume must be greater than 0 and no greater than 100")
        }
        if (options.fadeInMillis < 0 || options.fadeOutMillis < 0) {
            throw invalidInput("Fade durations cannot be negative")
        }
        if (options.bitrateKbps !in 32..512) {
            throw invalidInput("Audio bitrate must be between 32 and 512 kbps")
        }

        val arguments = baseCommand()
        arguments += listOf("-i", input.absolutePath)
        arguments += listOf("-map", "0:a:0", "-vn")

        val filters = mutableListOf<String>()
        if (options.volume != 1f) {
            filters += "volume=${decimal(options.volume.toDouble())}"
        }
        if (options.fadeInMillis > 0) {
            filters += "afade=t=in:st=0:d=${decimal(options.fadeInMillis / 1_000.0)}"
        }
        if (options.fadeOutMillis > 0) {
            // Reversing around an input fade produces an end-of-stream fade without needing to
            // know the source duration in advance.
            filters += "areverse,afade=t=in:st=0:d=${decimal(options.fadeOutMillis / 1_000.0)},areverse"
        }
        if (filters.isNotEmpty()) {
            arguments += listOf("-af", filters.joinToString(","))
        }

        arguments += listOf(
            "-c:a", "aac",
            "-b:a", "${options.bitrateKbps}k",
            "-movflags", "+faststart",
        )
        arguments += output.absolutePath
        return arguments
    }

    private fun imageCommand(
        input: File,
        output: File,
        format: ImageFormat,
        options: ImageCompressOptions,
    ): List<String> {
        val arguments = baseCommand()
        arguments += listOf("-i", input.absolutePath)
        scaleFilter(options.maxWidth, options.maxHeight)?.let {
            arguments += listOf("-vf", it)
        }
        arguments += listOf("-frames:v", "1", "-an")
        when (format) {
            ImageFormat.JPEG -> arguments += listOf(
                "-c:v", "mjpeg",
                "-q:v", jpegQuality(options.quality).toString(),
            )

            ImageFormat.PNG -> arguments += listOf(
                "-c:v", "png",
                "-compression_level", options.pngCompressionLevel.toString(),
            )
        }
        arguments += listOf("-update", "1", output.absolutePath)
        return arguments
    }

    private fun imageCommand(
        input: File,
        output: File,
        format: ImageFormat,
        options: ImageTranscodeOptions,
    ): List<String> {
        val arguments = baseCommand()
        arguments += listOf("-i", input.absolutePath)
        scaleFilter(options.maxWidth, options.maxHeight)?.let {
            arguments += listOf("-vf", it)
        }
        arguments += listOf("-frames:v", "1", "-an")
        when (format) {
            ImageFormat.JPEG -> arguments += listOf(
                "-c:v", "mjpeg",
                "-q:v", jpegQuality(options.quality).toString(),
            )

            ImageFormat.PNG -> arguments += listOf(
                "-c:v", "png",
                "-compression_level", options.pngCompressionLevel.toString(),
            )
        }
        arguments += listOf("-update", "1", output.absolutePath)
        return arguments
    }

    private fun videoCommand(
        input: File,
        output: File,
        options: VideoCompressOptions,
    ): List<String> {
        val arguments = baseCommand()
        arguments += listOf("-i", input.absolutePath)
        scaleFilter(options.maxWidth, options.maxHeight)?.let {
            arguments += listOf("-vf", it)
        }
        arguments += listOf("-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn")
        arguments += encodingOptions(options.quality, options.audioBitrateKbps)
        arguments += output.absolutePath
        return arguments
    }

    private fun videoCommand(
        input: File,
        output: File,
        options: VideoTranscodeOptions,
    ): List<String> {
        val arguments = baseCommand()
        arguments += listOf("-i", input.absolutePath)
        scaleFilter(options.maxWidth, options.maxHeight)?.let {
            arguments += listOf("-vf", it)
        }
        arguments += listOf("-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn")
        arguments += encodingOptions(options.quality, options.audioBitrateKbps)
        arguments += output.absolutePath
        return arguments
    }

    private fun encodingOptions(quality: Int, audioBitrateKbps: Int): List<String> = listOf(
        "-c:v", "mpeg4",
        "-q:v", mpeg4Quality(quality).toString(),
        "-pix_fmt", "yuv420p",
        "-c:a", "aac",
        "-b:a", "${audioBitrateKbps}k",
        "-movflags", "+faststart",
    )

    private fun baseCommand(): MutableList<String> = mutableListOf(
        "-hide_banner",
        // Keep stream metadata (notably Duration) on stderr while -nostats suppresses the
        // per-frame status line. The progress parser uses that metadata for percentages.
        "-loglevel", "info",
        "-nostdin",
        "-nostats",
        "-progress", "pipe:1",
        "-n",
    )

    private fun scaleFilter(maxWidth: Int?, maxHeight: Int?): String? = when {
        maxWidth == null && maxHeight == null -> null
        maxWidth != null && maxHeight != null ->
            "scale=w=min(iw\\,$maxWidth):h=min(ih\\,$maxHeight):" +
                "force_original_aspect_ratio=decrease:force_divisible_by=2"

        maxWidth != null -> "scale=w=min(iw\\,$maxWidth):h=-2"
        else -> "scale=w=-2:h=min(ih\\,$maxHeight)"
    }

    private fun fixedCanvasFilter(maxWidth: Int, maxHeight: Int): String = buildString {
        append("scale=w=").append(maxWidth).append(":h=").append(maxHeight)
        append(":force_original_aspect_ratio=decrease:force_divisible_by=2,")
        append("pad=").append(maxWidth).append(':').append(maxHeight)
        append(":(ow-iw)/2:(oh-ih)/2:color=white")
    }

    private fun validateImageOptions(quality: Int, pngCompressionLevel: Int, maxWidth: Int?, maxHeight: Int?) {
        if (quality !in 1..100) throw invalidInput("Image quality must be between 1 and 100")
        if (pngCompressionLevel !in 0..9) throw invalidInput("PNG compression level must be between 0 and 9")
        validateDimension(maxWidth, "maxWidth")
        validateDimension(maxHeight, "maxHeight")
    }

    private fun validateVideoOptions(
        quality: Int,
        maxWidth: Int?,
        maxHeight: Int?,
        audioBitrateKbps: Int,
    ) {
        if (quality !in 1..100) throw invalidInput("Video quality must be between 1 and 100")
        validateDimension(maxWidth, "maxWidth")
        validateDimension(maxHeight, "maxHeight")
        if (audioBitrateKbps !in 32..512) throw invalidInput("Audio bitrate must be between 32 and 512 kbps")
    }

    private fun validateGifOptions(options: GifOptions) {
        if (options.fps !in 1..60) throw invalidInput("GIF fps must be between 1 and 60")
        if (options.maxWidth !in 1..4_096 || options.maxHeight !in 1..4_096) {
            throw invalidInput("GIF dimensions must be between 1 and 4096")
        }
        if (options.colors !in 2..256) throw invalidInput("GIF palette must contain between 2 and 256 colors")
        if (options.frameDurationMillis !in 1..60_000) {
            throw invalidInput("GIF frame duration must be between 1 and 60000 ms")
        }
        options.startSeconds?.let { requireNonNegative(it, "startSeconds") }
        options.durationSeconds?.let { requirePositive(it, "durationSeconds") }
    }

    private fun validateDimension(value: Int?, name: String) {
        if (value != null && value !in 1..16_384) {
            throw invalidInput("$name must be between 1 and 16384")
        }
    }

    private fun requireNonNegative(value: Double, name: String) {
        if (!value.isFinite() || value < 0) throw invalidInput("$name must be a finite non-negative number")
    }

    private fun requirePositive(value: Double, name: String) {
        if (!value.isFinite() || value <= 0) throw invalidInput("$name must be a finite positive number")
    }

    private fun jpegQuality(quality: Int): Int = (31 - quality * 29 / 100).coerceIn(2, 31)
    private fun mpeg4Quality(quality: Int): Int = (31 - quality * 30 / 100).coerceIn(1, 31)

    private fun decimal(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

    private fun invalidInput(message: String) = ConversionException(
        ConversionException.Kind.INVALID_INPUT,
        message,
    )
}
