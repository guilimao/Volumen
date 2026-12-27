package dev.volumen.ytdlp

import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class ValidatedGalleryDlWheel(
    val version: GalleryDlVersion,
    val sha256: String,
    val uncompressedBytes: Long,
)

/** Validates the official pure-Python wheel before any files are installed. */
class GalleryDlWheelValidator {
    fun validate(file: File, expectedVersion: GalleryDlVersion? = null): ValidatedGalleryDlWheel {
        require(file.isFile && file.length() in 1..GalleryDlRelease.MAX_WHEEL_BYTES) {
            "gallery-dl wheel has an invalid size"
        }
        val sha256 = sha256(file)
        file.inputStream().use { raw ->
            ZipInputStream(raw).use { zip ->
                val names = mutableSetOf<String>()
                var version: GalleryDlVersion? = null
                val metadataByName = mutableMapOf<String, String>()
                val licenseByName = mutableMapOf<String, String>()
                var uncompressed = 0L
                var entryCount = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= MAX_ENTRIES) { "gallery-dl wheel has too many entries" }
                    val name = entry.name
                    validateEntryName(name)
                    require(names.add(name)) { "gallery-dl wheel has duplicate entries" }
                    require(!NATIVE_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }) {
                        "gallery-dl wheel must not contain native code"
                    }
                    val bytes = readLimited(zip, MAX_ENTRY_BYTES)
                    uncompressed += bytes.size
                    require(uncompressed <= MAX_UNCOMPRESSED_BYTES) {
                        "gallery-dl wheel expands beyond the limit"
                    }
                    when {
                        name == "gallery_dl/version.py" -> {
                            version = VERSION_LINE.find(bytes.toString(Charsets.UTF_8))
                                ?.groupValues?.get(1)
                                ?.let(GalleryDlVersion::parseOrNull)
                                ?: throw IllegalArgumentException("gallery-dl wheel has no stable version")
                        }
                        name.endsWith(".dist-info/METADATA") -> metadataByName["METADATA"] = bytes.toString(Charsets.UTF_8)
                        name.endsWith(".dist-info/WHEEL") -> metadataByName["WHEEL"] = bytes.toString(Charsets.UTF_8)
                        name.endsWith(".dist-info/licenses/LICENSE") || name.endsWith(".dist-info/LICENSE") ->
                            licenseByName[name] = bytes.toString(Charsets.UTF_8)
                    }
                    zip.closeEntry()
                }

