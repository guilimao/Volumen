package dev.volumen.converter

import java.io.File
import java.util.Locale

/** Builds FFmpeg argument arrays. No argument is ever interpreted by a shell. */
internal object FfmpegCommandBuilder {
    private const val DEFAULT_STILL_IMAGE_DURATION_SECONDS = 3.0
    private const val MAX_MP4_LOOP_COUNT = 300
    private const val MAX_ANIMATION_SECONDS = 86_400.0
    private const val MAX_CROP_DIMENSION = 16_384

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

    fun gifFromMedia(
        input: File,
        output: File,
        options: GifOptions,
        sourceMetadata: MediaMetadata? = null,
    ): List<String> {
        validateGifOptions(options)
        val arguments = baseCommand()
        val stillImage = sourceMetadata?.isStillImage ?: ConversionFiles.isStillImage(input)
        val animatedGif = input.extension.equals("gif", ignoreCase = true) && !stillImage
        if (options.format == AnimationFormat.MP4 && options.loopMode == AnimationLoopMode.CUSTOM && !stillImage) {
            arguments += listOf("-stream_loop", (options.loopCount - 1).toString())
        }
        options.startSeconds?.takeIf { it > 0 }?.let {
            requireNonNegative(it, "startSeconds")
            arguments += listOf("-ss", decimal(it))
        }
        if (stillImage) {
            val loopMultiplier = if (options.format == AnimationFormat.MP4 && options.loopMode == AnimationLoopMode.CUSTOM) {
                options.loopCount
            } else {
                1
            }
            val duration = (options.durationSeconds ?: DEFAULT_STILL_IMAGE_DURATION_SECONDS) * loopMultiplier
            requirePositive(duration, "durationSeconds")
            arguments += listOf("-loop", "1")
            arguments += listOf("-t", decimal(duration))
        }
        arguments += listOf("-i", input.absolutePath)
        if (!stillImage) {
            options.durationSeconds?.let { duration ->
                requirePositive(duration, "durationSeconds")
                val loopMultiplier = if (options.format == AnimationFormat.MP4 && options.loopMode == AnimationLoopMode.CUSTOM) {
                    options.loopCount
                } else {
                    1
                }
                arguments += listOf("-t", decimal(duration * loopMultiplier))
            }
        }

        val videoFilters = buildList {
            if (options.speed != 1.0) {
                add("setpts=(PTS-STARTPTS)/${decimal(options.speed)}")
            }
            options.crop?.let { crop ->
                add("crop=w=${crop.width}:h=${crop.height}:x=${crop.x}:y=${crop.y}:exact=1")
            }
            // The bundled FFmpeg's fps filter does not accept GIF timebases. Preserve
            // native GIF timing directly; fixed frame rates use the output -r option.
            if (!animatedGif) {
                add("fps=${decimal(gifFrameRate(options, sourceMetadata, stillImage))}")
            }
            if (options.format == AnimationFormat.MP4 && options.useNativeResolution) {
                add("scale=w=trunc(iw/2)*2:h=trunc(ih/2)*2")
            }
            if (!options.useNativeResolution) {
                animationScaleFilter(options)?.let(::add)
            }
        }
        val sourceFilter = buildString {
            append("[0:v]")
            val activeFilters = videoFilters.filter(String::isNotBlank)
            append((activeFilters + "setsar=1").joinToString(","))
            if (options.format == AnimationFormat.GIF) {
                append(",split[palette_in][gif_in];")
                append("[palette_in]palettegen=max_colors=").append(options.colors).append("[palette];")
                append("[gif_in][palette]paletteuse=dither=").append(options.dither.ffmpegName).append("[out]")
            } else {
                append(animationFormatFilter(options)).append("[out]")
            }
        }
        arguments += listOf("-filter_complex", sourceFilter, "-map", "[out]")
        if (animatedGif && !options.useNativeFrameRate) {
            arguments += listOf("-r", decimal(gifFrameRate(options, sourceMetadata, stillImage = false)))
        }
        if (options.useNativeFrameRate) arguments += listOf("-fps_mode", "passthrough")
        arguments += animationOutputOptions(options)
        arguments += output.absolutePath
        return arguments
    }

