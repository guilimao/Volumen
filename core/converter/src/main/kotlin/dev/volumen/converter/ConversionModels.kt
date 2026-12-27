package dev.volumen.converter

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

enum class ImageFormat(val extension: String) {
    JPEG("jpg"),
    PNG("png"),
}

enum class VideoFormat(val extension: String) {
    MP4("mp4"),
}

enum class AudioFormat(val extension: String) {
    M4A("m4a"),
}

enum class MediaKind {
    IMAGE,
    VIDEO,
    AUDIO,
}

data class ImageCompressOptions(
    val outputFormat: ImageFormat = ImageFormat.JPEG,
    val quality: Int = 80,
    val pngCompressionLevel: Int = 6,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val outputFileName: String? = null,
)

data class ImageTranscodeOptions(
    val outputFormat: ImageFormat,
    val quality: Int = 90,
    val pngCompressionLevel: Int = 6,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val outputFileName: String? = null,
)

data class VideoCompressOptions(
    val outputFormat: VideoFormat = VideoFormat.MP4,
    val quality: Int = 75,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val audioBitrateKbps: Int = 128,
    val outputFileName: String? = null,
)

data class VideoTranscodeOptions(
    val outputFormat: VideoFormat,
    val quality: Int = 90,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val audioBitrateKbps: Int = 128,
    val outputFileName: String? = null,
)

data class AudioCompressOptions(
    val outputFormat: AudioFormat = AudioFormat.M4A,
    val bitrateKbps: Int = 128,
    val outputFileName: String? = null,
)

data class AudioTranscodeOptions(
    val outputFormat: AudioFormat,
    val bitrateKbps: Int = 192,
    val outputFileName: String? = null,
)

/**
 * Native size/fps are the defaults. Supplying fps or both max dimensions opts into fixed values;
 * [fallbackFps] is used when native fps is requested but unavailable (including still images).
 */
data class GifOptions(
    val format: AnimationFormat = AnimationFormat.GIF,
    val fps: Double? = null,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val colors: Int = 256,
    val frameDurationMillis: Long = 200,
    val frameDurationsMillis: List<Long>? = null,
    val startSeconds: Double? = null,
    val durationSeconds: Double? = null,
    val outputFileName: String? = null,
    val useNativeFrameRate: Boolean = fps == null,
    val useNativeResolution: Boolean = maxWidth == null && maxHeight == null,
    val fallbackFps: Int = DEFAULT_GIF_FPS,
    val crop: AnimationCrop? = null,
    val dither: AnimationDither = AnimationDither.BAYER,
    val loopMode: AnimationLoopMode = AnimationLoopMode.INFINITE,
    val loopCount: Int = 2,
    val speed: Double = 1.0,
    val exactDimensions: Boolean = false,
) {
    companion object {
        const val DEFAULT_GIF_FPS = 15
        const val DEFAULT_GIF_MAX_SIZE = 480
    }
}

/** Display-oriented metadata read from the first video stream of a source file. */
data class MediaMetadata(
    val width: Int,
    val height: Int,
    val fps: Double? = null,
    val durationSeconds: Double? = null,
    val isStillImage: Boolean = false,
) {
    init {
        require(width > 0 && height > 0) { "Media dimensions must be positive" }
        require(fps == null || fps.isFinite() && fps > 0) { "Media fps must be positive" }
        require(durationSeconds == null || durationSeconds.isFinite() && durationSeconds >= 0) {
            "Media duration must be non-negative"
        }
    }

    val resolutionLabel: String
        get() = "${width}×${height}"
}

/**
 * Audio level/fade settings. When the input also contains video, AdjustAudio maps only the first
 * audio stream, so the same API can be used to extract an M4A audio track.
 */
data class AudioAdjustOptions(
    val volume: Float = 1f,
    val fadeInMillis: Long = 0,
    val fadeOutMillis: Long = 0,
    val outputFormat: AudioFormat = AudioFormat.M4A,
    val bitrateKbps: Int = 192,
    val outputFileName: String? = null,
)

data class ConversionProgress(
    val mediaTimeMillis: Long,
    val totalDurationMillis: Long? = null,
    val fraction: Float? = null,
    val speed: Double? = null,
)

data class ConversionResult(
    val outputFile: File,
    val mediaKind: MediaKind,
    val sizeBytes: Long,
    val elapsedMillis: Long,
)

/** A one-shot cancellation token for callers that do not cancel their coroutine job. */
class ConversionCancellation {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        cancelled.set(true)
    }
}

class ConversionException(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
    val diagnostics: String? = null,
) : Exception(message, cause) {
    enum class Kind {
        INVALID_INPUT,
        INVALID_OUTPUT,
        UNSUPPORTED_MEDIA,
        FFMPEG_UNAVAILABLE,
        PROCESS_FAILED,
        CODEC_UNAVAILABLE,
        PERMISSION_DENIED,
        TIMED_OUT,
        CANCELLED,
        IO_ERROR,
    }
}
