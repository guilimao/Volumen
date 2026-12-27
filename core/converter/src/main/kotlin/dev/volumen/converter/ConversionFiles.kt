package dev.volumen.converter

import java.io.File
import java.io.DataInputStream
import java.util.Locale

internal object ConversionFiles {
    fun isStillImage(file: File): Boolean =
        when (file.extension.lowercase(Locale.US)) {
            "jpg", "jpeg", "bmp" -> true
            "png" -> !isAnimatedPng(file)
            "webp" -> true
            else -> false
        }

    fun isAnimatedPng(file: File): Boolean = runCatching {
        DataInputStream(file.inputStream()).use { input ->
            input.skipBytes(8)
            repeat(32) {
                val length = input.readInt()
                if (length < 0) return@use false
                val type = ByteArray(4)
                input.readFully(type)
                if (type.asciiEquals("acTL")) return@use true
                if (type.asciiEquals("IDAT")) return@use false
                var remaining = length.toLong() + 4
                while (remaining > 0) {
                    val skipped = input.skip(remaining)
                    if (skipped <= 0) return@use false
                    remaining -= skipped
                }
            }
            false
        }
    }.getOrDefault(false)

    private fun ByteArray.asciiEquals(value: String): Boolean =
        size == value.length && value.indices.all { this[it].toInt() and 0xFF == value[it].code }

    fun validateInput(file: File, vararg allowedKinds: MediaKind): MediaKind {
        if (!file.isFile) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "Input file does not exist or is not a regular file: ${file.absolutePath}",
            )
        }
        if (!file.canRead()) {
            throw ConversionException(
                ConversionException.Kind.PERMISSION_DENIED,
                "Input file is not readable: ${file.absolutePath}",
            )
        }
        val kind = kindOf(file)
        if (kind == null || kind !in allowedKinds) {
            val expected = allowedKinds.joinToString("/") { it.name.lowercase(Locale.ROOT) }
            throw ConversionException(
                ConversionException.Kind.UNSUPPORTED_MEDIA,
                "Expected $expected input, but got ${file.extension.ifBlank { "an unknown extension" }}",
            )
        }
        return kind
    }

    fun resolveOutput(
        input: File,
        outputDirectory: File,
        outputFileName: String?,
        extension: String,
        suffix: String,
    ): File {
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Could not create output directory: ${outputDirectory.absolutePath}",
            )
        }
        if (!outputDirectory.isDirectory || !outputDirectory.canWrite()) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output directory is not writable: ${outputDirectory.absolutePath}",
            )
        }

        val sourceName = input.nameWithoutExtension.ifBlank { "output" }
        val requestedName = outputFileName ?: "$sourceName-$suffix.$extension"
        if (requestedName.isBlank() || requestedName == "." || requestedName == ".." ||
            requestedName.contains('/') || requestedName.contains('\\') ||
            requestedName.contains('\u0000')
        ) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file name must be a plain file name without path separators",
            )
        }

        val name = if (File(requestedName).extension.isBlank()) {
            "$requestedName.$extension"
        } else {
            requestedName
        }
        if (!File(name).extension.equals(extension, ignoreCase = true)) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file name must end with .$extension",
            )
        }

        val output = File(outputDirectory, name).absoluteFile
        if (output.exists()) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file already exists: ${output.absolutePath}",
            )
        }
        return output
    }

    private fun kindOf(file: File): MediaKind? = when (file.extension.lowercase(Locale.ROOT)) {
        "jpg", "jpeg", "png", "webp" -> MediaKind.IMAGE
        "mp4", "webm", "mkv", "mov", "m4v", "avi", "3gp", "ogv", "gif", "apng" -> MediaKind.VIDEO
        "m4a", "mp3", "aac", "wav", "ogg", "flac", "opus" -> MediaKind.AUDIO
        else -> null
    }
}
