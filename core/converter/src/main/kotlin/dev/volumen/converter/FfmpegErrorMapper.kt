package dev.volumen.converter

internal object FfmpegErrorMapper {
    private val ANSI_ESCAPE = Regex("\\u001B\\[[;\\d]*m")

    fun map(stderr: String, exitCode: Int): ConversionException {
        val cleaned = ANSI_ESCAPE.replace(stderr, "").trim()
        val lowered = cleaned.lowercase()
        val kind = when {
            "permission denied" in lowered || "read-only file system" in lowered ->
                ConversionException.Kind.PERMISSION_DENIED

            "unknown encoder" in lowered || "encoder" in lowered && "not found" in lowered ||
                "error selecting an encoder" in lowered ||
                "cannot find a decoder for codec id" in lowered ||
                "no such decoder" in lowered ||
                "decoder (codec" in lowered && "not found" in lowered ||
                "no such filter" in lowered ||
                "error selecting an output format" in lowered ->
                ConversionException.Kind.CODEC_UNAVAILABLE

            "output file exists" in lowered || "already exists" in lowered && "-y" in lowered ||
                "unable to choose an output format" in lowered ||
                "error initializing the muxer" in lowered ->
                ConversionException.Kind.INVALID_OUTPUT

            "no such file or directory" in lowered ->
                ConversionException.Kind.INVALID_INPUT

            "invalid data found when processing input" in lowered ||
                "moov atom not found" in lowered ||
                "error while decoding stream" in lowered ||
                "error while opening decoder" in lowered ->
                ConversionException.Kind.UNSUPPORTED_MEDIA

            "no space left on device" in lowered || "input/output error" in lowered ->
                ConversionException.Kind.IO_ERROR

            else -> ConversionException.Kind.PROCESS_FAILED
        }

        val summary = cleaned.lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .lastOrNull()
            .orEmpty()
            .take(600)
        val message = buildString {
            append("FFmpeg exited with code ")
            append(exitCode)
            if (summary.isNotEmpty()) {
                append(": ")
                append(summary)
            }
        }
        return ConversionException(
            kind = kind,
            message = message,
            diagnostics = cleaned.takeLast(16_000).ifBlank { null },
        )
    }
}
