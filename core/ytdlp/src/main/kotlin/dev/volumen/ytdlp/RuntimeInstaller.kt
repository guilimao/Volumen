package dev.volumen.ytdlp

import android.content.Context
import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeVersion
import dev.volumen.network.ReleaseSignatureVerifier
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class RuntimeInstallation(
    val version: RuntimeVersion,
    val sha256: String,
    val directory: File,
    val archive: File,
)

@Singleton
class RuntimeInstaller @Inject constructor(
    @ApplicationContext
    context: Context,
    private val validator: RuntimeArchiveValidator,
) {
    private val root = File(context.noBackupFilesDir, "yt-dlp-runtime").apply { mkdirs() }
    private val mutex = Mutex()

    fun active(): RuntimeInstallation? = readPointer()

    suspend fun ensureBundled(
        verifier: ReleaseSignatureVerifier,
        assets: RuntimeAssets,
    ): RuntimeInstallation = mutex.withLock {
        active()?.let { return@withLock it }
        val staging = File(root, ".bundled-${UUID.randomUUID()}")
        staging.mkdirs()
        try {
            val archive = File(staging, "yt-dlp")
            val checksums = File(staging, "SHA2-256SUMS")
            val signature = File(staging, "SHA2-256SUMS.sig")
            assets.open("yt-dlp").use { it.copyToAndSync(archive) }
            assets.open("SHA2-256SUMS").use { it.copyToAndSync(checksums) }
            assets.open("SHA2-256SUMS.sig").use { it.copyToAndSync(signature) }
            val expectedSha = verifier.verifyAndReadChecksum(
                armoredPublicKey = assets.open("public.key").bufferedReader().use { it.readText() },
                signedChecksums = checksums.readBytes(),
                detachedSignature = signature.readBytes(),
            )
            val validated = validator.validate(archive)
            check(validated.sha256.equals(expectedSha, ignoreCase = true)) { "Bundled runtime checksum mismatch" }
            val installed = commit(staging, validated)
            activate(installed)
            installed
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun stage(file: File, release: RuntimeRelease, expectedSha: String): RuntimeInstallation = mutex.withLock {
        val validated = validator.validate(file, release.version)
        check(validated.sha256.equals(expectedSha, ignoreCase = true)) { "Runtime SHA-256 mismatch" }
        if (release.sha256 != null) {
            check(validated.sha256.equals(release.sha256, ignoreCase = true)) { "GitHub digest mismatch" }
        }
        val staging = File(root, ".download-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            file.copyTo(File(staging, "yt-dlp"), overwrite = true)
            commit(staging, validated)
        } finally {
            staging.deleteRecursively()
        }
    }

    fun activate(installation: RuntimeInstallation) {
        val tempPointer = File(root, ".active-${UUID.randomUUID()}")
        val payload = "${installation.version.raw}\n${installation.sha256}\n"
        FileOutputStream(tempPointer).use { output ->
            output.write(payload.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        check(tempPointer.renameTo(pointerFile)) { "Could not atomically activate the runtime" }
        cleanupExcept(installation.version)
    }

    fun deleteVersion(version: RuntimeVersion) {
        val target = versionDirectory(version)
        check(target.canonicalFile.parentFile == root.canonicalFile) { "Refusing to delete an unexpected path" }
        target.deleteRecursively()
    }

    private fun commit(staging: File, validated: ValidatedRuntime): RuntimeInstallation {
        val target = versionDirectory(validated.version)
        if (target.exists()) {
            val existingMarker = File(target, ".installed").readTextSafe()
            if (existingMarker == "${validated.version.raw}\n${validated.sha256}") {
                return installation(validated.version, validated.sha256)
            }
            check(target.canonicalFile.parentFile == root.canonicalFile) { "Unsafe runtime directory" }
            target.deleteRecursively()
        }
        val archive = File(staging, "yt-dlp")
        check(staging.renameTo(target)) { "Could not commit the runtime directory" }
        File(target, ".installed").writeText("${validated.version.raw}\n${validated.sha256}")
        return installation(validated.version, validated.sha256)
    }

    private fun readPointer(): RuntimeInstallation? {
        if (!pointerFile.isFile) return null
        val lines = (pointerFile.readTextSafe() ?: return null).lines()
        if (lines.size < 2) return null
        val version = RuntimeVersion.parseOrNull(lines[0]) ?: return null
        val sha = lines[1]
        if (!SHA256.matches(sha)) return null
        val directory = versionDirectory(version)
        val archive = File(directory, "yt-dlp")
        if (!directory.isDirectory || !archive.isFile) return null
        if (File(directory, ".installed").readTextSafe() != "${version.raw}\n$sha") return null
        return RuntimeInstallation(version, sha, directory, archive)
    }

    private fun cleanupExcept(version: RuntimeVersion) {
        root.listFiles()
            ?.filter { it.isDirectory && it.name.toVersionOrNull() != null && it.name != version.raw }
            ?.forEach { it.deleteRecursively() }
    }

    private fun installation(version: RuntimeVersion, sha: String) =
        RuntimeInstallation(version, sha, versionDirectory(version), File(versionDirectory(version), "yt-dlp"))

    private fun versionDirectory(version: RuntimeVersion) = File(root, version.raw)

    private val pointerFile: File get() = File(root, "active")

    private fun File.readTextSafe(): String? = runCatching { readText() }.getOrNull()

    private fun String.toVersionOrNull(): RuntimeVersion? = RuntimeVersion.parseOrNull(this)

    companion object {
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
    }
}

@Singleton
class RuntimeAssets @Inject constructor(@ApplicationContext private val context: Context) {
    fun open(name: String) = context.assets.open(name)
}

private fun java.io.InputStream.copyToAndSync(target: File) {
    target.parentFile?.mkdirs()
    use { input ->
        FileOutputStream(target).use { output ->
            input.copyTo(output)
            output.fd.sync()
        }
    }
}
