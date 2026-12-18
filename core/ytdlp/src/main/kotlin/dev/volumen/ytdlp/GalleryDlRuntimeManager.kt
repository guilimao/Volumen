package dev.volumen.ytdlp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlUpdateState
import dev.volumen.model.GalleryDlVersion
import dev.volumen.network.GalleryDlAssetDownloader
import dev.volumen.network.GalleryDlDownloader
import dev.volumen.network.GalleryDlReleaseSource
import dev.volumen.network.PypiGalleryDlReleaseSource
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Independent gallery-dl updater. With no active pointer the APK's Chaquopy
 * installation remains in use; installed wheels take precedence in the bridge.
 */
@Singleton
class GalleryDlRuntimeManager internal constructor(
    private val store: GalleryDlInstallStore,
    private val releaseSource: GalleryDlReleaseSource,
    private val downloader: GalleryDlDownloader,
    private val probe: GalleryDlRuntimeProbe,
    private val workRoot: File,
    private val bundledVersion: GalleryDlVersion,
    private val dispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        releaseSource: PypiGalleryDlReleaseSource,
        downloader: GalleryDlAssetDownloader,
        probe: YtDlpGalleryDlRuntimeProbe,
    ) : this(
        store = GalleryDlInstaller(context),
        releaseSource = releaseSource,
        downloader = downloader,
        probe = probe,
        workRoot = File(context.cacheDir, "gallery-dl-updates").apply { mkdirs() },
        bundledVersion = GalleryDlVersion(BUNDLED_VERSION),
        dispatcher = Dispatchers.IO,
    )

    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<GalleryDlUpdateState>(GalleryDlUpdateState.Idle)
    val state: StateFlow<GalleryDlUpdateState> = mutableState.asStateFlow()
    private val mutableVersion = MutableStateFlow(store.active()?.version ?: bundledVersion)
    val activeVersion: StateFlow<GalleryDlVersion> = mutableVersion.asStateFlow()
    private val mutableInstalledVersions = MutableStateFlow(store.installedVersions().map { it.version })
    val installedVersions: StateFlow<List<GalleryDlVersion>> = mutableInstalledVersions.asStateFlow()

    /** Null means the bridge should use the GPL-2.0 gallery-dl bundled in the APK. */
    fun activeInstallation(): GalleryDlInstallation? = store.active()

    suspend fun checkForUpdate(): GalleryDlUpdateState = mutex.withLock {
        mutableState.value = GalleryDlUpdateState.Checking
        try {
            val installed = store.active()?.version ?: bundledVersion
            val release = withContext(dispatcher) { releaseSource.fetchLatest() }
            if (release.version > installed) {
                GalleryDlUpdateState.Available(release, installed)
            } else {
                GalleryDlUpdateState.UpToDate(installed)
            }.also { mutableState.value = it }
        } catch (cancelled: CancellationException) {
            mutableState.value = GalleryDlUpdateState.Failed("检查已取消")
            throw cancelled
        } catch (error: Exception) {
            GalleryDlUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        }
    }

    suspend fun update(release: GalleryDlRelease): GalleryDlUpdateState = mutex.withLock {
        val installedVersion = store.active()?.version ?: bundledVersion
        if (release.version <= installedVersion) {
            return@withLock GalleryDlUpdateState.UpToDate(installedVersion)
                .also { mutableState.value = it }
        }
        val existed = store.installedVersions().any { it.version == release.version }
        val work = File(workRoot, "update-${UUID.randomUUID()}")
        var staged: GalleryDlInstallation? = null
        try {
            check(work.mkdirs()) { "Could not create a gallery-dl update directory" }
            mutableState.value = GalleryDlUpdateState.Downloading(0, release.sizeBytes)
            val wheel = File(work, release.fileName)
            withContext(dispatcher) {
                downloader.download(release, wheel).collect { downloaded ->
                    mutableState.value = GalleryDlUpdateState.Downloading(downloaded, release.sizeBytes)
                }
            }
            mutableState.value = GalleryDlUpdateState.Installing
            val installed = withContext(dispatcher) { store.install(wheel, release) }
            staged = installed
            withContext(dispatcher) { probe.probe(installed.directory, installed.version) }
            activateTransactionally(installed)
            GalleryDlUpdateState.Updated(installed.version).also { mutableState.value = it }
        } catch (cancelled: CancellationException) {
            removeFailedStage(staged, release.version, existed, cancelled)
            refreshInstallationState()
            mutableState.value = GalleryDlUpdateState.Failed("更新已取消")
            throw cancelled
        } catch (error: Exception) {
            removeFailedStage(staged, release.version, existed, error)
            refreshInstallationState()
            GalleryDlUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun removeFailedStage(
        staged: GalleryDlInstallation?,
        releaseVersion: GalleryDlVersion,
        existed: Boolean,
        error: Throwable,
    ) {
        val failedVersion = staged?.version ?: releaseVersion
        if (!existed && store.active()?.version != failedVersion &&
            store.installedVersions().any { it.version == failedVersion }
        ) {
            runCatching { store.deleteVersion(failedVersion) }
                .onFailure { error.addSuppressed(it) }
        }
    }

    /** Switches to an already installed version; the previous pointer is restored on failure. */
    suspend fun switchTo(version: GalleryDlVersion): GalleryDlUpdateState = mutex.withLock {
        val target = store.installedVersions().firstOrNull { it.version == version }
        if (target == null) {
            return@withLock GalleryDlUpdateState.Failed("gallery-dl ${version.raw} 尚未安装")
                .also { mutableState.value = it }
        }
        if (store.active()?.version == version) {
            return@withLock GalleryDlUpdateState.UpToDate(version)
                .also { mutableState.value = it }
        }
        try {
            mutableState.value = GalleryDlUpdateState.Installing
            withContext(dispatcher) { probe.probe(target.directory, version) }
            activateTransactionally(target)
            GalleryDlUpdateState.Updated(version).also { mutableState.value = it }
        } catch (cancelled: CancellationException) {
            mutableState.value = GalleryDlUpdateState.Failed("切换已取消")
            throw cancelled
        } catch (error: Exception) {
            refreshInstallationState()
            GalleryDlUpdateState.Failed(error.userMessage()).also { mutableState.value = it }
        }
    }

    private fun activateTransactionally(target: GalleryDlInstallation) {
        val previous = store.active()
        try {
            store.activate(target)
            val active = store.active()
            check(active?.version == target.version && active.sha256.equals(target.sha256, true)) {
                "gallery-dl activation could not be verified"
            }
        } catch (error: Exception) {
            try {
                if (previous != null) store.activate(previous) else store.clearActive()
            } catch (rollbackError: Exception) {
                error.addSuppressed(rollbackError)
                throw IllegalStateException("gallery-dl rollback failed: ${rollbackError.message}", error)
            }
            throw error
        }
        refreshInstallationState()
    }

    private fun refreshInstallationState() {
        mutableVersion.value = store.active()?.version ?: bundledVersion
        mutableInstalledVersions.value = store.installedVersions().map { it.version }
    }

    private fun Throwable.userMessage(): String =
        message?.take(240) ?: "更新 gallery-dl 时发生未知错误"

    companion object {
        /** Keep in sync with the gallery-dl pip version in core/ytdlp/build.gradle.kts. */
        const val BUNDLED_VERSION = "1.32.22"
    }
}
