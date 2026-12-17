package dev.volumen.ytdlp

import android.content.Context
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
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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

    init {
        scope.launch {
            runCatching { ensureInstalled() }
        }
    }

    suspend fun ensureInstalled(): RuntimeInstallation = mutex.withLock {
        android.util.Log.d(TAG, "ensureInstalled: active=${installer.active()?.version}")
        installer.active()?.let {
            mutableVersion.value = it.version
            return@withLock it
        }
        withContext(Dispatchers.IO) {
            installer.ensureBundled(verifier, assets).also {
                android.util.Log.d(TAG, "ensureInstalled: bundled=${it.version}")
                mutableVersion.value = it.version
                settings.setActiveRuntimeVersion(it.version.raw)
            }
        }
    }

    suspend fun checkForUpdate(): RuntimeUpdateState {
        val installed = ensureInstalled()
        return mutex.withLock {
        mutableState.value = RuntimeUpdateState.Checking
        try {
            val release = releaseSource.fetchLatest()
            if (release.version > installed.version) {
                RuntimeUpdateState.Available(release, installed.version)
            } else {
                RuntimeUpdateState.UpToDate(installed.version)
            }.also { mutableState.value = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            RuntimeUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        }
    }
    }

    suspend fun update(release: RuntimeRelease): RuntimeUpdateState {
        val installed = ensureInstalled()
        return mutex.withLock {
        if (release.version <= installed.version) {
            return@withLock RuntimeUpdateState.UpToDate(installed.version).also { mutableState.value = it }
        }
        val activeDownloads = downloads.observeTasks().first().any {
            it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING
        }
        if (activeDownloads) {
            return@withLock RuntimeUpdateState.Failed("请先暂停或等待当前下载完成，再更新 yt-dlp")
                .also { mutableState.value = it }
        }

        val work = File(appContext.cacheDir, "runtime-update-${UUID.randomUUID()}").apply { mkdirs() }
        var staged: RuntimeInstallation? = null
        try {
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
            val publicKey = assets.open("public.key").bufferedReader().use { it.readText() }
            val signedSha = verifier.verifyAndReadChecksum(
                publicKey,
                checksums.readBytes(),
                signature.readBytes(),
                githubDigest = release.sha256,
                publishedAtEpochMs = release.publishedAtEpochMs,
            )

            mutableState.value = RuntimeUpdateState.Downloading(0, release.sizeBytes)
            val archive = File(work, "yt-dlp")
            downloader.download(release.assetUrl, archive, release.sizeBytes).collect { downloaded ->
                mutableState.value = RuntimeUpdateState.Downloading(downloaded, release.sizeBytes)
            }
            mutableState.value = RuntimeUpdateState.Installing
            staged = installer.stage(archive, release, signedSha)
            val probeResult = probe.probe(staged.archive, staged.version)
            check(probeResult.version == staged.version && probeResult.quickJsAvailable) {
                "The new runtime failed its QuickJS health check"
            }
            installer.activate(staged)
            mutableVersion.value = staged.version
            settings.setActiveRuntimeVersion(staged.version.raw)
            RuntimeUpdateState.Updated(staged.version).also { mutableState.value = it }
        } catch (cancelled: CancellationException) {
            mutableState.value = RuntimeUpdateState.Failed("更新已取消")
            throw cancelled
        } catch (error: Exception) {
            staged?.takeIf { installer.active()?.version != it.version }?.let { installer.deleteVersion(it.version) }
            RuntimeUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        } finally {
            work.deleteRecursively()
        }
    }
    }

    private fun Throwable.userMessage(): String = message?.take(240) ?: "更新 yt-dlp 时发生未知错误"

    companion object {
        private const val TAG = "VolumenRuntimeManager"
    }
}
