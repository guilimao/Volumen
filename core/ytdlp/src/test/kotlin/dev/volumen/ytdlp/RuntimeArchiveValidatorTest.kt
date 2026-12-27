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

    @Test
    fun `rejects duplicate entry names`() {
        val original = archive(
            requiredEntries() + (
                "yt_dlp/a.py" to "one"
            ) + (
                "yt_dlp/b.py" to "two"
            ),
        )
        val patched = replaceBytes(
            original.readBytes(),
            "yt_dlp/b.py".toByteArray(),
            "yt_dlp/a.py".toByteArray(),
        )
        val duplicate = temporaryFolder.newFile().apply { writeBytes(patched) }
        assertThrows(IllegalArgumentException::class.java) { validator.validate(duplicate) }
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

    private fun replaceBytes(bytes: ByteArray, from: ByteArray, to: ByteArray): ByteArray {
        require(from.size == to.size)
        val result = bytes.copyOf()
        var index = 0
        while (index <= result.size - from.size) {
            var matches = true
            for (offset in from.indices) {
                if (result[index + offset] != from[offset]) {
                    matches = false
                    break
                }
            }
            if (matches) {
                for (offset in to.indices) result[index + offset] = to[offset]
                index += from.size
            } else {
                index++
            }
        }
        return result
    }
}