    fun gifFromImages(
        images: List<File>,
        output: File,
        options: GifOptions,
        sourceMetadata: MediaMetadata? = null,
    ): List<String> {
        validateGifOptions(options)
        if (images.isEmpty()) {
            throw invalidInput("GIF image sequences require at least one image")
        }
        val arguments = baseCommand()
        val frameDurations = options.frameDurationsMillis
            ?: List(images.size) { options.frameDurationMillis }
        if (frameDurations.size != images.size) {
            throw invalidInput("GIF frame duration count must match the image count")
        }
        val frameRate = decimal(
            if (options.useNativeFrameRate) {
                val averageDuration = if (frameDurations.distinct().size == 1) {
                    frameDurations.first().toDouble()
                } else {
                    frameDurations.average()
                }
                (1_000.0 / averageDuration).coerceIn(1.0, 240.0)
            } else {
                gifFrameRate(options, sourceMetadata, stillImage = sourceMetadata?.isStillImage == true)
            },
        )
        val canvasWidth = if (options.useNativeResolution) {
            sourceMetadata?.width ?: GifOptions.DEFAULT_GIF_MAX_SIZE
        } else {
            requireNotNull(options.maxWidth)
        }
        val canvasHeight = if (options.useNativeResolution) {
            sourceMetadata?.height ?: GifOptions.DEFAULT_GIF_MAX_SIZE
        } else {
            requireNotNull(options.maxHeight)
        }
        images.forEachIndexed { index, image ->
            val frameDuration = decimal(frameDurations[index] / 1_000.0)
            arguments += listOf("-loop", "1", "-t", frameDuration, "-i", image.absolutePath)
        }

        val graph = buildString {
            images.indices.forEach { index ->
                append('[').append(index).append(":v]")
                append("fps=").append(frameRate)
                append(',')
                append(
                    if (options.exactDimensions) {
                        "scale=w=$canvasWidth:h=$canvasHeight"
                    } else {
                        fixedCanvasFilter(
                            canvasWidth,
                            canvasHeight,
                            forceEven = !options.useNativeResolution || options.format == AnimationFormat.MP4,
                        )
                    },
                )
                append(",setsar=1,format=rgba[v").append(index).append("];")
            }
            images.indices.forEach { index ->
                append("[v").append(index).append(']')
            }
            append("concat=n=").append(images.size).append(":v=1:a=0[base];")
            append("[base]")
            val postFilters = buildList {
                if (options.startSeconds != null || options.durationSeconds != null) {
                    add(animationRangeTrim(options))
                }
                if (options.speed != 1.0) add("setpts=(PTS-STARTPTS)/${decimal(options.speed)}")
                options.crop?.let { crop ->
                    add("crop=w=${crop.width}:h=${crop.height}:x=${crop.x}:y=${crop.y}:exact=1")
                }
            }
            if (postFilters.isNotEmpty()) append(postFilters.joinToString(","))
            if (options.format == AnimationFormat.GIF) {
                if (postFilters.isNotEmpty()) append(',')
                append("split[palette_in][gif_in];")
                append("[palette_in]palettegen=max_colors=").append(options.colors).append("[palette];")
                append("[gif_in][palette]paletteuse=dither=").append(options.dither.ffmpegName).append("[out]")
            } else {
                val formatFilter = animationFormatFilter(options).removePrefix(",")
                if (formatFilter.isNotEmpty()) {
                    if (postFilters.isNotEmpty()) append(',')
                    append(formatFilter)
                }
                append("[out]")
            }
        }
        arguments += listOf("-filter_complex", graph, "-map", "[out]")
        arguments += animationOutputOptions(options)
        arguments += output.absolutePath
        return arguments
    }

