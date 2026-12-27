package dev.volumen.android

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.download.buildDownloadRequest
import dev.volumen.android.ui.library.LibraryMediaResolver
import dev.volumen.android.ui.library.withLegacyOutput
import dev.volumen.downloader.DownloadService
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.FormatCatalog
import dev.volumen.model.FormatCategory
import dev.volumen.model.MediaFormat
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaItem
import dev.volumen.model.MediaKind
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onEach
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
class DownloadFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun selectedGalleryImagesBecomeIndependentDirectRequests() {
        val info = MediaInfo(
            id = "mixed",
            title = "Mixed gallery",
            webpageUrl = "https://example.com/post",
            kind = MediaKind.VIDEO,
            engine = "yt-dlp + gallery-dl",
            items = listOf(
                MediaItem("1", "https://example.com/1.jpg", "jpg"),
                MediaItem("2", "https://example.com/2.png", "png"),
                MediaItem("3", "https://example.com/3.gif", "gif"),
            ),
            formats = listOf(
                MediaFormat("v1", "mp4", videoCodec = "h264", audioCodec = "aac"),
            ),
        )
        val groups = FormatCatalog.build(info, ffmpegAvailable = true)
        val selected = FormatCatalog.choicesForDownload(
            groups = groups,
            selectedCategory = FormatCategory.IMAGE,
            selectedFormat = null,
            selectedImageIds = setOf("image:2", "image:3"),
        )
        val requests = selected.map { choice -> buildDownloadRequest(info, choice, null, info.webpageUrl) }

        assertEquals(listOf("https://example.com/2.png", "https://example.com/3.gif"), requests.map { it.url })
        assertEquals(listOf("https://example.com/2.png", "https://example.com/3.gif"), requests.map { it.directUrl })
        assertEquals(listOf("direct", "direct"), requests.map { it.formatSelector })
        assertEquals(listOf(MediaKind.IMAGE, MediaKind.GIF), requests.map { it.mediaKind })
        assertEquals(listOf("png", "gif"), requests.map { it.directExtension })
    }

    @Test
    fun downloadsAndPublishesLocalMedia() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)

        ActivityScenario.launch(MainActivity::class.java).use {
            LocalMediaServer(instrumentation.context.assets.open("sample.mp4").use { it.readBytes() }).use { server ->
                val info = withTimeout(30_000) { entryPoint.engineGateway().inspect(server.url) }
                assertTrue(info.title.contains("sample", ignoreCase = true))
                val customFormat = FormatCatalog.build(info, ffmpegAvailable = true)
                    .flatMap { it.choices + it.customChoices }
                    .firstOrNull { it.id.startsWith("format:") }
                val format = customFormat ?: throw AssertionError("No custom format")

                val task = entryPoint.downloadRepository().enqueue(
                    DownloadRequest(
                        url = server.url,
                        formatSelector = format.selector,
                        formatLabel = format.title,
                        title = info.title,
                        mediaKind = format.mediaKind,
                        mergeOutputFormat = format.mergeOutputFormat,
                        extractAudioM4A = format.extractAudioM4A,
                    ),
                )
                DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                val finished = withTimeout(90_000) {
                    entryPoint.downloadRepository().observeTasks()
                        .map { tasks ->
                            tasks.firstOrNull { candidate ->
                                candidate.id == task.id && candidate.status in setOf(
                                    DownloadStatus.COMPLETED,
                                    DownloadStatus.FAILED,
                                    DownloadStatus.CANCELLED,
                                )
                            }
                        }
                        .filterNotNull()
                        .first()
                }
                assertEquals(finished.error, DownloadStatus.COMPLETED, finished.status)
                assertNotNull(finished.outputUri)
                val legacy = finished.copy(
                    outputs = emptyList(),
                    outputName = finished.outputName,
                    outputUri = finished.outputUri,
                ).withLegacyOutput()
                assertEquals(1, legacy.outputs.size)
                val media = LibraryMediaResolver.inspect(context, legacy, legacy.outputs.single())
                assertEquals(MediaKind.VIDEO, media.kind)
                assertTrue(media.exists)
                finished.outputUri?.let { context.contentResolver.delete(android.net.Uri.parse(it), null, null) }
                entryPoint.downloadRepository().delete(task.id)
            }
        }
    }

    @Test
    fun persistsIntermediateDownloadProgress() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        val sample = instrumentation.context.assets.open("sample.mp4").use { it.readBytes() }
        val payload = ByteArray(sample.size * 512) { index -> sample[index % sample.size] }
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalMediaServer(payload, chunkSize = 64 * 1024, chunkDelayMillis = 100).use { server ->
                val task = entryPoint.downloadRepository().enqueue(
                    DownloadRequest(
                        url = server.url,
                        formatSelector = "best",
                        formatLabel = "Progress test",
                        title = "Progress test",
                    ),
                )
                DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                var sawIntermediate = false
                val observed = mutableListOf<String>()
                val finished = withTimeout(30_000) {
                    entryPoint.downloadRepository().observeTasks()
                        .map { tasks -> tasks.firstOrNull { it.id == task.id } }
                        .filterNotNull()
                        .onEach { candidate ->
                            val progress = candidate.progress
                            val fraction = progress.fraction
                            observed += "${candidate.status}:${progress.downloadedBytes}/${progress.totalBytes}"
                            if (candidate.status == DownloadStatus.RUNNING &&
                                progress.downloadedBytes > 0 &&
                                fraction != null && fraction < 1f
                            ) {
                                sawIntermediate = true
                            }
                        }
                        .first { it.status in setOf(DownloadStatus.COMPLETED, DownloadStatus.FAILED, DownloadStatus.CANCELLED) }
                }
                assertTrue("observed=$observed", sawIntermediate)
                finished.outputs.forEach { context.contentResolver.delete(android.net.Uri.parse(it.uri), null, null) }
                entryPoint.downloadRepository().delete(task.id)
            }
        }
    }
}
