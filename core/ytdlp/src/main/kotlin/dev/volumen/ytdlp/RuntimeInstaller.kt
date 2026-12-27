package dev.volumen.ytdlp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeVersion
import dev.volumen.network.ReleaseSignatureVerifier
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton

data class RuntimeInstallation(
    val version: RuntimeVersion,
    val sha256: String,
    val directory: File,
    val archive: File,
)

/**
 * Stores yt-dlp runtimes. Every mutation and pointer read is serialized by a
 * process-local lock plus an OS file lock so the main process and the
 * downloader process cannot install or clean up each other's runtime.
 */
@Singleton
class RuntimeInstaller internal constructor(
    rootDir: File,
    private val validator: RuntimeArchiveValidator,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        validator: RuntimeArchiveValidator,
    ) : this(
        rootDir = File(context.noBackupFilesDir, "yt-dlp-runtime").apply { mkdirs() },
        validator = validator,
    )

    private val root = rootDir.apply { mkdirs() }
    private val processLock = ReentrantLock()
    private val lockFile = File(this.root, ".lock")
    private val pointerFile = File(this.root, "active")

    @Volatile
    private var verified: VerifiedArchive? = null

    private data class VerifiedArchive(
        val versionRaw: String,
        val sha256: String,
        val length: Long,
        val lastModified: Long,
    )

    /** Fast pointer lookup. The archive hash is cached per process until it changes. */
    fun active(): RuntimeInstallation? = locked { readPointer(forceVerify = false) }

    /** Full integrity check used before launching an inspect or download. */
    fun verifyActive(): RuntimeInstallation? = locked { readPointer(forceVerify = true) }

    suspend fun ensureBundled(
        verifier: ReleaseSignatureVerifier,
        assets: RuntimeAssets,
    ): RuntimeInstallation = locked {
        readPointer(forceVerify = true)?.let { return@locked it }
        val staging = File(root, ".bundled-${UUID.randomUUID()}")
        check(staging.mkdirs()) { "Could not create a runtime staging directory" }
        try {
            val archive = File(staging, "yt-dlp")
            val checksums = File(staging, "SHA2-256SUMS")
            val signature = File(staging, "SHA2-256SUMS.sig")
            assets.open("yt-dlp").copyToAndSync(archive)
            assets.open("SHA2-256SUMS").copyToAndSync(checksums)
            assets.open("SHA2-256SUMS.sig").copyToAndSync(signature)
            val expectedSha = verifier.verifyAndReadChecksum(
                armoredPublicKey = assets.open("public.key").bufferedReader().use { it.readText() },
                signedChecksums = checksums.readBytes(),
                detachedSignature = signature.readBytes(),
            )
            val validated = validator.validate(archive)
            check(validated.sha256.equals(expectedSha, ignoreCase = true)) { "Bundled runtime checksum mismatch" }
            val installed = commit(staging, validated)
            activateLocked(installed)
            installed
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun stage(file: File, release: RuntimeRelease, expectedSha: String): RuntimeInstallation = locked {
        val validated = validator.validate(file, release.version)
        check(validated.sha256.equals(expectedSha, ignoreCase = true)) { "Runtime SHA-256 mismatch" }
        if (release.sha256 != null) {
            check(validated.sha256.equals(release.sha256, ignoreCase = true)) { "GitHub digest mismatch" }
        }
        val staging = File(root, ".download-${UUID.randomUUID()}")
        check(staging.mkdirs()) { "Could not create a runtime staging directory" }
        try {
            val archive = File(staging, "yt-dlp")
            copyFileToAndSync(file, archive)
            val stagedSha = sha256Hex(archive)
            check(stagedSha.equals(validated.sha256, ignoreCase = true)) { "Staged runtime checksum mismatch" }
            commit(staging, validated)
        } finally {
            staging.deleteRecursively()
        }
    }

    fun activate(installation: RuntimeInstallation) = locked { activateLocked(installation) }

    fun deleteVersion(version: RuntimeVersion) = locked {
        val pointedVersion = pointerFile.readTextSafe()
            ?.lines()
            ?.firstOrNull()
            ?.let(RuntimeVersion::parseOrNull)
        check(pointedVersion != version) { "Refusing to delete the active runtime version" }
        val target = versionDirectory(version)
        check(target.canonicalFile.parentFile == root.canonicalFile) { "Refusing to delete an unexpected path" }
        if (target.exists()) {
            check(target.deleteRecursively()) { "Could not delete runtime ${version.raw}" }
            syncDirectory(root)
        }
    }

    /** Removes the active pointer so the next ensureInstalled reinstalls the bundled runtime. */
    fun clearPointer() = locked {
        Files.deleteIfExists(pointerFile.toPath())
        syncDirectory(root)
        verified = null
    }

    /**
     * Retains the active version plus the newest [keep] - 1 other versions so
     * in-flight downloads or inspects that still reference an older runtime
     * are not broken immediately after an update.
     */
    fun cleanupOld(keep: Int = 2) = locked {
        val retain = keep.coerceAtLeast(1)
        val activeVersion = readPointer(forceVerify = false)?.version?.raw
        val versions = root.listFiles()
            ?.mapNotNull { directory ->
                if (!directory.isDirectory) return@mapNotNull null
                val version = directory.name.toVersionOrNull() ?: return@mapNotNull null
                directory to version
            }
            ?.sortedByDescending { it.second }
            .orEmpty()
        val retained = mutableSetOf<String>()
        if (activeVersion != null) retained += activeVersion
        for ((directory, _) in versions) {
            if (retained.size >= retain) break
            retained += directory.name
        }
        for ((directory, _) in versions) {
            if (directory.name in retained) continue
            if (directory.canonicalFile.parentFile != root.canonicalFile) continue
            runCatching { directory.deleteRecursively() }
        }
        root.listFiles()
            ?.filter { file ->
                file.name.startsWith(".bundled-") ||
                    file.name.startsWith(".download-") ||
                    file.name.startsWith(".active-")
            }
            ?.forEach { file -> runCatching { file.deleteRecursively() } }
        syncDirectory(root)
    }

    private fun activateLocked(installation: RuntimeInstallation) {
        val directory = versionDirectory(installation.version)
        val archive = File(directory, "yt-dlp")
        check(directory.isDirectory && archive.isFile) { "The runtime to activate is not installed" }
        check(File(directory, ".installed").readTextSafe() == "${installation.version.raw}\n${installation.sha256}") {
            "The runtime installation marker does not match"
        }
        check(sha256Hex(archive).equals(installation.sha256, ignoreCase = true)) {
            "The runtime archive checksum does not match"
        }
        val tempPointer = File(root, ".active-${UUID.randomUUID()}")
        try {
            writeTextAndSync(tempPointer, "${installation.version.raw}\n${installation.sha256}\n")
            moveReplacing(tempPointer, pointerFile)
            syncDirectory(root)
        } finally {
            tempPointer.delete()
        }
        verified = null
    }

    private fun commit(staging: File, validated: ValidatedRuntime): RuntimeInstallation {
        val target = versionDirectory(validated.version)
        check(target.canonicalFile.parentFile == root.canonicalFile) { "Unsafe runtime directory" }
        val markerText = "${validated.version.raw}\n${validated.sha256}"
        if (target.exists()) {
            val archive = File(target, "yt-dlp")
            val consistent = File(target, ".installed").readTextSafe() == markerText &&
                archive.isFile &&
                runCatching { sha256Hex(archive) }.getOrNull()?.equals(validated.sha256, ignoreCase = true) == true
            if (consistent) return installation(validated.version, validated.sha256)
            check(target.deleteRecursively()) { "Could not remove an inconsistent runtime directory" }
            syncDirectory(root)
        }
        writeTextAndSync(File(staging, ".installed"), markerText)
        syncDirectory(staging)
        check(staging.renameTo(target)) { "Could not commit the runtime directory" }
        syncDirectory(root)
        return installation(validated.version, validated.sha256)
    }

    private fun readPointer(forceVerify: Boolean): RuntimeInstallation? {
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
        val length = archive.length()
        val lastModified = archive.lastModified()
        val cached = verified
        val cacheValid = cached != null &&
            cached.versionRaw == version.raw &&
            cached.sha256.equals(sha, ignoreCase = true) &&
            cached.length == length &&
            cached.lastModified == lastModified
        if (!cacheValid || forceVerify) {
            val actual = runCatching { sha256Hex(archive) }.getOrNull() ?: return null
            if (!actual.equals(sha, ignoreCase = true)) {
                verified = null
                return null
            }
            verified = VerifiedArchive(version.raw, sha.lowercase(), length, lastModified)
        }
        return RuntimeInstallation(version, sha, directory, archive)
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun <T> locked(block: () -> T): T {
        check(!processLock.isHeldByCurrentThread()) { "Nested runtime installer lock" }
        processLock.lock()
        var channel: FileChannel? = null
        var fileLock: FileLock? = null
        try {
            val opened = FileChannel.open(
                lockFile.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            )
            channel = opened
            while (fileLock == null) {
                try {
                    fileLock = opened.lock()
                } catch (_: OverlappingFileLockException) {
                    Thread.sleep(5)
                }
            }
            return block()
        } finally {
            runCatching { fileLock?.release() }
            runCatching { channel?.close() }
            processLock.unlock()
        }
    }

    private fun installation(version: RuntimeVersion, sha: String) =
        RuntimeInstallation(version, sha, versionDirectory(version), File(versionDirectory(version), "yt-dlp"))

    private fun versionDirectory(version: RuntimeVersion) = File(root, version.raw)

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
