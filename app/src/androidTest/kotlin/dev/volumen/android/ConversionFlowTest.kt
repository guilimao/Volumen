package dev.volumen.android

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.library.ConversionAction
import dev.volumen.android.ui.library.ConversionConfig
import dev.volumen.android.ui.library.ConversionEntryPoint
import dev.volumen.downloader.DownloadService
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversionFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun compressesDownloadedImage() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        val conversionRepository = EntryPointAccessors.fromApplication(context, ConversionEntryPoint::class.java)
            .conversionRepository()
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalImageServer(asset("test1.png"), asset("test2.png"), asset("test.gif")).use { server ->
                val info = withTimeout(30_000) { entryPoint.engineGateway().inspect(server.imageUrl) }
                val task = entryPoint.downloadRepository().enqueue(
                    DownloadRequest(
                        url = server.imageUrl,
                        formatSelector = "direct",
                        formatLabel = "原图",
                        title = info.title,
                        engine = info.engine,
                        mediaKind = info.kind,
                        directUrl = info.directUrl,
                        directExtension = info.extension,
                    ),
                )
                DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                val finished = withTimeout(60_000) {
                    entryPoint.downloadRepository().observeTasks()
                        .map { tasks -> tasks.firstOrNull { it.id == task.id && it.status in setOf(DownloadStatus.COMPLETED, DownloadStatus.FAILED) } }
                        .filterNotNull()
                        .first()
                }
                assertEquals(finished.error, DownloadStatus.COMPLETED, finished.status)
                val convertedId = withTimeout(90_000) {
                    conversionRepository.convert(
                        finished,
                        finished.outputs.single(),
                        ConversionAction.COMPRESS,
                        ConversionConfig(format = "jpg", qualityPreset = 80),
                    )
                }
                val converted = entryPoint.downloadRepository().observeTasks()
                    .map { tasks -> tasks.firstOrNull { it.id == convertedId } }
                    .filterNotNull()
                    .first()
                assertEquals(DownloadStatus.COMPLETED, converted.status)
                assertEquals(1, converted.outputs.size)
                val output = converted.outputs.single()
                assertEquals("image/jpeg", context.contentResolver.getType(Uri.parse(output.uri)))
                val gifId = withTimeout(90_000) {
                    conversionRepository.convert(
                        finished,
                        finished.outputs.single(),
                        ConversionAction.MAKE_GIF,
                        ConversionConfig(
                            format = "gif",
                            gifSeconds = 1.0,
                            gifWidth = 120,
                            gifNativeResolution = false,
                        ),
                    )
                }
                val gif = entryPoint.downloadRepository().observeTasks()
                    .map { tasks -> tasks.firstOrNull { it.id == gifId } }
                    .filterNotNull()
                    .first()
                assertEquals(DownloadStatus.COMPLETED, gif.status)
                val gifOutput = gif.outputs.single()
                assertEquals("image/gif", context.contentResolver.getType(Uri.parse(gifOutput.uri)))
                context.contentResolver.delete(Uri.parse(gifOutput.uri), null, null)
                entryPoint.downloadRepository().delete(gifId)
                val nativeGifId = withTimeout(90_000) {
                    conversionRepository.convert(
                        finished,
                        finished.outputs.single(),
                        ConversionAction.MAKE_GIF,
                        ConversionConfig(format = "gif", gifSeconds = 1.0),
                    )
                }
                val nativeGif = entryPoint.downloadRepository().observeTasks()
                    .map { tasks -> tasks.firstOrNull { it.id == nativeGifId } }
                    .filterNotNull()
                    .first()
                assertEquals(DownloadStatus.COMPLETED, nativeGif.status)
                val nativeGifOutput = nativeGif.outputs.single()
                val expectedSize = bitmapSize(asset("test1.png"))
                val actualSize = bitmapSize(
                    context.contentResolver.openInputStream(Uri.parse(nativeGifOutput.uri))?.use { it.readBytes() }
                        ?: error("无法读取原生 GIF"),
                )
                assertEquals(expectedSize.first, actualSize.first)
                assertEquals(expectedSize.second, actualSize.second)
                context.contentResolver.delete(Uri.parse(nativeGifOutput.uri), null, null)
                entryPoint.downloadRepository().delete(nativeGifId)
                context.contentResolver.delete(Uri.parse(output.uri), null, null)
                context.contentResolver.delete(Uri.parse(finished.outputs.single().uri), null, null)
                entryPoint.downloadRepository().delete(convertedId)
                entryPoint.downloadRepository().delete(task.id)
            }
        }
    }

    private fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

    private fun bitmapSize(bytes: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outWidth to options.outHeight
    }
}
