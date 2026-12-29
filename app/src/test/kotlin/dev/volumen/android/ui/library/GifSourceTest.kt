package dev.volumen.android.ui.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GifSourceTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun localFileSourceExposesNameSizeAndHeader() {
        val file = temporaryFolder.newFile("anim.gif")
        file.writeBytes(gifHeader(320, 240))
        val source = GifSource.LocalFile(file)

        assertEquals("anim.gif", source.displayName)
        assertTrue(source.exists())
        assertEquals(10L, source.sizeBytes())
        assertEquals(10, requireNotNull(source.openInputStream()).use { it.readBytes().size })

        val expected = GifHeader(320, 240)
        assertEquals(expected, readGifHeader(source))
        assertEquals(expected, readGifHeader(file))
        assertEquals(expected, validateGifHeader(source))
        assertEquals(expected, validateGifHeader(file))
    }

    @Test
    fun bothGifSignaturesAreAccepted() {
        listOf("GIF87a", "GIF89a").forEach { signature ->
            val file = temporaryFolder.newFile("$signature.gif")
            file.writeBytes(gifHeader(64, 32, signature))

            assertEquals(GifHeader(64, 32), readGifHeader(GifSource.LocalFile(file)))
        }
    }

    @Test
    fun missingOrNonGifSourcesReportNoHeader() {
        val missing = File(temporaryFolder.root, "missing.gif")
        val missingSource = GifSource.LocalFile(missing)

        assertFalse(missingSource.exists())
        assertNull(missingSource.sizeBytes())
        assertNull(missingSource.openInputStream())
        assertNull(readGifHeader(missingSource))
        assertNull(readGifHeader(missing))
        assertThrows(MediaTrimException::class.java) { validateGifHeader(missingSource) }

        val notGif = temporaryFolder.newFile("note.gif").apply { writeText("not a gif") }
        assertNull(readGifHeader(notGif))
        assertThrows(MediaTrimException::class.java) { validateGifHeader(notGif) }
    }

    @Test
    fun oversizedLogicalScreenIsRejectedBeforeDecode() {
        val file = temporaryFolder.newFile("huge.gif")
        file.writeBytes(gifHeader(4097, 4097))
        val source = GifSource.LocalFile(file)

        assertEquals(GifHeader(4097, 4097), readGifHeader(source))
        val error = assertThrows(MediaTrimException::class.java) { validateGifHeader(source) }
        assertEquals("GIF 单帧分辨率过大，请先压缩后再试", error.message)
    }

    private fun gifHeader(width: Int, height: Int, signature: String = "GIF89a"): ByteArray =
        signature.toByteArray(Charsets.US_ASCII) + byteArrayOf(
            (width and 0xFF).toByte(),
            ((width shr 8) and 0xFF).toByte(),
            (height and 0xFF).toByte(),
            ((height shr 8) and 0xFF).toByte(),
        )
}
