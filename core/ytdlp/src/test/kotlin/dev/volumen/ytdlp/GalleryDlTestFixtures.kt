package dev.volumen.ytdlp

import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlVersion
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object GalleryDlTestFixtures {
    fun wheel(
        parent: File,
        version: String = "1.32.23",
        extra: List<Pair<String, String>> = emptyList(),
        licenseText: String = "GNU GENERAL PUBLIC LICENSE Version 2\n",
    ): File {
        val file = File.createTempFile("gallery-dl-test-", ".whl", parent)
        val distInfo = "gallery_dl-$version.dist-info"
        val entries = listOf(
            "gallery_dl/__init__.py" to "",
            "gallery_dl/version.py" to "__version__ = \"$version\"\n",
            "gallery_dl/config.py" to "",
            "gallery_dl/job.py" to "",
            "gallery_dl/extractor/__init__.py" to "",
            "gallery_dl/downloader/__init__.py" to "",
            "$distInfo/METADATA" to """
                Metadata-Version: 2.4
                Name: gallery_dl
                Version: $version
                License: GPL-2.0-only

            """.trimIndent(),
            "$distInfo/WHEEL" to """
                Wheel-Version: 1.0
                Root-Is-Purelib: true
                Tag: py3-none-any

            """.trimIndent(),
            "$distInfo/licenses/LICENSE" to licenseText,
        ) + extra
        file.outputStream().use { raw ->
            ZipOutputStream(raw).use { zip ->
                entries.forEach { (name, content) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
        }
        return file
    }

    fun release(file: File, version: String = "1.32.23") = GalleryDlRelease(
        version = GalleryDlVersion(version),
        assetUrl = "https://files.pythonhosted.org/packages/aa/bb/gallery_dl-$version-py3-none-any.whl",
        sha256 = sha256(file),
        sizeBytes = file.length(),
        releasePageUrl = "https://pypi.org/project/gallery-dl/$version/",
    )

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
