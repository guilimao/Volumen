package dev.volumen.android

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.GifFrameExporter
import dev.volumen.converter.AudioAdjustOptions
import dev.volumen.converter.AudioCompressOptions
import dev.volumen.converter.AudioFormat
import dev.volumen.converter.GifOptions
import dev.volumen.converter.ImageCompressOptions
import dev.volumen.converter.ImageFormat
import dev.volumen.converter.MediaConverter
import dev.volumen.converter.VideoCompressOptions
import dev.volumen.converter.VideoFormat
import dev.volumen.converter.VideoTranscodeOptions
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.droidsonroids.gif.GifDrawable

/** Executes the real bundled libffmpeg.so, unlike the argv-only converter unit tests. */
@RunWith(AndroidJUnit4::class)
class ConverterIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val converter = MediaConverter(context)

    @Test
    fun audioCompressAndVolumeFadeAdjustmentProduceM4a() = runBlocking {
        val root = newWorkDir("audio")
        try {
            val wav = File(root, "tone.wav")
            writeToneWav(wav)

            val adjusted = converter.adjustAudio(
                input = wav,
                outputDirectory = File(root, "adjusted"),
                options = AudioAdjustOptions(
                    volume = 0.5f,
                    fadeInMillis = 200,
                    fadeOutMillis = 200,
                    bitrateKbps = 128,
                ),
            )
            assertEquals("tone-adjusted.m4a", adjusted.outputFile.name)
            assertTrue(adjusted.outputFile.length() > 0)
            assertTrue(trackMime(adjusted.outputFile).orEmpty().startsWith("audio/"))

            val compressed = converter.compress(
                input = wav,
                outputDirectory = File(root, "compressed"),
                options = AudioCompressOptions(outputFormat = AudioFormat.M4A, bitrateKbps = 96),
            )
            assertEquals("tone-compressed.m4a", compressed.outputFile.name)
            assertTrue(compressed.outputFile.length() > 0)
            assertTrue(trackMime(compressed.outputFile).orEmpty().startsWith("audio/"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun convertedMpeg4VideoCanBeTranscodedAndUsedForGif() = runBlocking {
        val root = newWorkDir("video")
        try {
            val sample = File(root, "sample.mp4")
            instrumentation.context.assets.open("sample.mp4").use { input ->
                sample.outputStream().use { output -> input.copyTo(output) }
            }
            val compressed = converter.compress(
                input = sample,
                outputDirectory = File(root, "compressed"),
                options = VideoCompressOptions(quality = 75),
            )
            assertTrue(compressed.outputFile.length() > 0)

            // The bundled build previously had only an mpeg4 encoder, no decoder.
            val transcoded = converter.transcode(
                input = compressed.outputFile,
                outputDirectory = File(root, "transcoded"),
                options = VideoTranscodeOptions(outputFormat = VideoFormat.MP4, quality = 80),
            )
            assertTrue(transcoded.outputFile.length() > 0)

            val gif = converter.makeGif(
                input = compressed.outputFile,
                outputDirectory = File(root, "gif"),
                options = GifOptions(durationSeconds = 0.5, maxWidth = 160, maxHeight = 120),
            )
            assertTrue(gif.outputFile.length() > 0)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun animatedGifCanBeReencodedFromTimestampedFrames() = runBlocking {
        val root = newWorkDir("gif")
        try {
            val source = File(root, "test.gif")
            instrumentation.context.assets.open("test.gif").use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            val metadata = converter.probeMetadata(source) ?: error("GIF probe failed")
            val durationMs = ((metadata.durationSeconds ?: 0.4) * 1_000).roundToLong()
            val frames = GifFrameExporter.extract(
                input = source,
                outputDirectory = File(root, "frames"),
                startPositionMs = 0,
                endPositionMs = durationMs,
                fallbackFps = 15,
                cancellation = null,
            )
            val output = converter.makeGif(
                inputs = frames.frames.map { it.file },
                outputDirectory = File(root, "output"),
                options = GifOptions(
                    frameDurationsMillis = frames.frames.map { it.durationMillis },
                    outputFileName = "animated.gif",
                    fallbackFps = frames.averageFps,
                ),
            )
            assertTrue(output.outputFile.length() > 0)
            val decoded = GifDrawable(output.outputFile)
            try {
                assertTrue("Expected animated GIF output", decoded.numberOfFrames > 1)
            } finally {
                decoded.recycle()
            }

            // GIF inputs are now accepted for first-frame image operations.
            val jpeg = converter.compress(
                input = source,
                outputDirectory = File(root, "image"),
                options = ImageCompressOptions(outputFormat = ImageFormat.JPEG),
            )
            assertTrue(jpeg.outputFile.length() > 0)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun newWorkDir(name: String): File =
        File(context.cacheDir, "converter-integration-$name-${System.nanoTime()}").apply { mkdirs() }

    private fun trackMime(file: File): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            if (extractor.trackCount == 0) null else extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME)
        } finally {
            extractor.release()
        }
    }

    private fun writeToneWav(file: File) {
        val sampleRate = 44_100
        val samples = ShortArray(sampleRate) { index ->
            (12_000 * sin(2 * PI * 440 * index / sampleRate)).toInt().toShort()
        }
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcm.putShort(it) }
        val data = pcm.array()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + data.size)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(data.size)
        }.array()
        FileOutputStream(file).use { output ->
            output.write(header)
            output.write(data)
        }
    }
}
