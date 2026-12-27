package dev.volumen.converter

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Parses the read-only banner printed by `ffmpeg -i <input>`; no ffprobe binary is required. */
internal object FfmpegMetadataParser {
    private const val MAX_DIMENSION = 16_384
    private const val MAX_PIXELS = 64_000_000L

    fun parse(stderr: String): MediaMetadata? = try {
        parseInternal(stderr)
    } catch (error: Exception) {
        null
    }

    /** Extracts only the format duration; used for audio fade-out where no video stream exists. */
    fun parseDuration(stderr: String): Double? {
        return try {
            val lines = stderr.lineSequence().toList()
            val durationLine = selectDurationLine(lines)?.second ?: return null
            DURATION.find(durationLine)?.let(::durationSeconds)
        } catch (error: Exception) {
            null
        }
    }

    private fun parseInternal(stderr: String): MediaMetadata? {
        val lines = stderr.lineSequence().toList()
        val durationEntry = selectDurationLine(lines)
        val durationIndex = durationEntry?.first ?: -1
        val videoIndex = lines.indices.firstOrNull { index ->
            index > durationIndex && VIDEO_STREAM.containsMatchIn(lines[index])
        } ?: return null
        val videoLine = lines[videoIndex]
        val videoDetails = videoLine.substringAfter("Video:", "")
        val dimensionMatch = DIMENSIONS.findAll(videoDetails).firstOrNull { match ->
            val width = match.groupValues[1].toIntOrNull()
            val height = match.groupValues[2].toIntOrNull()
            width != null && height != null && width > 0 && height > 0
        } ?: return null
        val width = requireNotNull(dimensionMatch.groupValues[1].toIntOrNull())
        val height = requireNotNull(dimensionMatch.groupValues[2].toIntOrNull())
        if (width > MAX_DIMENSION || height > MAX_DIMENSION || width.toLong() * height > MAX_PIXELS) {
            return null
        }
        val fps = FPS.find(videoDetails.substring(dimensionMatch.range.last + 1))?.let { match ->
            val numerator = match.groupValues[1].toDoubleOrNull() ?: return@let null
            val denominator = match.groupValues[2].toDoubleOrNull() ?: 1.0
            if (!denominator.isFinite() || denominator <= 0.0) return@let null
            (numerator / denominator).takeIf { it.isFinite() && it > 0.0 }
        }
        val duration = durationEntry?.second?.let { line ->
            DURATION.find(line)?.let(::durationSeconds)
        }
        val rotation = lines.asSequence()
            .drop(videoIndex + 1)
            .firstOrNull { DISPLAYMATRIX.containsMatchIn(it) }
            ?.let { DISPLAYMATRIX.find(it)?.groupValues?.get(1)?.toDoubleOrNull() }
            ?.takeIf { it.isFinite() }
        val rotated = rotation != null && abs(rotation.roundToInt() % 180) == 90
        return MediaMetadata(
            width = if (rotated) height else width,
            height = if (rotated) width else height,
            fps = fps,
            durationSeconds = duration,
        )
    }

    /**
     * FFmpeg prints format metadata (which can contain attacker-controlled values) before the
     * real Duration line. The genuine line is the last anchored Duration line that still has a
     * stream line after it; injected Duration lines in stream metadata appear after all streams.
     */
    private fun selectDurationLine(lines: List<String>): Pair<Int, String>? {
        val lastStreamIndex = lines.indexOfLast { STREAM_LINE.containsMatchIn(it) }
        var result: Pair<Int, String>? = null
        for (index in lines.indices) {
            val line = lines[index]
            if (lastStreamIndex >= 0 && index >= lastStreamIndex) continue
            if (DURATION.containsMatchIn(line)) result = index to line
        }
        return result
    }

    private fun durationSeconds(match: MatchResult): Double? {
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toDoubleOrNull() ?: return null
        if (hours < 0 || minutes !in 0..59 || !seconds.isFinite() || seconds < 0.0 || seconds >= 60.0) {
            return null
        }
        val millis = try {
            Math.addExact(
                Math.addExact(
                    Math.multiplyExact(hours, 3_600_000L),
                    Math.multiplyExact(minutes, 60_000L),
                ),
                (seconds * 1_000.0).roundToLong(),
            )
        } catch (error: ArithmeticException) {
            return null
        }
        if (millis < 0) return null
        return millis / 1_000.0
    }

    private val STREAM_LINE = Regex("^[ \\t]*Stream #\\d+:\\d+[^:]*:")
    private val VIDEO_STREAM = Regex("^[ \\t]*Stream #\\d+:\\d+[^:]*:\\s*Video:", RegexOption.IGNORE_CASE)
    private val DIMENSIONS = Regex("(?<![\\d.])(\\d{1,5})x(\\d{1,5})(?![\\d.])")
    private val FPS = Regex(
        "(?<![\\d./])(\\d+(?:\\.\\d+)?)(?:/(\\d+(?:\\.\\d+)?))?\\s+fps\\b",
        RegexOption.IGNORE_CASE,
    )
    private val DURATION = Regex("^[ \\t]*Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)")
    private val DISPLAYMATRIX = Regex(
        "^[ \\t]*displaymatrix:\\s*rotation of\\s*(-?\\d+(?:\\.\\d+)?)\\s*degrees",
        RegexOption.IGNORE_CASE,
    )
}
