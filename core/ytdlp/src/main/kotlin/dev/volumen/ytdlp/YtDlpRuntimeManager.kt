package dev.volumen.ytdlp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.DownloadStatus
import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeUpdateState
import dev.volumen.model.RuntimeVersion
import dev.volumen.network.GitHubReleaseSource
import dev.volumen.network.ReleaseSignatureVerifier
import dev.volumen.network.RuntimeAssetDownloader
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Limits progress StateFlow updates while still reporting the final byte count. */
internal class ProgressThrottle(private val totalBytes: Long?) {
    private var lastBytes = -1L
    private var lastReportedAt = 0L

    fun shouldReport(downloaded: Long): Boolean {
        if (downloaded == totalBytes) return true
        if (lastBytes < 0) return true
        val step = ((totalBytes ?: 0L) / 100).coerceAtLeast(64L * 1024)
        val now = System.currentTimeMillis()
        return downloaded - lastBytes >= step || now - lastReportedAt >= 250
    }

    fun mark(downloaded: Long) {
        lastBytes = downloaded
        lastReportedAt = System.currentTimeMillis()
    }
}

@Singleton
class YtDlpRuntimeManager @Inject constructor(
    @ApplicationContext
    context: Context,
    private val releaseSource: GitHubReleaseSource,
    private val downloader: RuntimeAssetDownloader,
    private val verifier: ReleaseSignatureVerifier,
    private val installer: RuntimeInstaller,
    private val assets: RuntimeAssets,
    private val probe: RuntimeProbe,
    private val settings: SettingsRepository,
    private val downloads: DownloadRepository,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<RuntimeUpdateState>(RuntimeUpdateState.Idle)
    val state: StateFlow<RuntimeUpdateState> = mutableState.asStateFlow()
    private val mutableVersion = MutableStateFlow<RuntimeVersion?>(installer.active()?.version)
    val activeVersion: StateFlow<RuntimeVersion?> = mutableVersion.asStateFlow()
    private var cleanedUp = false

    init {
        scope.launch {
            runCatching { ensureInstalled() }
        }
    }

    /** Runs in the manager-owned scope so leaving Settings cannot cancel a check. */
    fun requestCheck() {
        scope.launch { checkForUpdate() }
    }

    /** Runs in the manager-owned scope so leaving Settings cannot cancel an update. */
    fun requestUpdate(release: RuntimeRelease) {
        scope.launch { update(release) }
    }

    suspend fun ensureInstalled(): RuntimeInstallation = mutex.withLock {
        withContext(Dispatchers.IO) {
            val active = installer.verifyActive()
            if (active != null) {
                mutableVersion.value = active.version
                cleanupOldOnce()
                return@withContext active
            }
            runCatching { installer.clearPointer() }
            installer.ensureBundled(verifier, assets).also { installed ->
                mutableVersion.value = installed.version
                settings.setActiveRuntimeVersion(installed.version.raw)
                cleanupOldOnce()
            }
        }
    }

    suspend fun checkForUpdate(): RuntimeUpdateState {
        return try {
            val installed = ensureInstalled()
            mutex.withLock {
                mutableState.value = RuntimeUpdateState.Checking
                try {
                    val release = withContext(Dispatchers.IO) { releaseSource.fetchLatest() }
                    val next = if (release.version > installed.version) {
                        RuntimeUpdateState.Available(release, installed.version)
                    } else {
                        RuntimeUpdateState.UpToDate(installed.version)
                    }
                    mutableState.value = next
                    next
                } catch (cancelled: CancellationException) {
                    mutableState.value = RuntimeUpdateState.Failed("检查已取消")
                    throw cancelled
                } catch (error: Exception) {
                    RuntimeUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
                }
            }
        } catch (cancelled: CancellationException) {
            if (mutableState.value == RuntimeUpdateState.Checking) {
                mutableState.value = RuntimeUpdateState.Failed("检查已取消")
            }
            throw cancelled
        } catch (error: Exception) {
            RuntimeUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        }
    }

    suspend fun update(release: RuntimeRelease): RuntimeUpdateState {
        return try {
            val installed = ensureInstalled()
            mutex.withLock {
                if (release.version <= installed.version) {
                    return@withLock RuntimeUpdateState.UpToDate(installed.version).also { mutableState.value = it }
                }
                if (hasActiveDownloads()) {
                    return@withLock RuntimeUpdateState.Failed(ACTIVE_DOWNLOADS_MESSAGE).also { mutableState.value = it }
                }

                val work = File(appContext.cacheDir, "runtime-update-${UUID.randomUUID()}")
                var staged: RuntimeInstallation? = null
                try {
                    withContext(Dispatchers.IO) { work.mkdirs() }
                    mutableState.value = RuntimeUpdateState.Downloading(0, null)
                    val checksums = File(work, "SHA2-256SUMS")
                    downloader.download(
                        release.checksumUrl,
                        checksums,
                        maxBytes = RuntimeAssetDownloader.MAX_VERIFICATION_BYTES,
                    ).collect { }
                    val signature = File(work, "SHA2-256SUMS.sig")
                    downloader.download(
                        release.signatureUrl,
                        signature,
                        maxBytes = RuntimeAssetDownloader.MAX_VERIFICATION_BYTES,
                    ).collect { }
                    val signedSha = withContext(Dispatchers.IO) {
                        val publicKey = assets.open("public.key").bufferedReader().use { it.readText() }
                        verifier.verifyAndReadChecksum(
                            publicKey,
                            checksums.readBytes(),
                            signature.readBytes(),
                            githubDigest = release.sha256,
                            publishedAtEpochMs = release.publishedAtEpochMs,
                        )
                    }

                    mutableState.value = RuntimeUpdateState.Downloading(0, release.sizeBytes)
                    val archive = File(work, "yt-dlp")
                    val throttle = ProgressThrottle(release.sizeBytes)
                    downloader.download(release.assetUrl, archive, release.sizeBytes).collect { downloaded ->
                        if (throttle.shouldReport(downloaded)) {
                            mutableState.value = RuntimeUpdateState.Downloading(downloaded, release.sizeBytes)
                            throttle.mark(downloaded)
                        }
                    }
                    mutableState.value = RuntimeUpdateState.Installing
                    val stagedInstallation = withContext(Dispatchers.IO) {
                        installer.stage(archive, release, signedSha)
                    }
                    staged = stagedInstallation
                    val probeResult = withContext(Dispatchers.IO) {
                        probe.probe(stagedInstallation.archive, stagedInstallation.version)
                    }
                    check(probeResult.version == stagedInstallation.version && probeResult.quickJsAvailable) {
                        "The new runtime failed its QuickJS health check"
                    }
                    check(!hasActiveDownloads()) { ACTIVE_DOWNLOADS_MESSAGE }
                    withContext(Dispatchers.IO) { installer.activate(stagedInstallation) }
                    mutableVersion.value = stagedInstallation.version
                    withContext(Dispatchers.IO) {
                        settings.setActiveRuntimeVersion(stagedInstallation.version.raw)
                        if (runCatching { installer.cleanupOld() }.isSuccess) cleanedUp = true
                    }
                    RuntimeUpdateState.Updated(stagedInstallation.version).also { mutableState.value = it }
                } catch (cancelled: CancellationException) {
                    cleanupStaged(staged)
                    mutableState.value = RuntimeUpdateState.Failed("更新已取消")
                    throw cancelled
                } catch (error: Exception) {
                    cleanupStaged(staged)
                    RuntimeUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { runCatching { work.deleteRecursively() } }
                }
            }
        } catch (cancelled: CancellationException) {
            val current = mutableState.value
            if (current == RuntimeUpdateState.Checking ||
                current is RuntimeUpdateState.Downloading ||
                current == RuntimeUpdateState.Installing
            ) {
                mutableState.value = RuntimeUpdateState.Failed("更新已取消")
            }
            throw cancelled
        } catch (error: Exception) {
            RuntimeUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        }
    }

    private suspend fun hasActiveDownloads(): Boolean = downloads.observeTasks().first().any {
        it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING
    }

    private fun cleanupOldOnce() {
        if (cleanedUp) return
        if (runCatching { installer.cleanupOld() }.isSuccess) cleanedUp = true
    }

    private suspend fun cleanupStaged(staged: RuntimeInstallation?) {
        val installation = staged ?: return
        withContext(NonCancellable + Dispatchers.IO) {
            if (installer.active()?.version != installation.version) {
                runCatching { installer.deleteVersion(installation.version) }
            }
        }
    }

    private fun Throwable.userMessage(): String = message?.take(240) ?: "更新 yt-dlp 时发生未知错误"

    companion object {
        private const val ACTIVE_DOWNLOADS_MESSAGE = "请先暂停或等待当前下载完成，再更新 yt-dlp"
    }
}
