package dev.volumen.ytdlp

import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeVersion
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `keeps the previous version after activation and cleans up beyond two`() = runTest {
        val root = temporaryFolder.newFolder()
        val installer = RuntimeInstaller(root, RuntimeArchiveValidator())
        val first = archive("2026.12.11")
        val second = archive("2026.12.12")
        val third = archive("2026.12.13")

        val stagedFirst = installer.stage(first, release("2026.12.11", first), sha256(first))
        installer.activate(stagedFirst)
        assertEquals("2026.12.11", installer.verifyActive()?.version?.raw)

        val stagedSecond = installer.stage(second, release("2026.12.12", second), sha256(second))
        installer.activate(stagedSecond)
        assertEquals("2026.12.12", installer.verifyActive()?.version?.raw)
        assertTrue(File(root, "2026.12.11/yt-dlp").isFile)

        val stagedThird = installer.stage(third, release("2026.12.13", third), sha256(third))
        installer.activate(stagedThird)
        assertEquals("2026.12.13", installer.verifyActive()?.version?.raw)
        installer.cleanupOld(keep = 2)

        val remaining = root.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("2026.") }
            .map { it.name }
            .sorted()
        assertEquals(listOf("2026.12.12", "2026.12.13"), remaining)
    }

    @Test
    fun `detects a tampered active archive and clears the pointer`() = runTest {
        val root = temporaryFolder.newFolder()
        val installer = RuntimeInstaller(root, RuntimeArchiveValidator())
        val file = archive("2026.12.12")
        val staged = installer.stage(file, release("2026.12.12", file), sha256(file))
        installer.activate(staged)
        assertEquals("2026.12.12", installer.verifyActive()?.version?.raw)

        File(root, "2026.12.12/yt-dlp").appendBytes(byteArrayOf(0))
        assertNull(installer.verifyActive())
        assertNull(installer.active())

        installer.clearPointer()
        assertNull(installer.active())
    }

    @Test
    fun `refuses to delete the active version`() = runTest {
        val root = temporaryFolder.newFolder()
        val installer = RuntimeInstaller(root, RuntimeArchiveValidator())
        val file = archive("2026.12.12")
        val staged = installer.stage(file, release("2026.12.12", file), sha256(file))
        installer.activate(staged)

        assertThrows(IllegalStateException::class.java) {
            installer.deleteVersion(staged.version)
        }
    }

    @Test
    fun `stage rejects a checksum mismatch`() = runTest {
        val root = temporaryFolder.newFolder()
        val installer = RuntimeInstaller(root, RuntimeArchiveValidator())
        val file = archive("2026.12.12")
        var failure: Throwable? = null
        try {
            installer.stage(file, release("2026.12.12", file), "0".repeat(64))
        } catch (error: IllegalStateException) {
            failure = error
        }
        assertTrue(failure is IllegalStateException)
        assertTrue(installer.active() == null)
    }

    @Test
    fun `two installer instances serialize through the file lock`() = runBlocking {
        val root = temporaryFolder.newFolder()
        val first = archive("2026.12.11")
        val second = archive("2026.12.12")
        val installers = listOf(
            RuntimeInstaller(root, RuntimeArchiveValidator()),
            RuntimeInstaller(root, RuntimeArchiveValidator()),
        )
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = listOf(
                pool.submit<RuntimeInstallation> {
                    runBlocking { installers[0].stage(first, release("2026.12.11", first), sha256(first)) }
                },
                pool.submit<RuntimeInstallation> {
                    runBlocking { installers[1].stage(second, release("2026.12.12", second), sha256(second)) }
                },
            )
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue(File(root, "2026.12.11/yt-dlp").isFile)
        assertTrue(File(root, "2026.12.12/yt-dlp").isFile)
    }

    private fun release(version: String, file: File) = RuntimeRelease(
        version = RuntimeVersion(version),
        assetUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp",
        checksumUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/$version/SHA2-256SUMS",
        signatureUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/$version/SHA2-256SUMS.sig",
        sizeBytes = file.length(),
        sha256 = sha256(file),
        releasePageUrl = "https://github.com/yt-dlp/yt-dlp/releases/tag/$version",
    )

    private fun sha256(file: File): String = GalleryDlTestFixtures.sha256(file)

    private fun archive(version: String): File {
        val file = temporaryFolder.newFile()
        file.outputStream().use { raw ->
            raw.write("#!/usr/bin/env python3\n".toByteArray())
            ZipOutputStream(raw).use { zip ->
                listOf(
                    "__main__.py" to "print('ok')",
                    "yt_dlp/__init__.py" to "",
                    "yt_dlp/version.py" to "__version__ = '$version'",
                    "yt_dlp_ejs/__init__.py" to "",
                ).forEach { (name, content) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
            }
        }
        return file
    }
}
