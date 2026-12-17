package dev.volumen.data.images

import java.io.File

/** Detects supported image formats from their bytes instead of trusting a filename or MIME header. */
object ImageSniffer {
    const val HEADER_SIZE = 12

    fun detect(file: File): ImageFormat? {
        require(file.isFile) { "Image source is not a regular file: ${file.path}" }
        return file.inputStream().use { input ->
            val header = ByteArray(HEADER_SIZE)
            var count = 0
            while (count < header.size) {
                val read = input.read(header, count, header.size - count)
                if (read == -1) break
                count += read
            }
            detect(if (count == header.size) header else header.copyOf(count))
        }
    }

    fun detect(header: ByteArray): ImageFormat? = when {
        header.matchesAscii(0, "GIF87a") || header.matchesAscii(0, "GIF89a") -> ImageFormat.GIF
        header.matchesBytes(0, 0xFF, 0xD8, 0xFF) -> ImageFormat.JPEG
        header.matchesBytes(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> ImageFormat.PNG
        header.matchesAscii(0, "RIFF") && header.matchesAscii(8, "WEBP") -> ImageFormat.WEBP
        else -> null
    }

    private fun ByteArray.matchesAscii(offset: Int, value: String): Boolean {
        if (size < offset + value.length) return false
        for (index in value.indices) {
            if ((this[offset + index].toInt() and 0xFF) != value[index].code) return false
        }
        return true
    }

    private fun ByteArray.matchesBytes(offset: Int, vararg signature: Int): Boolean {
        if (size < offset + signature.size) return false
        for (index in signature.indices) {
            if ((this[offset + index].toInt() and 0xFF) != signature[index]) return false
        }
        return true
    }
}
