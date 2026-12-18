package dev.volumen.android

import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.downloader.DownloadService
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.MediaErrorCode
import dev.volumen.model.MediaException
import dev.volumen.model.MediaKind
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun downloadsDirectImage() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalImageServer(asset("test1.png"), asset("test2.png"), asset("test.gif")).use { server ->
                val info = withTimeout(30_000) { entryPoint.engineGateway().inspect(server.imageUrl) }
                assertEquals(MediaKind.IMAGE, info.kind)
                assertTrue(info.engine.contains("gallery-dl"))
                assertNotNull(info.directUrl)
                downloadAndVerify(entryPoint, server.imageUrl, info.title, info.engine, info.kind, info.directUrl, info.extension, 1)
            }
        }
    }

    @Test
    fun downloadsDirectGif() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalImageServer(asset("test1.png"), asset("test2.png"), asset("test.gif")).use { server ->
                val info = withTimeout(30_000) { entryPoint.engineGateway().inspect(server.gifUrl) }
                assertEquals(MediaKind.GIF, info.kind)
                downloadAndVerify(entryPoint, server.gifUrl, info.title, info.engine, info.kind, info.directUrl, info.extension, 1, "image/gif")
            }
        }
    }

    @Test
    fun downloadsGalleryWithGalleryDl() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalImageServer(asset("test1.png"), asset("test2.png"), asset("test.gif")).use { server ->
                val info = withTimeout(30_000) { entryPoint.engineGateway().inspect(server.galleryUrl) }
                assertEquals(MediaKind.GALLERY, info.kind)
                assertEquals("gallery-dl", info.engine)
                assertEquals(2, info.items.size)
                downloadAndVerify(entryPoint, server.galleryUrl, info.title, info.engine, info.kind, null, null, 2)
            }
        }
    }

    @Test
    fun reportsNoMediaAsFriendlyError() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalImageServer(asset("test1.png"), asset("test2.png"), asset("test.gif")).use { server ->
                val error = runCatching { entryPoint.engineGateway().inspect(server.emptyUrl) }.exceptionOrNull()
                assertTrue(error is MediaException)
                assertEquals(MediaErrorCode.NO_MEDIA, (error as MediaException).code)
                assertTrue(error.message.contains("没有可下载"))
                assertTrue(!error.message.contains("RuntimeError"))
            }
        }
    }

    private suspend fun downloadAndVerify(
        entryPoint: EngineEntryPoint,
        sourceUrl: String,
        title: String,
        engine: String,
        kind: MediaKind,
        directUrl: String?,
        extension: String?,
        expectedOutputs: Int,
        expectedMime: String = "image/png",
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val task = entryPoint.downloadRepository().enqueue(
            DownloadRequest(
                url = sourceUrl,
                formatSelector = if (kind == MediaKind.GALLERY) "gallery" else "direct",
                formatLabel = "Image test",
                title = title,
                engine = engine,
                mediaKind = kind,
                directUrl = directUrl,
                directExtension = extension,
            ),
        )
        DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
        val finished = withTimeout(90_000) {
            entryPoint.downloadRepository().observeTasks()
                .map { tasks -> tasks.firstOrNull { it.id == task.id && it.status in setOf(DownloadStatus.COMPLETED, DownloadStatus.FAILED, DownloadStatus.CANCELLED) } }
                .filterNotNull()
                .first()
        }
        assertEquals(finished.error, DownloadStatus.COMPLETED, finished.status)
        assertEquals(expectedOutputs, finished.outputs.size)
        finished.outputs.forEach { output ->
            val uri = Uri.parse(output.uri)
            assertEquals(expectedMime, context.contentResolver.getType(uri))
            context.contentResolver.delete(uri, null, null)
        }
        entryPoint.downloadRepository().delete(task.id)
    }

    private fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }
}
