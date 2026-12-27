package dev.volumen.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversionFilesTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `PNG extension with animation chunk is not a still image`() {
        val animated = temporaryFolder.newFile("animated.png").apply {
            writeBytes(PNG_SIGNATURE + pngChunk("IHDR", ByteArray(13)) + pngChunk("acTL", ByteArray(8)))
        }
        val still = temporaryFolder.newFile("still.png").apply {
            writeBytes(PNG_SIGNATURE + pngChunk("IHDR", ByteArray(13)))
        }

        assertFalse(ConversionFiles.isStillImage(animated))
        assertTrue(ConversionFiles.isStillImage(still))
    }

    @Test
    fun `PNG animation control chunk is found beyond the old 32 chunk limit`() {
        val bytes = buildList {
            add(PNG_SIGNATURE)
            add(pngChunk("IHDR", ByteArray(13)))
            repeat(64) { add(pngChunk("tEXt", ByteArray(0))) }
            add(pngChunk("acTL", ByteArray(8)))
        }.fold(ByteArray(0)) { acc, part -> acc + part }
        val animated = temporaryFolder.newFile("late-actl.png").apply { writeBytes(bytes) }

        assertTrue(ConversionFiles.isAnimatedPng(animated))
        assertFalse(ConversionFiles.isStillImage(animated))
    }

    @Test
    fun `PNG scan stops at IDAT and rejects missing signatures`() {
        val idatFirst = temporaryFolder.newFile("idat-first.png").apply {
            writeBytes(
                PNG_SIGNATURE +
                    pngChunk("IHDR", ByteArray(13)) +
                    pngChunk("IDAT", ByteArray(0)) +
                    pngChunk("acTL", ByteArray(8)),
            )
        }
        val noSignature = temporaryFolder.newFile("no-signature.png").apply {
            writeBytes(pngChunk("acTL", ByteArray(8)))
        }

        assertFalse(ConversionFiles.isAnimatedPng(idatFirst))
        assertTrue(ConversionFiles.isStillImage(idatFirst))
        assertFalse(ConversionFiles.isAnimatedPng(noSignature))
    }

    @Test
    fun `WebP inputs are always treated as still images`() {
        val webp = temporaryFolder.newFile("photo.webp").apply { writeBytes(ByteArray(32)) }

        assertTrue(ConversionFiles.isStillImage(webp))
    }

    @Test
    fun `GIF and APNG are image-capable inputs while video is rejected`() {
        val gif = temporaryFolder.newFile("animation.gif").apply { writeBytes(ByteArray(8)) }
        val apng = temporaryFolder.newFile("animation.apng").apply { writeBytes(ByteArray(8)) }
        val png = temporaryFolder.newFile("still.png").apply { writeBytes(ByteArray(8)) }
        val video = temporaryFolder.newFile("clip.mp4").apply { writeBytes(ByteArray(8)) }

        assertEquals(MediaKind.IMAGE, ConversionFiles.validateImageCapableInput(gif))
        assertEquals(MediaKind.IMAGE, ConversionFiles.validateImageCapableInput(apng))
        assertEquals(MediaKind.IMAGE, ConversionFiles.validateImageCapableInput(png))
        val error = assertThrows(ConversionException::class.java) {
            ConversionFiles.validateImageCapableInput(video)
        }
        assertEquals(ConversionException.Kind.UNSUPPORTED_MEDIA, error.kind)
        val strictError = assertThrows(ConversionException::class.java) {
            ConversionFiles.validateInput(gif, MediaKind.IMAGE)
        }
        assertEquals(ConversionException.Kind.UNSUPPORTED_MEDIA, strictError.kind)
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val length = data.size
        val result = ByteArray(4 + 4 + data.size + 4)
        result[0] = (length ushr 24).toByte()
        result[1] = (length ushr 16).toByte()
        result[2] = (length ushr 8).toByte()
        result[3] = length.toByte()
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        typeBytes.copyInto(result, destinationOffset = 4)
        data.copyInto(result, destinationOffset = 8)
        return result
    }

    private companion object {
        val PNG_SIGNATURE = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
    }
}
