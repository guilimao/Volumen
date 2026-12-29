@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleCompositionBuilder
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.NleTransform
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NleVideoTransformRuntimeTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanup = mutableListOf<File>()

    @After
    fun tearDown() {
        cleanup.forEach { runCatching { it.delete() } }
    }

    @Test
    fun keyframedVideoTransformMovesAndScalesExportedFrames() = runBlocking {
        val input = copyAsset("sample_av.mp4")
        val uri = Uri.fromFile(input)
        val source = NleMediaSource(
            id = "av",
            name = input.name,
            uri = uri.toString(),
            mime = "video/mp4",
            durationMs = 2_000L,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = false,
        )
        val track = NleTrack("video", NleTrackType.VIDEO, "Video")
        val clip = NleClip(
            id = "clip",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 2_000L,
        ).upsertVideoKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
            .upsertVideoKeyframe(2_000L, NleTransform(0f, 0f, 0.5f, 0.5f))
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = listOf(clip),
            width = 320,
            height = 180,
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to uri),
        )
        val output = exportComposition(composition, "transform-keyframes.mp4")
        val first = frameAt(output, 50_000L)
        val last = frameAt(output, 1_900_000L)
        try {
            // 0s: full-frame red source.
            assertColor(first, 0.75f, 0.75f, red = true)
            // 1.9s: target shrinks toward the top-left; top-left is blue, bottom-right is black.
            assertColor(last, 0.25f, 0.25f, blue = true)
            assertColor(last, 0.75f, 0.75f, black = true)
        } finally {
            first.recycle()
            last.recycle()
        }
    }

    @Test
    fun multiTrackCompositorPositionsOverlayWithAnchors() = runBlocking {
        val input = copyAsset("sample_av.mp4")
        val uri = Uri.fromFile(input)
        val source = NleMediaSource(
            id = "av",
            name = input.name,
            uri = uri.toString(),
            mime = "video/mp4",
            durationMs = 2_000L,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = false,
        )
        val background = NleTrack("background", NleTrackType.VIDEO, "Video 1")
        val overlay = NleTrack("overlay", NleTrackType.VIDEO, "Video 2")
        val project = NleProject(
            sources = listOf(source),
            // Media3 composites the first sequence last (topmost), matching the timeline where
            // the first video row is the top layer.
            tracks = listOf(overlay, background),
            clips = listOf(
                // Blue second placed in the top-left quadrant as an overlay.
                NleClip("top", source.id, overlay.id, 0L, 1_000L, 2_000L)
                    .copy(videoTransform = NleTransform(0f, 0f, 0.5f, 0.5f)),
                // Red first second on the background.
                NleClip("base", source.id, background.id, 0L, 0L, 1_000L),
            ),
            width = 320,
            height = 180,
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to uri),
        )
        val output = exportComposition(composition, "multi-track-transform.mp4")
        val frame = frameAt(output, 500_000L)
        try {
            assertColor(frame, 0.25f, 0.25f, blue = true)
            assertColor(frame, 0.75f, 0.75f, red = true)
        } finally {
            frame.recycle()
        }
    }

    private fun assertColor(
        bitmap: Bitmap,
        normalizedX: Float,
        normalizedY: Float,
        red: Boolean = false,
        blue: Boolean = false,
        black: Boolean = false,
    ) {
        val x = (normalizedX * (bitmap.width - 1)).toInt().coerceIn(0, bitmap.width - 1)
        val y = (normalizedY * (bitmap.height - 1)).toInt().coerceIn(0, bitmap.height - 1)
        val pixel = bitmap.getPixel(x, y)
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        when {
            red -> assertTrue("Expected red at ($x,$y), got ($r,$g,$b)", r > 140 && g < 90 && b < 90)
            blue -> assertTrue("Expected blue at ($x,$y), got ($r,$g,$b)", b > 140 && r < 90 && g < 90)
            black -> assertTrue("Expected black at ($x,$y), got ($r,$g,$b)", r < 40 && g < 40 && b < 40)
        }
    }

    private fun frameAt(file: File, timeUs: Long): Bitmap {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            return requireNotNull(
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST),
            ) { "No frame at $timeUs" }
        } finally {
            retriever.release()
        }
    }

    private suspend fun exportComposition(composition: Composition, name: String): File {
        val output = File.createTempFile("nle-transform-", "-$name", context.cacheDir)
        cleanup += output
        // Transformer must be created and driven on its application looper (the main looper here).
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine<ExportResult> { continuation ->
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType("video/avc")
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            if (continuation.isActive) continuation.resume(result)
                        }

                        override fun onError(
                            composition: Composition,
                            result: ExportResult,
                            exception: ExportException,
                        ) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(exception)
                            }
                        }
                    })
                    .build()
                try {
                    transformer.start(composition, output.absolutePath)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }
        assertTrue("Export produced no file", output.isFile && output.length() > 0)
        return output
    }

    private fun copyAsset(name: String): File {
        val destination = File.createTempFile("nle-transform-src-", ".mp4", context.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        cleanup += destination
        return destination
    }
}
