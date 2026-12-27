package dev.volumen.converter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversionFilesTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `PNG extension with animation chunk is not a still image`() {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val ihdr = byteArrayOf(0, 0, 0, 13) + "IHDR".toByteArray() + ByteArray(13) + ByteArray(4)
        val actl = byteArrayOf(0, 0, 0, 8) + "acTL".toByteArray() + ByteArray(8) + ByteArray(4)
        val animated = temporaryFolder.newFile("animated.png").apply { writeBytes(signature + ihdr + actl) }
        val still = temporaryFolder.newFile("still.png").apply { writeBytes(signature + ihdr) }

        assertFalse(ConversionFiles.isStillImage(animated))
        assertTrue(ConversionFiles.isStillImage(still))
    }
}
