package dev.volumen.android

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.NleAllIntraStrategy
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleReverseException
import dev.volumen.android.ui.library.NleReverseRenderer
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.nlePitchAudioProcessor
import dev.volumen.android.ui.library.nleReversedTimeline
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Device tests for the reverse video pipeline, cache and audio processors.
 *
 * The fixture `sample_av.mp4` is a 2 second 320x180 30 fps H.264 video (first second solid red,
 * second second solid blue) with a 44.1 kHz stereo AAC 440 Hz tone. Reversing the whole file must
 * start on blue and end on red; reversing 500..1500 ms must start blue and end red with a 1 second
 * duration.
 */
@RunWith(AndroidJUnit4::class)
class NleReverseRendererTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var context: Context
    private lateinit var renderer: NleReverseRenderer
    private lateinit var sourceFile: File
    private lateinit var sourceUri: String

    @Before
    fun setUp() {
        context = instrumentation.targetContext
        renderer = NleReverseRenderer(context)
        renderer.clearCache()
        sourceFile = copyAsset("sample_av.mp4")
        sourceUri = Uri.fromFile(sourceFile).toString()
    }

    @After
    fun tearDown() {
        renderer.clearCache()
        runCatching { sourceFile.delete() }
    }

    @Test
    fun fullRangeReversesVideoAndIsCached() = runBlocking {
        val progress = mutableListOf<Float>()
        val reversed = renderer.reversedVideo(sourceUri, 0L, 2_000L) { progress += it }

        assertTrue("Reversed file must exist", reversed.isFile)
        assertTrue("Reversed file must not be empty", reversed.length() > 0L)
        assertTrue("Progress must be reported", progress.isNotEmpty())
        assertTrue("Progress must stay within 0..1", progress.all { it in 0f..1f })
        assertEquals(1f, progress.last(), 0f)

        val track = inspectVideo(reversed)
        assertNotNull("Output must contain a video track", track)
        assertFalse("Reversed file must be video-only", track!!.hasAudio)
        assertEquals(320, track.width)
        assertEquals(180, track.height)
        assertTrue("Every reversed sample must be a sync frame", track.allSync)
        assertEquals("Full range keeps all 60 frames", 60, track.sampleCount)
        assertTrue(
            "Duration should be ~2s but was ${track.durationUs}us",
            abs(track.durationUs - 2_000_000L) <= 50_000L,
        )

        // Original: first second red, second second blue. Reversed: blue first, red last.
        assertFrameColor(reversed, timeUs = 0L, expected = ExpectedColor.BLUE)
        assertFrameColor(reversed, timeUs = track.durationUs - 1_000L, expected = ExpectedColor.RED)

        // Second call must be served from the cache without rewriting the file.
        val modifiedAt = reversed.lastModified()
        val length = reversed.length()
        val cached = renderer.reversedVideo(sourceUri, 0L, 2_000L)
        assertEquals(reversed.canonicalPath, cached.canonicalPath)
        assertEquals("Cache hit must not rewrite the file", modifiedAt, cached.lastModified())
        assertEquals(length, cached.length())

        renderer.clearCache()
        assertFalse("clearCache must delete cached files", reversed.exists())
    }

    @Test
    fun partialRangeReversesOnlyThatRange() = runBlocking {
        val reversed = renderer.reversedVideo(sourceUri, 500L, 1_500L)

        val track = inspectVideo(reversed)
        assertNotNull(track)
        assertTrue("Every reversed sample must be a sync frame", track!!.allSync)
        assertTrue(
            "Partial range duration should be ~1s but was ${track.durationUs}us",
            abs(track.durationUs - 1_000_000L) <= 50_000L,
        )
        // Source frames at 500..1466.7ms => 30 frames; the last frame ends at 1500ms.
        assertTrue(
            "Partial range should contain ~30 frames but had ${track.sampleCount}",
            track.sampleCount in 29..31,
        )
        // [500,1500) covers red (500..1000) then blue (1000..1500); reversed is blue then red.
        assertFrameColor(reversed, timeUs = 0L, expected = ExpectedColor.BLUE)
        assertFrameColor(
            reversed,
            timeUs = track.durationUs - 1_000L,
            expected = ExpectedColor.RED,
        )
    }

    @Test
    fun mediaCodecFallbackProducesReversedAllIntraVideo() = runBlocking {
        val reversed = renderer.reversedVideoWithStrategy(
            sourceUri = sourceUri,
            startMs = 0L,
            endMs = 2_000L,
            strategy = NleAllIntraStrategy.MEDIACODEC,
        )

        val track = inspectVideo(reversed)
        assertNotNull(track)
        assertTrue("Fallback output must be all-intra", track!!.allSync)
        assertEquals(60, track.sampleCount)
        assertTrue(
            "Fallback duration should be ~2s but was ${track.durationUs}us",
            abs(track.durationUs - 2_000_000L) <= 50_000L,
        )
        assertFrameColor(reversed, timeUs = 0L, expected = ExpectedColor.BLUE)
        assertFrameColor(
            reversed,
            timeUs = track.durationUs - 1_000L,
            expected = ExpectedColor.RED,
        )
    }

    @Test
    fun media3TransformerPassProducesAllIntraOutput() = runBlocking {
        val reversed = renderer.reversedVideoWithStrategy(
            sourceUri = sourceUri,
            startMs = 0L,
            endMs = 2_000L,
            strategy = NleAllIntraStrategy.TRANSFORMER,
        )

        val track = inspectVideo(reversed)
        assertNotNull(track)
        assertTrue("Media3 output must be all-intra", track!!.allSync)
        assertEquals(60, track.sampleCount)
        assertFrameColor(reversed, timeUs = 0L, expected = ExpectedColor.BLUE)
        assertFrameColor(
            reversed,
            timeUs = track.durationUs - 1_000L,
            expected = ExpectedColor.RED,
        )
    }

    @Test
    fun prepareReversedVideosMapsReversedVideoAndAudioClips() = runBlocking {
        val wav = File(context.cacheDir, "nle-prepare-two-tone.wav")
        runCatching { wav.delete() }
        try {
            writeToneWav(wav, firstHz = 440.0, secondHz = 880.0)
            val wavUri = Uri.fromFile(wav).toString()
            val videoSource = NleMediaSource(
                id = "video",
                name = "sample_av.mp4",
                uri = sourceUri,
                mime = "video/mp4",
                durationMs = 2_000L,
                width = 320,
                height = 180,
                hasVideo = true,
                hasAudio = true,
                channelCount = 2,
            )
            val audioSource = NleMediaSource(
                id = "audio",
                name = "nle-prepare-two-tone.wav",
                uri = wavUri,
                mime = "audio/wav",
                durationMs = 2_000L,
                hasVideo = false,
                hasAudio = true,
                channelCount = 1,
            )
            val videoTrack = NleTrack("track-video", NleTrackType.VIDEO, "Video")
            val audioTrack = NleTrack("track-audio", NleTrackType.AUDIO, "Audio")
            val project = NleProject(
                sources = listOf(videoSource, audioSource),
                tracks = listOf(videoTrack, audioTrack),
                clips = listOf(
                    NleClip(
                        id = "reversed-video",
                        sourceId = videoSource.id,
                        trackId = videoTrack.id,
                        timelineStartMs = 0L,
                        sourceStartMs = 0L,
                        sourceEndMs = 2_000L,
                        videoEnabled = true,
                        audioEnabled = false,
                        reversed = true,
                    ),
                    NleClip(
                        id = "forward-video",
                        sourceId = videoSource.id,
                        trackId = videoTrack.id,
                        timelineStartMs = 2_000L,
                        sourceStartMs = 0L,
                        sourceEndMs = 1_000L,
                        videoEnabled = true,
                        audioEnabled = false,
                        reversed = false,
                    ),
                    NleClip(
                        id = "reversed-audio",
                        sourceId = audioSource.id,
                        trackId = audioTrack.id,
                        timelineStartMs = 0L,
                        sourceStartMs = 0L,
                        sourceEndMs = 2_000L,
                        videoEnabled = false,
                        audioEnabled = true,
                        reversed = true,
                    ),
                ),
                width = 320,
                height = 180,
            )
            val progress = mutableListOf<Float>()

            val result = renderer.prepareReversedVideos(project) { progress += it }

            assertEquals(setOf("reversed-video", "reversed-audio"), result.keys)
            assertEquals(1f, progress.last(), 0f)

            val reversedVideoUri = Uri.parse(result.getValue("reversed-video"))
            assertEquals("file", reversedVideoUri.scheme)
            val reversedVideoFile = File(requireNotNull(reversedVideoUri.path))
            assertTrue("Mapped video file must exist", reversedVideoFile.isFile)
            assertFrameColor(reversedVideoFile, timeUs = 0L, expected = ExpectedColor.BLUE)
            val videoTrackInfo = inspectVideo(reversedVideoFile)
            assertNotNull(videoTrackInfo)
            assertTrue(abs(videoTrackInfo!!.durationUs - 2_000_000L) <= 50_000L)

            val reversedAudioUri = Uri.parse(result.getValue("reversed-audio"))
            assertEquals("file", reversedAudioUri.scheme)
            val reversedAudioFile = File(requireNotNull(reversedAudioUri.path))
            assertTrue("Mapped audio file must exist", reversedAudioFile.isFile)
            val audioTrackInfo = inspectAudio(reversedAudioFile)
            assertNotNull(audioTrackInfo)
            assertFalse(audioTrackInfo!!.hasVideo)
            assertEquals(1, audioTrackInfo.channelCount)
            val samples = decodeAudioToPcm16(reversedAudioFile)
            val firstHalf = measureFrequencyHz(
                samples.copyOfRange((0.15 * SAMPLE_RATE).toInt(), (0.85 * SAMPLE_RATE).toInt()),
                SAMPLE_RATE,
            )
            assertEquals("Reversed audio first half should be 880 Hz", 880.0, firstHalf, 880.0 * 0.06)
        } finally {
            runCatching { wav.delete() }
        }
    }

    @Test
    fun missingSourceAndInvalidRangesFailCleanly() = runBlocking {
        val missing = Uri.fromFile(File(context.cacheDir, "does-not-exist.mp4")).toString()
        assertThrows(NleReverseException::class.java) {
            runBlocking { renderer.reversedVideo(missing, 0L, 1_000L) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { renderer.reversedVideo(sourceUri, 500L, 500L) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { renderer.reversedVideo("   ", 0L, 1_000L) }
        }
        assertThrows(NleReverseException::class.java) {
            runBlocking { renderer.reversedAudio(missing, 0L, 1_000L) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { renderer.reversedAudio(sourceUri, 500L, 500L) }
        }
        // A range beyond the end is clamped to the source duration instead of failing.
        val clamped = renderer.reversedVideo(sourceUri, 1_500L, 5_000L)
        val track = inspectVideo(clamped)
        assertNotNull(track)
        assertTrue(
            "Clamped range duration should be ~500ms but was ${track!!.durationUs}us",
            abs(track.durationUs - 500_000L) <= 50_000L,
        )
    }

    @Test
    fun reversedTimelinePreservesFrameDurations() {
        // Constant frame rate: 30 fps, 5 frames, 166666us track duration.
        val cfr = nleReversedTimeline(
            sampleTimesUs = longArrayOf(0L, 33_333L, 66_666L, 100_000L, 133_333L),
            trackDurationUs = 166_666L,
            frameRate = 30f,
        )
        assertArrayEquals(
            longArrayOf(0L, 33_333L, 66_666L, 100_000L, 133_333L),
            cfr.timestampsUs,
        )
        assertEquals(166_666L, cfr.totalDurationUs)

        // Variable frame rate: durations 100, 200, 100, 100 ms (total 500 ms).
        val vfr = nleReversedTimeline(
            sampleTimesUs = longArrayOf(0L, 100_000L, 300_000L, 400_000L),
            trackDurationUs = 500_000L,
            frameRate = 0f,
        )
        assertArrayEquals(
            longArrayOf(0L, 100_000L, 200_000L, 400_000L),
            vfr.timestampsUs,
        )
        assertEquals(500_000L, vfr.totalDurationUs)

        // Single frame keeps the track duration.
        val single = nleReversedTimeline(
            sampleTimesUs = longArrayOf(0L),
            trackDurationUs = 33_333L,
            frameRate = 30f,
        )
        assertArrayEquals(longArrayOf(0L), single.timestampsUs)
        assertEquals(33_333L, single.totalDurationUs)

        // Missing track duration falls back to the last sample delta.
        val inferred = nleReversedTimeline(
            sampleTimesUs = longArrayOf(0L, 33_333L, 66_666L),
            trackDurationUs = 0L,
            frameRate = 30f,
        )
        assertArrayEquals(longArrayOf(0L, 33_333L, 66_666L), inferred.timestampsUs)
        assertEquals(99_999L, inferred.totalDurationUs)

        // Non-increasing timestamps are spaced uniformly at the frame rate.
        val uniform = nleReversedTimeline(
            sampleTimesUs = longArrayOf(0L, 0L, 33_333L),
            trackDurationUs = 100_000L,
            frameRate = 30f,
        )
        assertArrayEquals(longArrayOf(0L, 33_333L, 66_666L), uniform.timestampsUs)
        assertEquals(99_999L, uniform.totalDurationUs)
    }

    @Test
    fun pitchProcessorDoublesFrequencyInTransformerExport() = runBlocking {
        val output = File(context.cacheDir, "nle-pitch-export.mp4")
        runCatching { output.delete() }
        try {
            withTimeout(30_000L) {
                exportAudio(
                    sourceFile = sourceFile,
                    startMs = 0L,
                    endMs = 2_000L,
                    audioProcessors = listOf(requireNotNull(nlePitchAudioProcessor(2f))),
                    output = output,
                )
            }
            val samples = decodeAudioToPcm16(output)
            // The fixture is a constant 440 Hz tone; pitch 2.0 should output ~880 Hz.
            val measured = measureFrequencyHz(samples, SAMPLE_RATE)
            assertEquals("Pitch 2.0 should turn 440 Hz into 880 Hz", 880.0, measured, 880.0 * 0.06)
        } finally {
            runCatching { output.delete() }
        }
    }

    @Test
    fun pitchProcessorExtremesShiftFrequencyInTransformerExport() = runBlocking {
        // The widened 0.25×–4× range must survive a real Transformer export at both ends.
        for ((pitch, expectedHz) in listOf(4f to 1760.0, 0.25f to 110.0)) {
            val output = File(context.cacheDir, "nle-pitch-extreme-$pitch.mp4")
            runCatching { output.delete() }
            try {
                withTimeout(30_000L) {
                    exportAudio(
                        sourceFile = sourceFile,
                        startMs = 0L,
                        endMs = 2_000L,
                        audioProcessors = listOf(requireNotNull(nlePitchAudioProcessor(pitch))),
                        output = output,
                    )
                }
                val samples = decodeAudioToPcm16(output)
                // Measure the steady middle section so Sonic's start-up transient and AAC edge
                // padding do not add extra zero crossings at the low extreme.
                val steady = samples.copyOfRange(
                    (0.30 * SAMPLE_RATE).toInt(),
                    (1.70 * SAMPLE_RATE).toInt(),
                )
                val measured = measureFrequencyHz(steady, SAMPLE_RATE)
                assertEquals(
                    "Pitch $pitch should turn 440 Hz into $expectedHz Hz",
                    expectedHz,
                    measured,
                    expectedHz * 0.06,
                )
            } finally {
                runCatching { output.delete() }
            }
        }
    }

    @Test
    fun reversedAudioReversesTwoToneWavAndIsCached() = runBlocking {
        val wav = File(context.cacheDir, "nle-two-tone.wav")
        runCatching { wav.delete() }
        try {
            // First second 440 Hz, second second 880 Hz; reversal must put 880 Hz first.
            writeToneWav(wav, firstHz = 440.0, secondHz = 880.0)
            val wavUri = Uri.fromFile(wav).toString()
            val progress = mutableListOf<Float>()

            val reversed = renderer.reversedAudio(wavUri, 0L, 2_000L) { progress += it }

            assertTrue("Reversed audio must exist", reversed.isFile)
            assertTrue("Reversed audio must not be empty", reversed.length() > 0L)
            assertTrue("Progress must be reported", progress.isNotEmpty())
            assertTrue("Progress must stay within 0..1", progress.all { it in 0f..1f })
            assertEquals(1f, progress.last(), 0f)

            val track = inspectAudio(reversed)
            assertNotNull("Output must contain an audio track", track)
            assertFalse("Reversed audio must not contain video", track!!.hasVideo)
            assertEquals(44_100, track.sampleRate)
            assertEquals(1, track.channelCount)
            assertTrue(
                "Duration should be ~2s but was ${track.durationUs}us",
                abs(track.durationUs - 2_000_000L) <= 150_000L,
            )

            val samples = decodeAudioToPcm16(reversed)
            val firstHalf = measureFrequencyHz(
                samples.copyOfRange((0.15 * SAMPLE_RATE).toInt(), (0.85 * SAMPLE_RATE).toInt()),
                SAMPLE_RATE,
            )
            val secondHalf = measureFrequencyHz(
                samples.copyOfRange((1.15 * SAMPLE_RATE).toInt(), (1.85 * SAMPLE_RATE).toInt()),
                SAMPLE_RATE,
            )
            assertEquals("Reversed first half should be 880 Hz", 880.0, firstHalf, 880.0 * 0.06)
            assertEquals("Reversed second half should be 440 Hz", 440.0, secondHalf, 440.0 * 0.06)

            // Second call must be served from the cache without rewriting the file.
            val modifiedAt = reversed.lastModified()
            val cached = renderer.reversedAudio(wavUri, 0L, 2_000L)
            assertEquals(reversed.canonicalPath, cached.canonicalPath)
            assertEquals("Cache hit must not rewrite the file", modifiedAt, cached.lastModified())
        } finally {
            runCatching { wav.delete() }
        }
    }

    @Test
    fun reversedAudioPreservesMp4LayoutAndRange() = runBlocking {
        val full = renderer.reversedAudio(sourceUri, 0L, 2_000L)
        val fullTrack = inspectAudio(full)
        assertNotNull("Output must contain an audio track", fullTrack)
        assertFalse("Reversed audio must not contain video", fullTrack!!.hasVideo)
        assertEquals(44_100, fullTrack.sampleRate)
        assertEquals(2, fullTrack.channelCount)
        assertTrue(
            "Full range duration should be ~2s but was ${fullTrack.durationUs}us",
            abs(fullTrack.durationUs - 2_000_000L) <= 150_000L,
        )
        val fullSamples = decodeAudioToPcm16(full)
        assertEquals(
            "Source audio is a constant 440 Hz tone",
            440.0,
            measureFrequencyHz(fullSamples, SAMPLE_RATE),
            440.0 * 0.06,
        )

        val partial = renderer.reversedAudio(sourceUri, 500L, 1_500L)
        val partialTrack = inspectAudio(partial)
        assertNotNull("Partial output must contain an audio track", partialTrack)
        assertFalse(partialTrack!!.hasVideo)
        assertEquals(44_100, partialTrack.sampleRate)
        assertEquals(2, partialTrack.channelCount)
        assertTrue(
            "Partial range duration should be ~1s but was ${partialTrack.durationUs}us",
            abs(partialTrack.durationUs - 1_000_000L) <= 150_000L,
        )
        val partialSamples = decodeAudioToPcm16(partial)
        assertEquals(
            "Partial source is still the constant 440 Hz tone",
            440.0,
            measureFrequencyHz(partialSamples, SAMPLE_RATE),
            440.0 * 0.06,
        )
    }

    @Test
    fun reversedAudioClipsTwoToneWavRange() = runBlocking {
        val wav = File(context.cacheDir, "nle-two-tone-range.wav")
        runCatching { wav.delete() }
        try {
            writeToneWav(wav, firstHz = 440.0, secondHz = 880.0)
            // [500,1500) covers 440 Hz for 0.5s then 880 Hz for 0.5s; reversed is 880 then 440.
            val reversed = renderer.reversedAudio(Uri.fromFile(wav).toString(), 500L, 1_500L)
            val track = inspectAudio(reversed)
            assertNotNull(track)
            assertTrue(
                "Range duration should be ~1s but was ${track!!.durationUs}us",
                abs(track.durationUs - 1_000_000L) <= 150_000L,
            )
            val samples = decodeAudioToPcm16(reversed)
            val firstHalf = measureFrequencyHz(
                samples.copyOfRange((0.10 * SAMPLE_RATE).toInt(), (0.40 * SAMPLE_RATE).toInt()),
                SAMPLE_RATE,
            )
            val secondHalf = measureFrequencyHz(
                samples.copyOfRange((0.60 * SAMPLE_RATE).toInt(), (0.90 * SAMPLE_RATE).toInt()),
                SAMPLE_RATE,
            )
            assertEquals("Reversed range first half should be 880 Hz", 880.0, firstHalf, 880.0 * 0.06)
            assertEquals("Reversed range second half should be 440 Hz", 440.0, secondHalf, 440.0 * 0.06)
        } finally {
            runCatching { wav.delete() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private fun copyAsset(name: String): File {
        val directory = File(context.cacheDir, "nle-reverse-test").apply { mkdirs() }
        val destination = File(directory, name)
        instrumentation.context.assets.open(name).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    private data class VideoTrackSummary(
        val mime: String,
        val width: Int,
        val height: Int,
        val durationUs: Long,
        val sampleCount: Int,
        val allSync: Boolean,
        val hasAudio: Boolean,
    )

    private fun inspectVideo(file: File): VideoTrackSummary? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var videoTrack = -1
            var hasAudio = false
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = index
                if (mime.startsWith("audio/")) hasAudio = true
            }
            if (videoTrack < 0) return null
            val format = extractor.getTrackFormat(videoTrack)
            extractor.selectTrack(videoTrack)
            var sampleCount = 0
            var allSync = true
            while (true) {
                if (extractor.sampleTrackIndex < 0) break
                sampleCount++
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) allSync = false
                if (!extractor.advance()) break
            }
            return VideoTrackSummary(
                mime = format.getString(MediaFormat.KEY_MIME).orEmpty(),
                width = format.getInteger(MediaFormat.KEY_WIDTH),
                height = format.getInteger(MediaFormat.KEY_HEIGHT),
                durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                },
                sampleCount = sampleCount,
                allSync = allSync,
                hasAudio = hasAudio,
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    private data class AudioTrackSummary(
        val sampleRate: Int,
        val channelCount: Int,
        val durationUs: Long,
        val hasVideo: Boolean,
    )

    private fun inspectAudio(file: File): AudioTrackSummary? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var audioTrack = -1
            var hasVideo = false
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = index
                if (mime.startsWith("video/")) hasVideo = true
            }
            if (audioTrack < 0) return null
            val format = extractor.getTrackFormat(audioTrack)
            extractor.selectTrack(audioTrack)
            assertTrue(
                "Audio output must contain at least one sample",
                extractor.sampleTrackIndex >= 0,
            )
            return AudioTrackSummary(
                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                },
                hasVideo = hasVideo,
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    private enum class ExpectedColor { RED, BLUE }

    private fun assertFrameColor(file: File, timeUs: Long, expected: ExpectedColor) {
        val bitmap = frameAt(file, timeUs)
            ?: throw AssertionError("Could not decode a frame at ${timeUs}us from ${file.name}")
        val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        val red = (pixel shr 16) and 0xFF
        val green = (pixel shr 8) and 0xFF
        val blue = pixel and 0xFF
        val actual = "rgb($red,$green,$blue) at ${timeUs}us"
        when (expected) {
            ExpectedColor.RED -> assertTrue(
                "Expected a red frame but got $actual",
                red >= 140 && green <= 100 && blue <= 100,
            )
            ExpectedColor.BLUE -> assertTrue(
                "Expected a blue frame but got $actual",
                blue >= 140 && red <= 100 && green <= 100,
            )
        }
    }

    private fun frameAt(file: File, timeUs: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun exportAudio(
        sourceFile: File,
        startMs: Long,
        endMs: Long,
        audioProcessors: List<AudioProcessor>,
        output: File,
    ) {
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(sourceFile))
            .setClippingConfiguration(clipping)
            .build()
        val editedItem = EditedMediaItem.Builder(mediaItem)
            .setDurationUs((endMs - startMs) * 1_000L)
            .setRemoveVideo(true)
            .setRemoveAudio(false)
            .setEffects(Effects(audioProcessors, emptyList()))
            .build()
        val sequence = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            .addItem(editedItem)
            .build()
        val composition = Composition.Builder(sequence).build()
        exportWithTransformer(composition, output)
    }

    private suspend fun exportWithTransformer(composition: Composition, output: File) {
        // Transformer must be created and driven on its looper; use the main looper like the app.
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine<ExportResult> { continuation ->
                val transformer = Transformer.Builder(context)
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
                continuation.invokeOnCancellation {
                    Handler(Looper.getMainLooper()).post {
                        runCatching { transformer.cancel() }
                    }
                }
                try {
                    transformer.start(composition, output.absolutePath)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }
    }

    private fun decodeAudioToPcm16(file: File): ShortArray {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var audioTrack = -1
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = index
                    break
                }
            }
            assertTrue("Export must contain an audio track", audioTrack >= 0)
            val format = extractor.getTrackFormat(audioTrack)
            extractor.selectTrack(audioTrack)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            val output = ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                C.ENCODING_PCM_16BIT
            }
            var inputDone = false
            var outputDone = false
            var iterations = 0
            while (!outputDone) {
                check(iterations++ < 200_000) { "Audio decode made no progress" }
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inIndex)
                            ?: throw AssertionError("Decoder returned no input buffer")
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inIndex,
                                0,
                                sampleSize,
                                extractor.sampleTime,
                                0,
                            )
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = codec.outputFormat
                    channelCount = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        .coerceAtLeast(1)
                    if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                } else if (outIndex >= 0) {
                    val outBuffer = codec.getOutputBuffer(outIndex)
                    if (outBuffer != null && bufferInfo.size > 0) {
                        outBuffer.position(bufferInfo.offset)
                        outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val bytes = ByteArray(bufferInfo.size)
                        outBuffer.get(bytes)
                        output.write(bytes)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                }
            }
            val raw = output.toByteArray()
            // Keep only the left channel: the tests measure the tone's zero-crossing rate, which
            // must be evaluated on one channel at the real sample rate.
            return if (pcmEncoding == C.ENCODING_PCM_FLOAT) {
                val floats = ByteBuffer.wrap(raw).order(ByteOrder.nativeOrder()).asFloatBuffer()
                val frames = floats.remaining() / channelCount
                ShortArray(frames) { frame ->
                    (floats.get(frame * channelCount) * Short.MAX_VALUE).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            } else {
                val shorts = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val frames = shorts.remaining() / channelCount
                ShortArray(frames) { frame -> shorts.get(frame * channelCount) }
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun measureFrequencyHz(samples: ShortArray, sampleRate: Int): Double {
        var crossings = 0
        var firstCrossing = -1
        var lastCrossing = -1
        for (index in 1 until samples.size) {
            val previous = samples[index - 1].toInt()
            val current = samples[index].toInt()
            if ((previous < 0) != (current < 0)) {
                crossings++
                if (firstCrossing < 0) firstCrossing = index
                lastCrossing = index
            }
        }
        assertTrue("Expected an oscillating signal", crossings >= 4 && firstCrossing >= 0)
        val spanSeconds = (lastCrossing - firstCrossing).toDouble() / sampleRate
        assertTrue("Expected a measurable signal span but got $spanSeconds", spanSeconds > 0.1)
        return (crossings - 1) / (2.0 * spanSeconds)
    }

    /** Writes a mono 16-bit 44.1 kHz WAV with [firstHz] for second 1 and [secondHz] for second 2. */
    private fun writeToneWav(file: File, firstHz: Double, secondHz: Double) {
        val sampleRate = SAMPLE_RATE
        val totalSamples = sampleRate * 2
        val pcm = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until totalSamples) {
            val frequency = if (index < sampleRate) firstHz else secondHz
            val value = sin(2.0 * PI * frequency * index / sampleRate) * 0.8 * Short.MAX_VALUE
            pcm.putShort(value.roundToInt().toShort())
        }
        val data = pcm.array()
        val output = ByteArrayOutputStream()
        fun writeAscii(text: String) = output.write(text.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(value: Int) {
            output.write(value and 0xFF)
            output.write((value shr 8) and 0xFF)
            output.write((value shr 16) and 0xFF)
            output.write((value shr 24) and 0xFF)
        }
        fun writeShortLE(value: Int) {
            output.write(value and 0xFF)
            output.write((value shr 8) and 0xFF)
        }
        writeAscii("RIFF")
        writeIntLE(36 + data.size)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(1) // mono
        writeIntLE(sampleRate)
        writeIntLE(sampleRate * 2)
        writeShortLE(2)
        writeShortLE(16)
        writeAscii("data")
        writeIntLE(data.size)
        output.write(data)
        file.writeBytes(output.toByteArray())
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
    }
}
