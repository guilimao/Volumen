package dev.volumen.ytdlp

import dev.volumen.model.RuntimeVersion
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeArchiveValidatorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val validator = RuntimeArchiveValidator()

    @Test
    fun `accepts an official style shebang zip`() {
        val archive = archive(
            "__main__.py" to "print('ok')",
            "yt_dlp/__init__.py" to "",
            "yt_dlp/version.py" to "__version__ = '2026.12.12'",
            "yt_dlp_ejs/__init__.py" to "",
        )
        val result = validator.validate(archive, RuntimeVersion("2026.12.12"))
        assertEquals("2026.12.12", result.version.raw)
        assertEquals(64, result.sha256.length)
    }

    @Test
    fun `rejects traversal and native payloads`() {
        val traversal = archive(
            requiredEntries() + ("../escape.py" to "bad"),
        )
        assertThrows(IllegalArgumentException::class.java) { validator.validate(traversal) }
        val native = archive(requiredEntries() + ("yt_dlp/native.so" to "bad"))
        assertThrows(IllegalArgumentException::class.java) { validator.validate(native) }
    }

    @Test
    fun `rejects a version that does not match the release`() {
        val archive = archive(requiredEntries())
        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(archive, RuntimeVersion("2026.12.13"))
        }
    }

    private fun requiredEntries() = listOf(
        "__main__.py" to "print('ok')",
        "yt_dlp/__init__.py" to "",
        "yt_dlp/version.py" to "__version__ = '2026.12.12'",
        "yt_dlp_ejs/__init__.py" to "",
    )

    private fun archive(entries: List<Pair<String, String>>): File = archive(*entries.toTypedArray())

    private fun archive(vararg entries: Pair<String, String>): File {
        val file = temporaryFolder.newFile()
        file.outputStream().use { raw ->
            raw.write("#!/usr/bin/env python3\n".toByteArray())
            ZipOutputStream(raw).use { zip ->
                entries.forEach { (name, content) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
            }
        }
        return file
    }
}