                val resolvedVersion = version ?: throw IllegalArgumentException("gallery-dl wheel is incomplete")
                require(expectedVersion == null || resolvedVersion == expectedVersion) {
                    "gallery-dl wheel version does not match the release metadata"
                }
                val resolvedDistInfo = "gallery_dl-${resolvedVersion.raw}.dist-info"
                require(names.map { it.substringBefore('/') }.filter { DIST_INFO.matches(it) }.toSet() == setOf(resolvedDistInfo)) {
                    "gallery-dl wheel contains metadata for an unexpected version"
                }
                val expectedDataRoot = "gallery_dl-${resolvedVersion.raw}.data"
                require(names.map { it.substringBefore('/') }.filter { DATA_DIR.matches(it) }.all { it == expectedDataRoot }) {
                    "gallery-dl wheel contains data for an unexpected version"
                }
                require(names.containsAll(REQUIRED_FILES.map { it.replace("DIST_INFO", resolvedDistInfo) })) {
                    "gallery-dl wheel is incomplete"
                }
                val licenseName = sequenceOf(
                    "$resolvedDistInfo/licenses/LICENSE",
                    "$resolvedDistInfo/LICENSE",
                ).firstOrNull { it in names }
                    ?: throw IllegalArgumentException("gallery-dl wheel must include its GPL-2.0 license")
                require(isGpl2License(licenseByName[licenseName].orEmpty())) {
                    "gallery-dl wheel license is not GPL-2.0"
                }
                val resolvedMetadata = metadataByName["METADATA"]
                    ?: throw IllegalArgumentException("gallery-dl wheel metadata is missing")
                require(metadataValue(resolvedMetadata, "Name").replace('_', '-').equals("gallery-dl", true)) {
                    "gallery-dl wheel metadata has an unexpected project name"
                }
                require(metadataValue(resolvedMetadata, "Version") == resolvedVersion.raw) {
                    "gallery-dl wheel metadata version does not match version.py"
                }
                require(metadataValue(resolvedMetadata, "License").contains("GPL-2.0", ignoreCase = true)) {
                    "gallery-dl wheel is not licensed under GPL-2.0"
                }
                val resolvedWheel = metadataByName["WHEEL"]
                    ?: throw IllegalArgumentException("gallery-dl wheel metadata is missing")
                require(metadataValue(resolvedWheel, "Root-Is-Purelib").equals("true", true)) {
                    "gallery-dl wheel is not a pure-Python build"
                }
                require(metadataValue(resolvedWheel, "Tag") == "py3-none-any") {
                    "gallery-dl wheel has an unsupported platform tag"
                }
                return ValidatedGalleryDlWheel(resolvedVersion, sha256, uncompressed)
            }
        }
    }

    fun extract(file: File, destination: File, validated: ValidatedGalleryDlWheel): File {
        require(sha256(file).equals(validated.sha256, ignoreCase = true)) {
            "gallery-dl wheel changed after validation"
        }
        destination.mkdirs()
        val destinationRoot = destination.canonicalFile
        file.inputStream().use { raw ->
            ZipInputStream(raw).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    validateEntryName(entry.name)
                    if (entry.name.substringBefore('/').endsWith(".data")) {
                        zip.closeEntry()
                        continue
                    }
                    val target = File(destination, entry.name)
                    require(target.canonicalFile.path.startsWith(destinationRoot.path + File.separator)) {
                        "gallery-dl wheel contains an unsafe path"
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { output ->
                            zip.copyTo(output)
                            output.fd.sync()
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        require(sha256(file).equals(validated.sha256, ignoreCase = true)) {
            "gallery-dl wheel changed during extraction"
        }
        val distInfo = "gallery_dl-${validated.version.raw}.dist-info"
        val license = sequenceOf(
            File(destination, "$distInfo/licenses/LICENSE"),
            File(destination, "$distInfo/LICENSE"),
        ).firstOrNull(File::isFile)
            ?: throw IllegalArgumentException("gallery-dl license is missing after extraction")
        require(isGpl2License(license.readText())) {
            "gallery-dl license is not GPL-2.0 after extraction"
        }
        return license
    }

    private fun isGpl2License(text: String): Boolean =
        text.contains("GNU GENERAL PUBLIC LICENSE", ignoreCase = true) &&
            Regex("""Version\s+2\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)

    private fun validateEntryName(name: String) {
        require(name.isNotEmpty() && !name.startsWith("/") && '\\' !in name && '\u0000' !in name) {
            "gallery-dl wheel contains an unsafe path"
        }
        require(name.split('/').none { it == ".." || it == "." }) {
            "gallery-dl wheel contains path traversal"
        }
        val root = name.substringBefore('/')
        require(root == "gallery_dl" || DIST_INFO.matches(root) || DATA_DIR.matches(root)) {
            "gallery-dl wheel contains an unexpected file: $name"
        }
    }

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size().toLong() + count <= max) { "gallery-dl wheel entry is too large" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun metadataValue(metadata: String, key: String): String =
        metadata.lineSequence().firstOrNull { it.startsWith("$key:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            .orEmpty()

    private fun sha256(file: File): String {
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

    companion object {
        private const val MAX_ENTRIES = 10_000
        private const val MAX_ENTRY_BYTES = 16L * 1024 * 1024
        private const val MAX_UNCOMPRESSED_BYTES = 64L * 1024 * 1024
        private val DIST_INFO = Regex("""gallery_dl-\d+\.\d+\.\d+\.dist-info""")
        private val DATA_DIR = Regex("""gallery_dl-\d+\.\d+\.\d+\.data""")
        private val NATIVE_EXTENSIONS = listOf(".so", ".pyd", ".dll", ".dylib", ".exe", ".pyc", ".pyo")
        private val VERSION_LINE = Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")
        private val REQUIRED_FILES = listOf(
            "gallery_dl/__init__.py",
            "gallery_dl/version.py",
            "gallery_dl/config.py",
            "gallery_dl/job.py",
            "gallery_dl/extractor/__init__.py",
            "gallery_dl/downloader/__init__.py",
            "DIST_INFO/METADATA",
            "DIST_INFO/WHEEL",
        )
    }
}
