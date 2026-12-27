package dev.volumen.android

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.library.ConversionAction
import dev.volumen.android.ui.library.ConversionConfig
import dev.volumen.android.ui.library.GifConversionConfig
import dev.volumen.android.ui.library.MediaConversionEntryPoint
import dev.volumen.converter.AnimationFormat
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.droidsonroids.gif.GifDrawable

/** App-level GIF -> GIF conversion must preserve animation frames, not emit a first-frame still. */
@RunWith(AndroidJUnit4::class)
class GifConversionPreservationTest {
    @Test
    fun makeGifOnAnimatedGifKeepsMultipleFrames() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val source = File(context.cacheDir, "gif-preserve-${System.nanoTime()}.gif")
        instrumentation.context.assets.open("test.gif").use { input ->
            source.outputStream().use { output -> input.copyTo(output) }
        }
        val uri = Uri.fromFile(source).toString()
        val output = DownloadOutput(source.name, uri)
        val task = DownloadTask(
            id = "gif-source-${System.nanoTime()}",
            request = DownloadRequest(
                url = uri,
                formatSelector = "direct",
                formatLabel = "GIF",
                title = "GIF",
                engine = "FFmpeg",
                mediaKind = MediaKind.GIF,
            ),
            status = DownloadStatus.COMPLETED,
            progress = DownloadProgress("gif-source"),
            outputName = output.name,
            outputUri = uri,
            outputs = listOf(output),
            createdAtEpochMs = System.currentTimeMillis(),
            completedAtEpochMs = System.currentTimeMillis(),
        )
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaConversionEntryPoint::class.java)
        val createdId = entryPoint.mediaConversionRepository().convert(
            task = task,
            output = output,
            action = ConversionAction.MAKE_GIF,
            config = ConversionConfig(format = "gif").copy(
                gifConfig = GifConversionConfig(format = AnimationFormat.GIF, fullRange = true),
            ),
        )
        try {
            val created = requireNotNull(entryPoint.downloadRepository().getTask(createdId))
            val outputUri = Uri.parse(created.outputs.single().uri)
            val converted = File(context.cacheDir, "gif-preserve-out-${System.nanoTime()}.gif")
            try {
                context.contentResolver.openInputStream(outputUri)?.use { input ->
                    converted.outputStream().use { outputStream -> input.copyTo(outputStream) }
                } ?: error("Missing converted GIF")
                val drawable = GifDrawable(converted)
                try {
                    assertTrue("Expected multiple GIF frames", drawable.numberOfFrames > 1)
                } finally {
                    drawable.recycle()
                }
            } finally {
                converted.delete()
                runCatching { context.contentResolver.delete(outputUri, null, null) }
            }
            entryPoint.downloadRepository().delete(createdId)
        } finally {
            source.delete()
        }
    }
}
