package dev.volumen.ytdlp

import dev.volumen.model.RuntimeVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PushbackInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

data class ValidatedRuntime(
    val version: RuntimeVersion,
    val sha256: String,
    val uncompressedBytes: Long,
)

/** Validates the official shebang+ZIP distribution before it is made active. */
@Singleton
class RuntimeArchiveValidator @Inject constructor() {
    fun validate(file: File, expectedVersion: RuntimeVersion? = null): ValidatedRuntime {
        require(file.isFile && file.length() in 1..MAX_ARCHIVE_BYTES) { "Runtime archive has an invalid size" }
        val sha256 = sha256(file)
        file.inputStream().use { raw ->
            val input = PushbackInputStream(raw, 4)
            prepareZipStream(input)
            ZipInputStream(input).use { zip ->
                val names = mutableSetOf<String>()
                var uncompressed = 0L
                var entryCount = 0
                var versionText: String? = null
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= MAX_ENTRIES) { "Runtime archive has too many entries" }
                    val name = entry.name
                    require(!name.startsWith("/") && '\\' !in name && '\u0000' !in name) {
                        "Runtime archive contains an unsafe path"
                    }
                    require(name.split('/').none { it == ".." || it == "." }) {
                        "Runtime archive contains path traversal"
                    }
                    val root = name.substringBefore('/')
                    require(root in ALLOWED_ROOTS) { "Runtime archive contains an unexpected file: $name" }
                    require(!NATIVE_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }) {
                        "Runtime archive must not contain native code"
                    }
                    require(entry.size <= MAX_ENTRY_BYTES) { "Runtime archive entry is too large" }
                    require(names.add(name)) { "Runtime archive has duplicate entries: $name" }

                    // Always stream every entry through a bounded reader instead
                    // of trusting the declared size, so deflate bombs and
                    // inconsistent local headers cannot bypass the limits.
                    val versionBytes = if (name == "yt_dlp/version.py") ByteArrayOutputStream() else null
                    var actual = 0L
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        actual += count
                        require(actual <= MAX_ENTRY_BYTES) { "Runtime archive entry is too large" }
                        require(uncompressed + actual <= MAX_UNCOMPRESSED_BYTES) {
                            "Runtime archive expands beyond the limit"
                        }
                        if (versionBytes != null) {
                            require(actual <= MAX_VERSION_FILE_BYTES) { "Runtime version module is too large" }
                            versionBytes.write(buffer, 0, count)
                        }
                    }
                    if (entry.size >= 0) {
                        require(actual == entry.size) { "Runtime archive entry size is inconsistent" }
                    }
                    uncompressed += actual
                    if (versionBytes != null) {
                        versionText = versionBytes.toByteArray().toString(Charsets.UTF_8)
                    }
                    require(uncompressed <= MAX_UNCOMPRESSED_BYTES) { "Runtime archive expands beyond the limit" }
                    zip.closeEntry()
                }
                require(REQUIRED_FILES.all { it in names }) { "Runtime archive is incomplete" }
                val version = VERSION_LINE.find(versionText.orEmpty())?.groupValues?.get(1)
                    ?.let(RuntimeVersion::parseOrNull)
                    ?: throw IllegalArgumentException("Runtime archive has no stable version")
                require(expectedVersion == null || version == expectedVersion) {
                    "Runtime version does not match the signed release metadata"
                }
                return ValidatedRuntime(version, sha256, uncompressed)
            }
        }
    }

    /** Python zipimport accepts a shebang prefix, while java.util.zip.ZipFile does not. */
    private fun prepareZipStream(input: PushbackInputStream) {
        val prefix = ByteArray(4)
        var offset = 0
        while (offset < prefix.size) {
            val count = input.read(prefix, offset, prefix.size - offset)
            if (count < 0) break
            offset += count
        }
        if (offset < prefix.size) throw IllegalArgumentException("Runtime archive is truncated")
        if (prefix[0] == '#'.code.toByte() && prefix[1] == '!'.code.toByte()) {
            for (index in 2 until prefix.size) {
                if (prefix[index] == '\n'.code.toByte()) return
            }
            while (true) {
                val value = input.read()
                if (value < 0) throw IllegalArgumentException("Runtime archive has an invalid shebang")
                if (value == '\n'.code) return
            }
        }
        input.unread(prefix)
    }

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
        const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
        private const val MAX_ENTRIES = 20_000
        private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
        private const val MAX_UNCOMPRESSED_BYTES = 128L * 1024 * 1024
        private const val MAX_VERSION_FILE_BYTES = 16 * 1024
        private val ALLOWED_ROOTS = setOf("yt_dlp", "yt_dlp_ejs", "__main__.py")
        private val REQUIRED_FILES = setOf("__main__.py", "yt_dlp/__init__.py", "yt_dlp/version.py", "yt_dlp_ejs/__init__.py")
        private val NATIVE_EXTENSIONS = listOf(".so", ".dll", ".exe", ".dylib", ".pyc", ".pyo")
        private val VERSION_LINE = Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")
    }
}
