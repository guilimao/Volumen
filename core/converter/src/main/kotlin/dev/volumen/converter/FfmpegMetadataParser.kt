package dev.volumen.converter

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Parses the read-only banner printed by `ffmpeg -i <input>`; no ffprobe binary is required. */
internal object FfmpegMetadataParser {
    fun parse(stderr: String): MediaMetadata? {
        val videoLine = stderr.lineSequence().firstOrNull { VIDEO_STREAM.containsMatchIn(it) } ?: return null
        val videoDetails = videoLine.substringAfter("Video:", "")
        val dimensions = DIMENSIONS.findAll(videoDetails).firstOrNull { match ->
            val width = match.groupValues[1].toIntOrNull()
            val height = match.groupValues[2].toIntOrNull()
            width != null && height != null && width > 0 && height > 0
        } ?: return null
        val width = requireNotNull(dimensions.groupValues[1].toIntOrNull())
        val height = requireNotNull(dimensions.groupValues[2].toIntOrNull())
        val fps = FPS.find(videoLine)?.let { match ->
            val numerator = match.groupValues[1].toDoubleOrNull() ?: return@let null
            val denominator = match.groupValues[2].toDoubleOrNull() ?: 1.0
            (numerator / denominator).takeIf { it.isFinite() && it > 0 }
        }
        val duration = DURATION.find(stderr)?.let { match ->
            val hours = match.groupValues[1].toLongOrNull() ?: return@let null
            val minutes = match.groupValues[2].toLongOrNull() ?: return@let null
            val seconds = match.groupValues[3].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@let null
            ((hours * 3_600 + minutes * 60) * 1_000 + seconds * 1_000).roundToLong() / 1_000.0
        }
        val rotation = ROTATION.find(stderr)?.groupValues?.get(1)?.toDoubleOrNull()
        val rotated = rotation != null && abs(rotation.roundToInt() % 180) == 90
        return MediaMetadata(
            width = if (rotated) height else width,
            height = if (rotated) width else height,
            fps = fps,
            durationSeconds = duration,
        )
    }

    private val VIDEO_STREAM = Regex("Stream\\s+#\\d+:\\d+.*Video:", RegexOption.IGNORE_CASE)
    private val DIMENSIONS = Regex("(?<![\\d.])(\\d{1,5})x(\\d{1,5})(?![\\d.])")
    private val FPS = Regex(
        "(?<![\\d./])(\\d+(?:\\.\\d+)?)(?:/(\\d+(?:\\.\\d+)?))?\\s+fps\\b",
        RegexOption.IGNORE_CASE,
    )
    private val DURATION = Regex("Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)")
    private val ROTATION = Regex("displaymatrix:\\s*rotation of\\s*(-?\\d+(?:\\.\\d+)?)\\s*degrees", RegexOption.IGNORE_CASE)
}
