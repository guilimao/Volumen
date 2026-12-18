package dev.volumen.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SaveFolderTest {
    @Test
    fun `defaults to Volumen and accepts the length limit`() {
        assertEquals("Volumen", AppSettings().saveFolder)
        assertEquals("Volumen", SaveFolder.DEFAULT_VALUE)
        assertNull(SaveFolder.validationError("a".repeat(SaveFolder.MAX_LENGTH)))
        assertNotNull(SaveFolder.validationError("a".repeat(SaveFolder.MAX_LENGTH + 1)))
    }

    @Test
    fun `normalizes whitespace and nested relative paths`() {
        assertEquals("Media/Clips", SaveFolder.normalize("  Media\\Clips  "))
        assertEquals("Media/Clips", SaveFolder.normalize("Media//Clips/"))
    }

    @Test
    fun `rejects empty absolute and traversal paths`() {
        val invalidFolders = listOf(
            "",
            "   ",
            "/storage/emulated/0/Download/Media",
            "\\storage\\emulated\\0\\Download\\Media",
            "C:\\Download\\Media",
            "C:Media",
            "../Media",
            "Media/../Other",
            "Media\\..\\Other",
            "./Media",
            "Media\u0000Clips",
        )

        invalidFolders.forEach { folder ->
            assertNotNull("Expected $folder to be rejected", SaveFolder.validationError(folder))
        }
    }
}
