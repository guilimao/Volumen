package dev.volumen.ytdlp

import dev.volumen.model.GalleryDlVersion
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GalleryDlWheelValidatorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val validator = GalleryDlWheelValidator()

    @Test
    fun `accepts an official style pure Python wheel`() {
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root)
        val result = validator.validate(wheel, GalleryDlVersion("1.32.23"))
        assertEquals("1.32.23", result.version.raw)
        assertEquals(GalleryDlTestFixtures.sha256(wheel), result.sha256)
    }

    @Test
    fun `rejects traversal and native payloads`() {
        val traversal = GalleryDlTestFixtures.wheel(
            temporaryFolder.root,
            extra = listOf("../escape.py" to "bad"),
        )
        assertThrows(IllegalArgumentException::class.java) { validator.validate(traversal) }
        val native = GalleryDlTestFixtures.wheel(
            temporaryFolder.root,
            extra = listOf("gallery_dl/native.so" to "bad"),
        )
        assertThrows(IllegalArgumentException::class.java) { validator.validate(native) }
    }

    @Test
    fun `rejects a version mismatch`() {
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root)
        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(wheel, GalleryDlVersion("1.32.24"))
        }
    }

    @Test
    fun `extracts the GPL license with the package`() {
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root)
        val validated = validator.validate(wheel)
        val destination = temporaryFolder.newFolder()
        val license = validator.extract(wheel, destination, validated)
        assertTrue(license.isFile)
        assertTrue(File(destination, "gallery_dl/version.py").isFile)
    }

    @Test
    fun `accepts but does not install wheel data files`() {
        val wheel = GalleryDlTestFixtures.wheel(
            temporaryFolder.root,
            extra = listOf("gallery_dl-1.32.23.data/data/share/man/man1/gallery-dl.1" to "manual"),
        )
        val validated = validator.validate(wheel)
        val destination = temporaryFolder.newFolder()
        validator.extract(wheel, destination, validated)
        assertTrue(File(destination, "gallery_dl/version.py").isFile)
        assertFalse(File(destination, "gallery_dl-1.32.23.data").exists())
    }

    @Test
    fun `rejects a wheel without GPL-2 license text`() {
        val mit = GalleryDlTestFixtures.wheel(temporaryFolder.root, licenseText = "MIT License\n")
        assertThrows(IllegalArgumentException::class.java) { validator.validate(mit) }
        val gpl3 = GalleryDlTestFixtures.wheel(
            temporaryFolder.root,
            licenseText = "GNU GENERAL PUBLIC LICENSE Version 3\n",
        )
        assertThrows(IllegalArgumentException::class.java) { validator.validate(gpl3) }
    }

    @Test
    fun `extract rejects a wheel changed after validation`() {
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root)
        val validated = validator.validate(wheel)
        wheel.appendBytes(byteArrayOf(0))
        val destination = temporaryFolder.newFolder()
        assertThrows(IllegalArgumentException::class.java) {
            validator.extract(wheel, destination, validated)
        }
    }
}
