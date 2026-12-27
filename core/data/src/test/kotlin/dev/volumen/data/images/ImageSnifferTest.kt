package dev.volumen.data.images

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageSnifferTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val headers = mapOf(
        ImageFormat.GIF to byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61),
        ImageFormat.JPEG to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
        ImageFormat.PNG to byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
        ),
        ImageFormat.WEBP to byteArrayOf(
            0x52,
            0x49,
            0x46,
            0x46,
            0,
            0,
            0,
            0,
            0x57,
            0x45,
            0x42,
            0x50,
        ),
        ImageFormat.BMP to byteArrayOf(0x42, 0x4D),
    )

    @Test
    fun `detects every supported image header`() {
        assertEquals(ImageFormat.GIF, ImageSniffer.detect("GIF87a".toByteArray()))
        headers.forEach { (format, header) ->
            assertEquals(format, ImageSniffer.detect(header))
            assertEquals(format, ImageSniffer.detect(header + ByteArray(16)))
        }
    }

    @Test
    fun `reads image format from file regardless of extension`() {
        val source = temporaryFolder.newFile("misleading.jpg")
        source.writeBytes(headers.getValue(ImageFormat.PNG) + byteArrayOf(1, 2, 3))

        assertEquals(ImageFormat.PNG, ImageSniffer.detect(source))
    }

    @Test
    fun `detects APNG animation chunk before IDAT`() {
        val source = temporaryFolder.newFile("animation.png")
        val ihdr = byteArrayOf(0, 0, 0, 13) + "IHDR".toByteArray() + ByteArray(13) + ByteArray(4)
        val actl = byteArrayOf(0, 0, 0, 8) + "acTL".toByteArray() + ByteArray(8) + ByteArray(4)
        source.writeBytes(headers.getValue(ImageFormat.PNG) + ihdr + actl)

        assertEquals(ImageFormat.APNG, ImageSniffer.detect(source))
    }

    @Test
    fun `rejects truncated headers and empty files`() {
        headers.forEach { (_, header) ->
            assertNull(ImageSniffer.detect(header.copyOf(header.size - 1)))
        }
        assertNull(ImageSniffer.detect(byteArrayOf()))

        val empty = temporaryFolder.newFile("empty.png")
        assertNull(ImageSniffer.detect(empty))
    }

    @Test
    fun `rejects unrelated and near-miss headers`() {
        assertNull(ImageSniffer.detect("not an image".toByteArray()))
        assertNull(ImageSniffer.detect(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertNull(
            ImageSniffer.detect(
                byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x58),
            ),
        )
    }

    @Test
    fun `normalizes extensions to canonical extension and MIME type`() {
        val aliases = mapOf(
            "gif" to ImageFormat.GIF,
            " .GIF " to ImageFormat.GIF,
            "jpg" to ImageFormat.JPEG,
            "JPEG" to ImageFormat.JPEG,
            " .jPeG " to ImageFormat.JPEG,
            "jpe" to ImageFormat.JPEG,
            "jfif" to ImageFormat.JPEG,
            ".png" to ImageFormat.PNG,
            "apng" to ImageFormat.APNG,
            " WEBP " to ImageFormat.WEBP,
            "bmp" to ImageFormat.BMP,
            " .BMP " to ImageFormat.BMP,
        )

        aliases.forEach { (extension, format) ->
            assertEquals(format, ImageFormat.fromExtension(extension))
        }
        assertEquals("gif", ImageFormat.GIF.extension)
        assertEquals("image/gif", ImageFormat.GIF.mimeType)
        assertEquals("jpg", ImageFormat.JPEG.extension)
        assertEquals("image/jpeg", ImageFormat.JPEG.mimeType)
        assertEquals("png", ImageFormat.PNG.extension)
        assertEquals("image/png", ImageFormat.PNG.mimeType)
        assertEquals("apng", ImageFormat.APNG.extension)
        assertEquals("image/png", ImageFormat.APNG.mimeType)
        assertEquals("webp", ImageFormat.WEBP.extension)
        assertEquals("image/webp", ImageFormat.WEBP.mimeType)
        assertEquals("bmp", ImageFormat.BMP.extension)
        assertEquals("image/bmp", ImageFormat.BMP.mimeType)
    }

    @Test
    fun `detects bmp files by header regardless of extension`() {
        val source = temporaryFolder.newFile("picture.bin")
        source.writeBytes(byteArrayOf(0x42, 0x4D) + ByteArray(30) { 0x01 })

        assertEquals(ImageFormat.BMP, ImageSniffer.detect(source))
    }

    @Test
    fun `returns null for missing or unknown extensions`() {
        assertNull(ImageFormat.fromExtension(null))
        assertNull(ImageFormat.fromExtension(""))
        assertNull(ImageFormat.fromExtension("."))
        assertNull(ImageFormat.fromExtension("mp4"))
    }

    @Test
    fun `missing file cannot be sniffed`() {
        val missing = File(temporaryFolder.root, "missing.png")

        val error = runCatching { ImageSniffer.detect(missing) }.exceptionOrNull()

        assertEquals(IllegalArgumentException::class.java, error?.javaClass)
    }
}
