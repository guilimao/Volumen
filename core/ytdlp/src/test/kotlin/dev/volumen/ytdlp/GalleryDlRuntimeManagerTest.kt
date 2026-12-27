package dev.volumen.ytdlp

import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlUpdateState
import dev.volumen.model.GalleryDlVersion
import dev.volumen.network.GalleryDlDownloader
import dev.volumen.network.GalleryDlReleaseSource
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryDlRuntimeManagerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `checkForUpdate exposes the official release and installed version`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler))
        val latest = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        harness.source.release = GalleryDlTestFixtures.release(latest, "1.32.24")

        val state = harness.manager.checkForUpdate()

        assertTrue(state is GalleryDlUpdateState.Available)
        state as GalleryDlUpdateState.Available
        assertEquals("1.32.24", state.release.version.raw)
        assertEquals("1.32.23", state.installedVersion.raw)
        assertEquals(state, harness.manager.state.value)
    }

    @Test
    fun `successful update activates the new version and retains the old one`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler))
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        val release = GalleryDlTestFixtures.release(wheel, "1.32.24")
        harness.source.release = release
        harness.downloader.wheel = wheel

        val state = harness.manager.update(release)

        assertEquals(GalleryDlUpdateState.Updated(GalleryDlVersion("1.32.24")), state)
        assertEquals("1.32.24", harness.manager.activeVersion.value.raw)
        assertEquals(listOf("1.32.24", "1.32.23"), harness.manager.installedVersions.value.map { it.raw })
        assertEquals("1.32.24", harness.store.active()?.version?.raw)
    }

    @Test
    fun `failed probe removes the staged version and preserves the active pointer`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler))
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        val release = GalleryDlTestFixtures.release(wheel, "1.32.24")
        harness.downloader.wheel = wheel
        harness.probe.fail = true

        val state = harness.manager.update(release)

        assertTrue(state is GalleryDlUpdateState.Failed)
        assertEquals("1.32.23", harness.store.active()?.version?.raw)
        assertEquals(listOf("1.32.23"), harness.manager.installedVersions.value.map { it.raw })
    }

    @Test
    fun `activation failure rolls back to the previous version`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler))
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        val release = GalleryDlTestFixtures.release(wheel, "1.32.24")
        harness.downloader.wheel = wheel
        harness.store.failNextActivation = true

        val state = harness.manager.update(release)

        assertTrue(state is GalleryDlUpdateState.Failed)
        assertEquals("1.32.23", harness.store.active()?.version?.raw)
        assertEquals("1.32.23", harness.manager.activeVersion.value.raw)
    }

    @Test
    fun `switchTo activates an already installed older version`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler))
        val olderWheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.23")
        val newerWheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        val older = harness.installer.install(
            olderWheel,
            GalleryDlTestFixtures.release(olderWheel, "1.32.23"),
        )
        val newer = harness.installer.install(
            newerWheel,
            GalleryDlTestFixtures.release(newerWheel, "1.32.24"),
        )
        harness.installer.activate(newer)

        val state = harness.manager.switchTo(older.version)

        assertEquals(GalleryDlUpdateState.Updated(GalleryDlVersion("1.32.23")), state)
        assertEquals("1.32.23", harness.store.active()?.version?.raw)
    }

    @Test
    fun `update refuses to activate while a download is active`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler), activeDownloads = { true })
        val wheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        val release = GalleryDlTestFixtures.release(wheel, "1.32.24")
        harness.downloader.wheel = wheel

        val state = harness.manager.update(release)

        assertTrue(state is GalleryDlUpdateState.Failed)
        assertEquals("1.32.23", harness.store.active()?.version?.raw)
        assertEquals(listOf("1.32.23"), harness.manager.installedVersions.value.map { it.raw })
    }

    @Test
    fun `checkForUpdate maps failures to Failed state`() = runTest {
        val harness = harness(UnconfinedTestDispatcher(testScheduler))
        harness.source.error = IllegalStateException("offline")

        val state = harness.manager.checkForUpdate()

        assertTrue(state is GalleryDlUpdateState.Failed)
        assertEquals(state, harness.manager.state.value)
    }

    @Test
    fun `requestCheck completes in the manager scope`() = runBlocking {
        val harness = harness(Dispatchers.IO)
        val latest = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.24")
        harness.source.release = GalleryDlTestFixtures.release(latest, "1.32.24")

        harness.manager.requestCheck()

        val state = withTimeout(5_000) {
            harness.manager.state.first {
                it is GalleryDlUpdateState.Available || it is GalleryDlUpdateState.Failed
            }
        }
        assertTrue(state is GalleryDlUpdateState.Available)
    }

    private fun harness(
        dispatcher: CoroutineDispatcher,
        activeDownloads: suspend () -> Boolean = { false },
    ): Harness {
        val installer = GalleryDlInstaller(temporaryFolder.newFolder())
        val store = FailingActivationStore(installer)
        val previousWheel = GalleryDlTestFixtures.wheel(temporaryFolder.root, "1.32.23")
        val previous = installer.install(
            previousWheel,
            GalleryDlTestFixtures.release(previousWheel, "1.32.23"),
        )
        installer.activate(previous)
        val source = FakeSource()
        val downloader = FakeDownloader()
        val probe = FakeProbe()
        val manager = GalleryDlRuntimeManager(
            store = store,
            releaseSource = source,
            downloader = downloader,
            probe = probe,
            workRoot = temporaryFolder.newFolder(),
            bundledVersion = GalleryDlVersion(GalleryDlRuntimeManager.BUNDLED_VERSION),
            dispatcher = dispatcher,
            activeDownloads = activeDownloads,
        )
        return Harness(manager, store, installer, source, downloader, probe)
    }

    private data class Harness(
        val manager: GalleryDlRuntimeManager,
        val store: FailingActivationStore,
        val installer: GalleryDlInstaller,
        val source: FakeSource,
        val downloader: FakeDownloader,
        val probe: FakeProbe,
    )

    private class FailingActivationStore(
        private val delegate: GalleryDlInstaller,
    ) : GalleryDlInstallStore by delegate {
        var failNextActivation = false

        override fun activate(installation: GalleryDlInstallation) {
            delegate.activate(installation)
            if (failNextActivation) {
                failNextActivation = false
                throw IllegalStateException("simulated activation failure")
            }
        }
    }

    private class FakeSource : GalleryDlReleaseSource {
        var release: GalleryDlRelease? = null
        var error: Exception? = null
        override suspend fun fetchLatest(): GalleryDlRelease {
            error?.let { throw it }
            return checkNotNull(release)
        }
    }

    private class FakeDownloader : GalleryDlDownloader {
        var wheel: File? = null
        override fun download(release: GalleryDlRelease, destination: File): Flow<Long> = flow {
            checkNotNull(wheel).copyTo(destination, overwrite = true)
            emit(destination.length())
        }
    }

    private class FakeProbe : GalleryDlRuntimeProbe {
        var fail = false
        override suspend fun probe(directory: File, expectedVersion: GalleryDlVersion): GalleryDlProbeResult {
            if (fail) throw IllegalStateException("simulated probe failure")
            return GalleryDlProbeResult(expectedVersion, File(directory, "gallery_dl/__init__.py").absolutePath)
        }
    }
}