    fun gifFromTimestampedImages(
        images: List<File>,
        output: File,
        options: GifOptions,
    ): List<String> {
        validateGifOptions(options)
        if (images.isEmpty()) throw invalidInput("GIF image sequences require at least one image")
        val durations = options.frameDurationsMillis
            ?: throw invalidInput("Timestamped GIF frames require per-frame durations")
        if (durations.size != images.size) {
            throw invalidInput("GIF frame duration count must match the image count")
        }
        val baseEpochMs = images.first().lastModified()
        if (baseEpochMs <= 0) throw invalidInput("GIF frame files must have valid timestamps")
        val parentDirectory = images.first().parentFile
            ?: throw invalidInput("GIF frame files must have a parent directory")
        val extension = images.first().extension.ifBlank { "png" }
        if (images.any { !it.extension.equals(extension, ignoreCase = true) }) {
            throw invalidInput("Timestamped GIF frames must share the same image format")
        }
        val pattern = File(parentDirectory, "frame-%04d.$extension")
        val arguments = baseCommand()
        arguments += listOf(
            "-itsoffset", decimal(-baseEpochMs / 1_000.0),
            "-f", "image2",
            "-pattern_type", "sequence",
            "-start_number", "0",
            "-ts_from_file", "2",
            "-i", pattern.absolutePath,
        )
        val videoFilters = buildList {
            if (options.startSeconds != null || options.durationSeconds != null) {
                add(animationRangeTrim(options))
            }
            if (options.speed != 1.0) {
                add("setpts=(PTS-STARTPTS)/${decimal(options.speed)}")
            }
            options.crop?.let { crop ->
                add("crop=w=${crop.width}:h=${crop.height}:x=${crop.x}:y=${crop.y}:exact=1")
            }
            if (!options.useNativeResolution) {
                animationScaleFilter(options)?.let(::add)
            }
        }.filter(String::isNotBlank)
        val graph = buildString {
            append("[0:v]")
            append((videoFilters + "setsar=1").joinToString(","))
            if (options.format == AnimationFormat.GIF) {
                append(",split[palette_in][gif_in];")
                append("[palette_in]palettegen=max_colors=").append(options.colors).append("[palette];")
                append("[gif_in][palette]paletteuse=dither=").append(options.dither.ffmpegName).append("[out]")
            } else {
                append(animationFormatFilter(options)).append("[out]")
            }
        }
        val sourceDurationSeconds = durations.sum() / 1_000.0
        val selectedDurationSeconds = options.durationSeconds
            ?: (sourceDurationSeconds - (options.startSeconds ?: 0.0)).coerceAtLeast(0.0)
        if (!selectedDurationSeconds.isFinite() || selectedDurationSeconds <= 0.0) {
            throw invalidInput("Selected range exceeds the image sequence duration")
        }
        arguments += listOf(
            "-filter_complex", graph,
            "-map", "[out]",
            "-t", decimal(selectedDurationSeconds / options.speed),
        )
        if (options.useNativeFrameRate) {
            arguments += listOf("-vsync", "0")
        } else {
            arguments += listOf("-r", decimal(gifFrameRate(options, sourceMetadata = null, stillImage = false)))
        }
        arguments += animationOutputOptions(options)
        arguments += output.absolutePath
        return arguments
    }

    fun mp4Loop(input: File, output: File, loopCount: Int): List<String> {
        require(loopCount > 1) { "MP4 looping requires at least two plays" }
        return baseCommand() + listOf(
            "-stream_loop", (loopCount - 1).toString(),
            "-i", input.absolutePath,
            "-map", "0:v:0",
            "-c", "copy",
            "-movflags", "+faststart",
            "-f", "mp4",
            output.absolutePath,
        )
    }

    private fun animationRangeTrim(options: GifOptions): String = buildString {
        append("trim=start=").append(decimal(options.startSeconds ?: 0.0))
        options.durationSeconds?.let { append(":duration=").append(decimal(it)) }
        append(",setpts=PTS-STARTPTS")
    }

