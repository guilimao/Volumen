package dev.volumen.converter

import kotlin.math.roundToLong

/** Parses the key/value records emitted by FFmpeg's `-progress pipe:1` option. */
class FfmpegProgressParser(initialTotalDurationMillis: Long? = null) {
    @Volatile
    var totalDurationMillis: Long? = initialTotalDurationMillis?.takeIf { it > 0 }
        private set

    private var outputTimeMicros: Long? = null
    private var speed: Double? = null

    fun parse(line: String): ConversionProgress? {
        val record = line.trim()
        val separator = record.indexOf('=')
        if (separator <= 0) return null

        val key = record.substring(0, separator).trim()
        val value = record.substring(separator + 1).trim()
        return when (key) {
            // FFmpeg's historical out_time_ms field is expressed in microseconds.
            "out_time_ms", "out_time_us" -> {
                val micros = value.toLongOrNull() ?: return null
                outputTimeMicros = micros.coerceAtLeast(0)
                progress(finished = false)
            }

            "out_time" -> {
                val micros = parseTimestamp(value) ?: return null
                outputTimeMicros = micros
                progress(finished = false)
            }

            "speed" -> {
                speed = value.removeSuffix("x").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
                null
            }

            "progress" -> {
                if (value == "end") progress(finished = true) else null
            }

            else -> null
        }
    }

    /** Learns the source duration from FFmpeg's normal stderr banner. */
    fun updateTotalDurationFromStderr(line: String) {
        if (totalDurationMillis != null) return
        val match = DURATION_PATTERN.find(line) ?: return
        val hours = match.groupValues[1].toLongOrNull() ?: return
        val minutes = match.groupValues[2].toLongOrNull() ?: return
        val seconds = match.groupValues[3].toDoubleOrNull() ?: return
        val millis = ((hours * 3_600 + minutes * 60) * 1_000 + seconds * 1_000).roundToLong()
        if (millis > 0) totalDurationMillis = millis
    }

    private fun progress(finished: Boolean): ConversionProgress {
        val mediaTime = (outputTimeMicros ?: 0L) / 1_000
        val total = totalDurationMillis
        val fraction = when {
            finished -> 1f
            total != null && total > 0 -> (mediaTime.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
            else -> null
        }
        return ConversionProgress(
            mediaTimeMillis = mediaTime,
            totalDurationMillis = total,
            fraction = fraction,
            speed = speed,
        )
    }

    private fun parseTimestamp(value: String): Long? {
        val parts = value.split(':')
        if (parts.size != 3) return null
        val hours = parts[0].toLongOrNull() ?: return null
        val minutes = parts[1].toLongOrNull() ?: return null
        val seconds = parts[2].toDoubleOrNull() ?: return null
        return ((hours * 3_600 + minutes * 60) * 1_000_000 + seconds * 1_000_000).roundToLong()
    }

    private companion object {
        val DURATION_PATTERN = Regex(
            "Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)",
        )
    }
}
