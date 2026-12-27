package dev.volumen.converter

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegRunnerTest {
    private val runner = FfmpegRunner(File("/nonexistent/libffmpeg.so"))

    @Test
    fun `temporary output stays within NAME_MAX and keeps the extension`() {
        val output = File("/output/" + "a".repeat(240) + ".mp4")

        val temporary = runner.temporaryOutputFile(output)

        assertEquals(output.parentFile, temporary.parentFile)
        assertEquals("mp4", temporary.extension)
        assertTrue(temporary.name.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(temporary.name.startsWith(".volumen-"))
        assertNotEquals(output.name, temporary.name)
    }

    @Test
    fun `temporary output truncates multibyte names without splitting characters`() {
        val output = File("/output/" + "\u5e27".repeat(120) + ".png")

        val temporary = runner.temporaryOutputFile(output)
        val bytes = temporary.name.toByteArray(Charsets.UTF_8)

        assertEquals("png", temporary.extension)
        assertTrue(bytes.size <= 255)
        assertEquals(temporary.name, String(bytes, Charsets.UTF_8))
        assertTrue(temporary.name.none { it == '\uFFFD' })
    }

    @Test
    fun `temporary output keeps a readable suffix of the final name`() {
        val temporary = runner.temporaryOutputFile(File("/output/clip.mp4"))

        assertTrue(temporary.name.endsWith("-clip.mp4"))
    }
}
