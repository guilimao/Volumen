package dev.volumen.ytdlp

import dev.volumen.model.GalleryDlVersion
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GalleryDlInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `installs atomically and keeps versions for switching`() {
        val root = temporaryFolder.newFolder()
        val installer = GalleryDlInstaller(root)
        val firstWheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.23")
        val secondWheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.33.0")
        val first = installer.install(firstWheel, GalleryDlTestFixtures.release(firstWheel, "1.32.23"))
        val second = installer.install(secondWheel, GalleryDlTestFixtures.release(secondWheel, "1.33.0"))

        assertNull(installer.active())
        assertEquals(listOf("1.33.0", "1.32.23"), installer.installedVersions().map { it.version.raw })
        assertTrue(first.licenseFile.isFile)
        installer.activate(first)
        assertEquals("1.32.23", installer.active()?.version?.raw)
        installer.activate(second)
        assertEquals("1.33.0", installer.active()?.version?.raw)
        assertEquals(2, installer.installedVersions().size)
        installer.activate(first)
        assertEquals("1.32.23", installer.active()?.version?.raw)
        installer.clearActive()
        assertNull(installer.active())
    }

    @Test
    fun `rejects checksum mismatch without installing`() {
        val installer = GalleryDlInstaller(temporaryFolder.newFolder())
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root)
        val release = GalleryDlTestFixtures.release(wheel).copy(sha256 = "0".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { installer.install(wheel, release) }
        assertTrue(installer.installedVersions().isEmpty())
    }

    @Test
    fun `refuses to delete the active version`() {
        val installer = GalleryDlInstaller(temporaryFolder.newFolder())
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root)
        val installed = installer.install(wheel, GalleryDlTestFixtures.release(wheel))
        installer.activate(installed)
        assertThrows(IllegalStateException::class.java) {
            installer.deleteVersion(GalleryDlVersion("1.32.23"))
        }
    }
}