    fun audio(
        input: File,
        output: File,
        options: AudioAdjustOptions,
        durationSeconds: Double? = null,
    ): List<String> {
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
            // The bundled FFmpeg has afade but not areverse, so the fade-out start must be
            // derived from the source duration by the caller.
            if (durationSeconds == null || !durationSeconds.isFinite() || durationSeconds <= 0.0) {
                throw invalidInput("durationSeconds must be a positive finite number to apply a fade-out")
            }
            val fadeSeconds = options.fadeOutMillis / 1_000.0
            val fadeStartSeconds = (durationSeconds - fadeSeconds).coerceAtLeast(0.0)
            filters += "afade=t=out:st=${decimal(fadeStartSeconds)}:d=${decimal(fadeSeconds)}"
        }
        if (filters.isNotEmpty()) {
            arguments += listOf("-af", filters.joinToString(","))
        }

        arguments += listOf(
            "-c:a", "aac",
            "-b:a", "${options.bitrateKbps}k",
            "-movflags", "+faststart",
            // Be explicit so M4A works even with builds whose ipod muxer is absent.
            "-f", "mp4",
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

    private fun fixedCanvasFilter(maxWidth: Int, maxHeight: Int, forceEven: Boolean): String = buildString {
        append("scale=w=").append(maxWidth).append(":h=").append(maxHeight)
        append(":force_original_aspect_ratio=decrease")
        if (forceEven) append(":force_divisible_by=2")
        append(',')
        append("pad=").append(maxWidth).append(':').append(maxHeight)
        append(":(ow-iw)/2:(oh-ih)/2:color=white")
    }

    private fun animationScaleFilter(options: GifOptions): String? {
        if (options.useNativeResolution) return null
        val width = requireNotNull(options.maxWidth)
        val height = requireNotNull(options.maxHeight)
        return if (options.exactDimensions) "scale=w=$width:h=$height" else scaleFilter(width, height)
    }

    private fun animationFormatFilter(options: GifOptions): String = when (options.format) {
        AnimationFormat.GIF -> ""
        AnimationFormat.APNG -> ",format=rgba"
        AnimationFormat.WEBP -> ",format=bgra"
        AnimationFormat.MP4 -> ",format=yuv420p"
    }

    private fun animationOutputOptions(options: GifOptions): List<String> = when (options.format) {
        AnimationFormat.GIF -> listOf(
            "-an", "-c:v", "gif", "-f", "gif",
            "-loop", animationLoopValue(options).toString(),
        )
        AnimationFormat.APNG -> listOf(
            "-an", "-c:v", "apng", "-f", "apng",
            "-plays", animationLoopValue(options).toString(),
        )
        AnimationFormat.WEBP -> listOf(
            "-an", "-c:v", "libwebp", "-f", "webp",
            "-lossless", "1", "-preset", "4",
            "-loop", animationLoopValue(options).toString(),
        )
        AnimationFormat.MP4 -> listOf(
            "-an", "-c:v", "mpeg4", "-f", "mp4",
            "-q:v", "2", "-pix_fmt", "yuv420p", "-bf", "0",
            "-movflags", "+faststart",
        )
    }

    private fun animationLoopValue(options: GifOptions): Int = when (options.loopMode) {
        AnimationLoopMode.INFINITE -> 0
        AnimationLoopMode.ONCE -> if (options.format == AnimationFormat.GIF) -1 else 1
        AnimationLoopMode.CUSTOM -> if (options.format == AnimationFormat.GIF) {
            if (options.loopCount == 1) -1 else options.loopCount - 1
        } else {
            options.loopCount
        }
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
        options.fps?.let {
            if (!it.isFinite() || it !in 1.0..240.0) throw invalidInput("Animation fps must be between 1 and 240")
        }
        if (options.fallbackFps !in 1..240) throw invalidInput("Animation fallback fps must be between 1 and 240")
        if (!options.useNativeResolution && (options.maxWidth == null || options.maxHeight == null)) {
            throw invalidInput("Fixed GIF dimensions require both maxWidth and maxHeight")
        }
        listOfNotNull(options.maxWidth, options.maxHeight).forEach {
            if (it !in 1..4_096) throw invalidInput("GIF dimensions must be between 1 and 4096")
        }
        if (options.colors !in 2..256) throw invalidInput("GIF palette must contain between 2 and 256 colors")
        if (options.frameDurationMillis !in 1..60_000) {
            throw invalidInput("GIF frame duration must be between 1 and 60000 ms")
        }
        options.frameDurationsMillis?.forEach { duration ->
            if (duration !in 1..60_000) {
                throw invalidInput("GIF frame durations must be between 1 and 60000 ms")
            }
        }
        options.startSeconds?.let { requireNonNegative(it, "startSeconds") }
        options.durationSeconds?.let { requirePositive(it, "durationSeconds") }
        options.startSeconds?.let {
            if (it > MAX_ANIMATION_SECONDS) {
                throw invalidInput("startSeconds must not exceed $MAX_ANIMATION_SECONDS")
            }
        }
        options.durationSeconds?.let {
            if (it > MAX_ANIMATION_SECONDS) {
                throw invalidInput("durationSeconds must not exceed $MAX_ANIMATION_SECONDS")
            }
        }
        options.crop?.let { crop ->
            if (crop.x < 0 || crop.y < 0 || crop.width <= 0 || crop.height <= 0) {
                throw invalidInput("Crop x/y must be non-negative and width/height must be positive")
            }
            if (crop.width > MAX_CROP_DIMENSION || crop.height > MAX_CROP_DIMENSION ||
                crop.x > MAX_CROP_DIMENSION || crop.y > MAX_CROP_DIMENSION ||
                crop.x.toLong() + crop.width > MAX_CROP_DIMENSION ||
                crop.y.toLong() + crop.height > MAX_CROP_DIMENSION
            ) {
                throw invalidInput("Crop rectangle must stay within ${MAX_CROP_DIMENSION}x${MAX_CROP_DIMENSION}")
            }
        }
        if (!options.speed.isFinite() || options.speed !in 0.1..10.0) {
            throw invalidInput("Animation speed must be between 0.1 and 10")
        }
        if (options.loopCount !in 1..65_535) {
            throw invalidInput("Animation loop count must be between 1 and 65535")
        }
        if (options.format == AnimationFormat.MP4) {
            if (options.loopMode == AnimationLoopMode.INFINITE) {
                throw invalidInput("MP4 cannot loop infinitely; choose once or a finite loop count")
            }
            if (options.loopMode == AnimationLoopMode.CUSTOM && options.loopCount > MAX_MP4_LOOP_COUNT) {
                throw invalidInput("MP4 animation loops are limited to $MAX_MP4_LOOP_COUNT plays")
            }
            if (listOfNotNull(options.maxWidth, options.maxHeight).any { it % 2 != 0 }) {
                throw invalidInput("MP4 animation dimensions must be even")
            }
        }
    }

    private fun gifFrameRate(
        options: GifOptions,
        sourceMetadata: MediaMetadata?,
        stillImage: Boolean,
    ): Double {
        if (!options.useNativeFrameRate) return options.fps ?: options.fallbackFps.toDouble()
        if (!stillImage) {
            sourceMetadata?.fps?.takeIf { it.isFinite() && it in 1.0..240.0 }?.let { return it }
        }
        return options.fallbackFps.toDouble()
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

    private fun decimal(value: Double): String {
        if (!value.isFinite()) throw invalidInput("Numeric argument must be finite")
        val text = String.format(Locale.ROOT, "%.3f", value)
        // Never emit "0.000" for a positive duration; FFmpeg treats it as invalid or empty.
        return if (value > 0.0 && text == "0.000") "0.001" else text
    }

    private fun invalidInput(message: String) = ConversionException(
        ConversionException.Kind.INVALID_INPUT,
        message,
    )
}
