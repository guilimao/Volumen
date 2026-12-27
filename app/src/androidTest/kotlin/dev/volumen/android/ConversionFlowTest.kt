package dev.volumen.android

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.library.ConversionAction
import dev.volumen.android.ui.library.ConversionConfig
import dev.volumen.android.ui.library.GifConversionConfig
import dev.volumen.android.ui.library.ConversionEntryPoint
import dev.volumen.converter.AnimationFormat
import dev.volumen.converter.AnimationLoopMode
import dev.volumen.downloader.DownloadService
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadStatus
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.droidsonroids.gif.GifDrawable
import java.io.File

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

                val formatOutputs = mutableListOf<Pair<String, dev.volumen.model.DownloadOutput>>()
                listOf(
                    AnimationFormat.APNG to "image/png",
                    AnimationFormat.WEBP to "image/webp",
                    AnimationFormat.MP4 to "video/mp4",
                ).forEach { (format, mimeType) ->
                    val config = GifConversionConfig(
                        format = format,
                        fullRange = false,
                        durationSeconds = 1.0,
                        nativeResolution = false,
                        maxSize = 120,
                        loopMode = AnimationLoopMode.ONCE,
                    ).applyTo(ConversionConfig(format = format.extension))
                    val convertedId = withTimeout(90_000) {
                        conversionRepository.convert(
                            finished,
                            finished.outputs.single(),
                            ConversionAction.MAKE_GIF,
                            config,
                        )
                    }
                    val converted = entryPoint.downloadRepository().observeTasks()
                        .map { tasks -> tasks.firstOrNull { it.id == convertedId } }
                        .filterNotNull()
                        .first()
                    assertEquals(DownloadStatus.COMPLETED, converted.status)
                    val convertedOutput = converted.outputs.single()
                    assertEquals(mimeType, context.contentResolver.getType(Uri.parse(convertedOutput.uri)))
                    formatOutputs += convertedId to convertedOutput
                }

                val sequenceInputs = listOf(finished.outputs.single(), output)
                val sequenceConfig = GifConversionConfig(
                    nativeResolution = false,
                    maxSize = 120,
                    nativeFrameRate = false,
                    fps = 5.0,
                    frameDurationMillis = 200,
                ).applyTo(ConversionConfig(format = "gif"))
                val sequenceId = withTimeout(90_000) {
                    conversionRepository.convert(
                        finished.copy(outputs = sequenceInputs),
                        sequenceInputs,
                        ConversionAction.MAKE_GIF,
                        sequenceConfig,
                    )
                }
                val sequence = entryPoint.downloadRepository().observeTasks()
                    .map { tasks -> tasks.firstOrNull { it.id == sequenceId } }
                    .filterNotNull()
                    .first()
                assertEquals(DownloadStatus.COMPLETED, sequence.status)
                assertEquals(1, sequence.outputs.size)
                assertEquals("image/gif", context.contentResolver.getType(Uri.parse(sequence.outputs.single().uri)))
                context.contentResolver.delete(Uri.parse(sequence.outputs.single().uri), null, null)
                entryPoint.downloadRepository().delete(sequenceId)
                val apngOutput = formatOutputs.first().second
                val apngInputFile = File(context.cacheDir, "apng-input.png")
                context.contentResolver.openInputStream(Uri.parse(apngOutput.uri))?.use { input ->
                    apngInputFile.outputStream().use { output -> input.copyTo(output) }
                } ?: error("无法读取 APNG")
                val apngInput = DownloadOutput(apngInputFile.name, Uri.fromFile(apngInputFile).toString())
                val apngInputTask = finished.copy(
                    outputs = listOf(apngInput),
                    outputName = apngInput.name,
                    outputUri = apngInput.uri,
                )
                val apngToGifId = withTimeout(90_000) {
                    conversionRepository.convert(
                        apngInputTask,
                        apngInput,
                        ConversionAction.MAKE_GIF,
                        GifConversionConfig(nativeResolution = false, maxSize = 120)
                            .applyTo(ConversionConfig(format = "gif")),
                    )
                }
                val apngToGif = entryPoint.downloadRepository().observeTasks()
                    .map { tasks -> tasks.firstOrNull { it.id == apngToGifId } }
                    .filterNotNull()
                    .first()
                assertEquals(DownloadStatus.COMPLETED, apngToGif.status)
                val apngToGifBytes = context.contentResolver.openInputStream(Uri.parse(apngToGif.outputs.single().uri))
                    ?.use { it.readBytes() } ?: error("无法读取转换后的 GIF")
                val gifDrawable = GifDrawable(apngToGifBytes)
                try {
                    assertTrue("APNG input should preserve animation frames", gifDrawable.numberOfFrames > 1)
                } finally {
                    gifDrawable.recycle()
                }
                context.contentResolver.delete(Uri.parse(apngToGif.outputs.single().uri), null, null)
                entryPoint.downloadRepository().delete(apngToGifId)
                apngInputFile.delete()

                val mp4SequenceInputs = listOf(finished.outputs.single(), output)
                val mp4SequenceConfig = GifConversionConfig(
                    format = AnimationFormat.MP4,
                    nativeResolution = false,
                    maxSize = 120,
                    nativeFrameRate = false,
                    fps = 5.0,
                    frameDurationMillis = 200,
                    loopMode = AnimationLoopMode.CUSTOM,
                    loopCount = 2,
                ).applyTo(ConversionConfig(format = "mp4"))
                val mp4SequenceId = withTimeout(90_000) {
                    conversionRepository.convert(
                        finished.copy(outputs = mp4SequenceInputs),
                        mp4SequenceInputs,
                        ConversionAction.MAKE_GIF,
                        mp4SequenceConfig,
                    )
                }
                val mp4Sequence = entryPoint.downloadRepository().observeTasks()
                    .map { tasks -> tasks.firstOrNull { it.id == mp4SequenceId } }
                    .filterNotNull()
                    .first()
                assertEquals(DownloadStatus.COMPLETED, mp4Sequence.status)
                val mp4SequenceOutput = mp4Sequence.outputs.single()
                assertEquals("video/mp4", context.contentResolver.getType(Uri.parse(mp4SequenceOutput.uri)))
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, Uri.parse(mp4SequenceOutput.uri))
                    assertTrue("MP4 sequence should repeat the selected segment", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { it >= 600 } == true)
                } finally {
                    retriever.release()
                }
                context.contentResolver.delete(Uri.parse(mp4SequenceOutput.uri), null, null)
                entryPoint.downloadRepository().delete(mp4SequenceId)
                formatOutputs.forEach { (convertedId, convertedOutput) ->
                    context.contentResolver.delete(Uri.parse(convertedOutput.uri), null, null)
                    entryPoint.downloadRepository().delete(convertedId)
                }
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
