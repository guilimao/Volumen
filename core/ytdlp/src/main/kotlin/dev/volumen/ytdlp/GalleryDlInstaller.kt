package dev.volumen.ytdlp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlVersion
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject

data class GalleryDlInstallation(
    val version: GalleryDlVersion,
    val sha256: String,
    val directory: File,
    val licenseFile: File,
)

interface GalleryDlInstallStore {
    fun active(): GalleryDlInstallation?
    fun installedVersions(): List<GalleryDlInstallation>
    fun install(file: File, release: GalleryDlRelease): GalleryDlInstallation
    fun activate(installation: GalleryDlInstallation)
    fun clearActive()
    fun deleteVersion(version: GalleryDlVersion)
}

/** Keeps installed versions so users can switch or roll back without downloading again. */
class GalleryDlInstaller internal constructor(private val root: File) : GalleryDlInstallStore {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        File(context.noBackupFilesDir, "gallery-dl-runtime").apply { mkdirs() },
    )

    private val validator = GalleryDlWheelValidator()

    override fun active(): GalleryDlInstallation? = readPointer()

    override fun installedVersions(): List<GalleryDlInstallation> =
        root.listFiles()
            ?.filter { it.isDirectory && it.name.toVersionOrNull() != null }
            ?.mapNotNull { readInstallation(it) }
            ?.sortedByDescending { it.version }
            .orEmpty()

    override fun install(file: File, release: GalleryDlRelease): GalleryDlInstallation {
        val staging = File(root, ".staging-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val copy = File(root, ".wheel-${UUID.randomUUID()}")
        try {
            // Validate and extract from a private copy so a file changed after
            // validation cannot race with the extracted contents.
            copyFileToAndSync(file, copy)
            val validated = validator.validate(copy, release.version)
            require(validated.sha256.equals(release.sha256, ignoreCase = true)) {
                "gallery-dl wheel SHA-256 mismatch"
            }
            val license = validator.extract(copy, staging, validated)
            writeMarker(staging, release.version, validated.sha256)
            syncDirectory(staging)
            return commit(staging, release.version, validated.sha256, license)
        } finally {
            staging.deleteRecursively()
            copy.delete()
        }
    }

    override fun activate(installation: GalleryDlInstallation) {
        val stored = readInstallation(versionDirectory(installation.version))
        check(stored != null && stored.sha256.equals(installation.sha256, ignoreCase = true)) {
            "Refusing to activate an uninstalled gallery-dl version"
        }
        val temporary = File(root, ".active-${UUID.randomUUID()}")
        try {
            FileOutputStream(temporary).use { output ->
                output.write("${installation.version.raw}\n${installation.sha256}\n".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                pointerFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            syncDirectory(root)
        } finally {
            temporary.delete()
        }
    }

    override fun clearActive() {
        Files.deleteIfExists(pointerFile.toPath())
        syncDirectory(root)
    }

    override fun deleteVersion(version: GalleryDlVersion) {
        val target = versionDirectory(version)
        check(target.canonicalFile.parentFile == root.canonicalFile) {
            "Refusing to delete an unexpected gallery-dl path"
        }
        check(active()?.version != version) { "Refusing to delete the active gallery-dl version" }
        check(target.deleteRecursively()) { "Could not delete gallery-dl ${version.raw}" }
        syncDirectory(root)
    }

    private fun commit(
        staging: File,
        version: GalleryDlVersion,
        sha256: String,
        license: File,
    ): GalleryDlInstallation {
        val target = versionDirectory(version)
        if (target.exists()) {
            val existing = readInstallation(target)
            if (existing != null && existing.sha256.equals(sha256, ignoreCase = true)) return existing
            throw IllegalStateException("gallery-dl ${version.raw} has an inconsistent installation")
        }
        check(target.canonicalFile.parentFile == root.canonicalFile) { "Unsafe gallery-dl directory" }
        val relativeLicense = license.relativeTo(staging).path
        check(staging.renameTo(target)) { "Could not atomically install gallery-dl" }
        syncDirectory(root)
        return GalleryDlInstallation(
            version = version,
            sha256 = sha256,
            directory = target,
            licenseFile = File(target, relativeLicense),
        )
    }

    private fun readPointer(): GalleryDlInstallation? {
        if (!pointerFile.isFile) return null
        val lines = runCatching { pointerFile.readText() }.getOrNull()?.lines() ?: return null
        if (lines.size < 2) return null
        val version = lines[0].toVersionOrNull() ?: return null
        val sha256 = lines[1]
        if (!SHA256.matches(sha256)) return null
        return readInstallation(versionDirectory(version))?.takeIf { it.sha256.equals(sha256, true) }
    }

    private fun readInstallation(directory: File): GalleryDlInstallation? {
        if (!directory.isDirectory) return null
        val version = directory.name.toVersionOrNull() ?: return null
        val marker = runCatching { File(directory, MARKER).readText() }.getOrNull() ?: return null
        val lines = marker.lines()
        if (lines.size < 2 || lines[0] != version.raw || !SHA256.matches(lines[1])) return null
        val distInfo = "gallery_dl-${version.raw}.dist-info"
        val license = sequenceOf(
            File(directory, "$distInfo/licenses/LICENSE"),
            File(directory, "$distInfo/LICENSE"),
        ).firstOrNull(File::isFile) ?: return null
        if (!File(directory, "gallery_dl/version.py").isFile) return null
        return GalleryDlInstallation(version, lines[1], directory, license)
    }

    private fun writeMarker(directory: File, version: GalleryDlVersion, sha256: String) {
        writeTextAndSync(File(directory, MARKER), "${version.raw}\n$sha256\n")
    }

    private fun versionDirectory(version: GalleryDlVersion) = File(root, version.raw)

    private val pointerFile: File get() = File(root, "active")

    private fun String.toVersionOrNull(): GalleryDlVersion? = GalleryDlVersion.parseOrNull(this)

    companion object {
        private const val MARKER = ".volumen-installed"
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
    }
}
