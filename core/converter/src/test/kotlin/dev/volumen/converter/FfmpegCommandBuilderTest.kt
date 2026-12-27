package dev.volumen.converter

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegCommandBuilderTest {
    private val builder = FfmpegCommandBuilder

    @Test
    fun `image compression uses argument array progress and native PNG encoder`() {
        val input = File("/input/photo.png")
        val output = File("/output/photo-compressed.png")

        val command = builder.image(
            input,
            output,
            ImageCompressOptions(
                outputFormat = ImageFormat.PNG,
                quality = 77,
                pngCompressionLevel = 7,
                maxWidth = 1_280,
                maxHeight = 720,
            ),
        )

        assertCommonArguments(command, output)
        assertEquals("png", valueAfter(command, "-c:v"))
        assertEquals("7", valueAfter(command, "-compression_level"))
        assertFalse(command.contains("-quality"))
        assertTrue(valueAfter(command, "-vf").contains("min(iw\\,1280)"))
        assertTrue(valueAfter(command, "-vf").contains("min(ih\\,720)"))
        assertEquals("1", valueAfter(command, "-frames:v"))
    }

    @Test
    fun `image transcode maps quality to JPEG qscale`() {
        val output = File("/output/photo-transcoded.jpg")

        val command = builder.image(
            File("/input/photo.webp"),
            output,
            ImageTranscodeOptions(outputFormat = ImageFormat.JPEG, quality = 50),
        )

        assertCommonArguments(command, output)
        assertEquals("mjpeg", valueAfter(command, "-c:v"))
        assertEquals("17", valueAfter(command, "-q:v"))
        assertEquals("1", valueAfter(command, "-update"))
    }

    @Test
    fun `MP4 compression maps optional audio and uses native MPEG-4 encoder`() {
        val output = File("/output/clip-compressed.mp4")

        val command = builder.video(
            File("/input/clip.mov"),
            output,
            VideoCompressOptions(outputFormat = VideoFormat.MP4, quality = 75),
        )

        assertCommonArguments(command, output)
        assertEquals("0:v:0", valueAfter(command, "-map"))
        assertTrue(command.contains("0:a:0?"))
        assertEquals("mpeg4", valueAfter(command, "-c:v"))
        assertEquals("yuv420p", valueAfter(command, "-pix_fmt"))
        assertEquals("9", valueAfter(command, "-q:v"))
        assertFalse(command.contains("-crf"))
        assertTrue(command.windowed(2).contains(listOf("-movflags", "+faststart")))
    }

    @Test
    fun `MP4 mpeg4 round-trip transcode uses bundled decoder and native encoder`() {
        // The bundled FFmpeg enables the mpeg4 decoder as well as the mpeg4 encoder, so an MP4
        // produced by this module can be transcoded again without an external decoder.
        val output = File("/output/clip-transcoded.mp4")

        val command = builder.video(
            File("/input/clip.mp4"),
            output,
            VideoTranscodeOptions(outputFormat = VideoFormat.MP4, quality = 90),
        )

        assertCommonArguments(command, output)
        assertEquals("mpeg4", valueAfter(command, "-c:v"))
        assertEquals("aac", valueAfter(command, "-c:a"))
        assertEquals("4", valueAfter(command, "-q:v"))
        assertEquals("yuv420p", valueAfter(command, "-pix_fmt"))
    }

    @Test
    fun `GIF image sequence passes one input per frame and a concat palette graph`() {
        val output = File("/output/frames-animation.gif")
        val images = listOf(File("/input/1.png"), File("/input/2.jpg"), File("/input/3.webp"))

        val command = builder.gifFromImages(
            images,
            output,
            GifOptions(fps = 12.0, maxWidth = 320, maxHeight = 240, frameDurationMillis = 150),
        )

        assertCommonArguments(command, output)
        assertEquals(3, command.count { it == "-i" })
        assertTrue(command.windowed(2).count { it[0] == "-t" && it[1] == "0.150" } == 3)
        val graph = valueAfter(command, "-filter_complex")
        assertTrue(graph.contains("concat=n=3:v=1:a=0"))
        assertTrue(graph.contains("palettegen=max_colors=256"))
        assertTrue(graph.contains("paletteuse=dither=bayer"))
        assertTrue(graph.contains("split[palette_in][gif_in]"))
        assertEquals("[out]", valueAfter(command, "-map"))
        assertTrue(graph.contains("pad=320:240"))
        assertEquals("gif", valueAfter(command, "-c:v"))
    }

    @Test
    fun `GIF image sequence preserves per-frame durations`() {
        val command = builder.gifFromImages(
            listOf(File("/input/1.png"), File("/input/2.png")),
            File("/output/variable-timing.gif"),
            GifOptions(fps = 5.0, frameDurationMillis = 200),
        )

        assertEquals(listOf("0.200", "0.200"), command.windowed(2).filter { it[0] == "-t" }.map { it[1] })
    }

    @Test
    fun `native image sequence frame rate follows per-frame duration`() {
        val command = builder.gifFromImages(
            listOf(File("/input/1.png"), File("/input/2.png")),
            File("/output/native-sequence.gif"),
            GifOptions(frameDurationMillis = 200),
        )

        assertTrue(valueAfter(command, "-filter_complex").contains("fps=5.000"))
    }

    @Test
    fun `GIF timestamped image sequence preserves variable frame timing`() {
        val directory = Files.createTempDirectory("volumen-gif-timestamps").toFile()
        try {
            val first = File(directory, "frame-0000.png")
            val second = File(directory, "frame-0001.png")
            first.writeText("")
            second.writeText("")
            check(first.setLastModified(1_600_000_000_000L))
            check(second.setLastModified(1_600_000_000_200L))
            val command = builder.gifFromTimestampedImages(
                listOf(first, second),
                File(directory, "out.gif"),
                GifOptions(frameDurationsMillis = listOf(200, 100)),
            )
            val graph = valueAfter(command, "-filter_complex")

            assertEquals("2", valueAfter(command, "-ts_from_file"))
            assertEquals("-1600000000.000", valueAfter(command, "-itsoffset"))
            assertEquals("0.300", valueAfter(command, "-t"))
            assertEquals("0", valueAfter(command, "-vsync"))
            assertTrue(valueAfter(command, "-i").endsWith("frame-%04d.png"))
            assertFalse(graph.contains("fps="))
            assertFalse(graph.contains("setpts="))
            assertEquals("0", valueAfter(command, "-vsync"))
            assertFalse(command.contains("-r"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `timestamped GIF fixed frame rate is applied through output rate`() {
        val directory = Files.createTempDirectory("volumen-gif-fixed-rate").toFile()
        try {
            val first = File(directory, "frame-0000.png")
            val second = File(directory, "frame-0001.png")
            first.writeText("")
            second.writeText("")
            check(first.setLastModified(1_600_000_000_000L))
            check(second.setLastModified(1_600_000_000_200L))
            val command = builder.gifFromTimestampedImages(
                listOf(first, second),
                File(directory, "out.gif"),
                GifOptions(frameDurationsMillis = listOf(200, 100), fps = 10.0),
            )

            assertEquals("10.000", valueAfter(command, "-r"))
            assertFalse(command.contains("-vsync"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `GIF video uses seek before input and duration after input`() {
        val output = File("/output/clip-animation.gif")

        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            output,
            GifOptions(
                startSeconds = 1.25,
                durationSeconds = 3.5,
                fps = 10.0,
                maxWidth = 480,
                maxHeight = 480,
            ),
        )

        assertCommonArguments(command, output)
        assertTrue(command.indexOf("-ss") < command.indexOf("-i"))
        assertEquals("1.250", valueAfter(command, "-ss"))
        assertTrue(command.indexOf("-t") > command.indexOf("-i"))
        assertEquals("3.500", valueAfter(command, "-t"))
        assertTrue(valueAfter(command, "-filter_complex").startsWith("[0:v]fps=10.000,scale="))
        assertTrue(valueAfter(command, "-filter_complex").contains("split[palette_in][gif_in]"))
        assertEquals("[out]", valueAfter(command, "-map"))
        assertEquals("gif", valueAfter(command, "-c:v"))
    }

    @Test
    fun `GIF still image loops input to create animation`() {
        val command = builder.gifFromMedia(
            File("/input/photo.png"),
            File("/output/photo-animation.gif"),
            GifOptions(durationSeconds = 3.0),
        )

        assertEquals("1", valueAfter(command, "-loop"))
        assertTrue(command.indexOf("-loop") < command.indexOf("-i"))
        assertTrue(command.indexOf("-t") < command.indexOf("-i"))
    }

    @Test
    fun `GIF defaults preserve native resolution and frame rate`() {
        val options = GifOptions()
        val metadata = MediaMetadata(width = 1_920, height = 1_080, fps = 29.97)

        val command = builder.gifFromMedia(File("/input/clip.mp4"), File("/output/clip.gif"), options, metadata)
        val graph = valueAfter(command, "-filter_complex")

        assertTrue(options.useNativeResolution)
        assertTrue(options.useNativeFrameRate)
        assertTrue(graph.startsWith("[0:v]fps=29.970,setsar=1"))
        assertFalse(graph.contains("scale="))
    }

    @Test
    fun `GIF native frame rate falls back when metadata has no reliable fps`() {
        val command = builder.gifFromMedia(
            File("/input/clip.webm"),
            File("/output/clip.gif"),
            GifOptions(fallbackFps = 12),
            MediaMetadata(width = 640, height = 360),
        )

        assertTrue(valueAfter(command, "-filter_complex").startsWith("[0:v]fps=12.000,setsar=1"))
    }

    @Test
    fun `GIF still image ignores nominal demuxer fps and gets a safe default duration`() {
        val command = builder.gifFromMedia(
            File("/input/photo.png"),
            File("/output/photo.gif"),
            GifOptions(),
            MediaMetadata(width = 640, height = 480, fps = 25.0, isStillImage = true),
        )

        assertEquals("3.000", valueAfter(command, "-t"))
        assertTrue(command.indexOf("-t") < command.indexOf("-i"))
        assertTrue(valueAfter(command, "-filter_complex").startsWith("[0:v]fps=15.000,setsar=1"))
    }

    @Test
    fun `animated GIF input keeps duration after input and does not loop as a still image`() {
        val command = builder.gifFromMedia(
            File("/input/animation.gif"),
            File("/output/trimmed.gif"),
            GifOptions(durationSeconds = 2.0),
            MediaMetadata(width = 320, height = 240, fps = 20.0, durationSeconds = 5.0),
        )

        assertFalse(command.windowed(2).contains(listOf("-loop", "1")))
        assertTrue(command.indexOf("-t") > command.indexOf("-i"))
        assertEquals("2.000", valueAfter(command, "-t"))
        val graph = valueAfter(command, "-filter_complex")
        assertTrue("Unexpected GIF graph: $graph", graph.startsWith("[0:v]setsar=1"))
        assertFalse(command.contains("-r"))
    }

    @Test
    fun `fixed GIF frame rate uses output rate instead of unsupported fps filter`() {
        val command = builder.gifFromMedia(
            File("/input/animation.gif"),
            File("/output/fixed-rate.gif"),
            GifOptions(fps = 10.0, durationSeconds = 2.0),
            MediaMetadata(width = 320, height = 240, fps = 20.0, durationSeconds = 5.0),
        )

        assertFalse(valueAfter(command, "-filter_complex").contains("fps="))
        assertEquals("10.000", valueAfter(command, "-r"))
    }

    @Test
    fun `zero GIF start does not add an unnecessary input seek`() {
        val command = builder.gifFromMedia(
            File("/input/animation.gif"),
            File("/output/trimmed.gif"),
            GifOptions(startSeconds = 0.0, durationSeconds = 0.3),
            MediaMetadata(width = 32, height = 32, fps = 5.0, durationSeconds = 0.4),
        )

        assertFalse(command.contains("-ss"))
        assertEquals("0.300", valueAfter(command, "-t"))
    }

    @Test
    fun `fixed GIF resolution requires both dimensions`() {
        val error = assertThrows(ConversionException::class.java) {
            builder.gifFromMedia(
                File("/input/clip.mp4"),
                File("/output/clip.gif"),
                GifOptions(maxWidth = 320, useNativeResolution = false),
            )
        }

        assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
    }

    @Test
    fun `animation options add speed crop fractional fps dither and loop controls`() {
        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            File("/output/clip.gif"),
            GifOptions(
                fps = 23.976,
                maxWidth = 640,
                maxHeight = 360,
                durationSeconds = 2.0,
                crop = AnimationCrop(10, 20, 320, 180),
                dither = AnimationDither.FLOYD_STEINBERG,
                loopMode = AnimationLoopMode.CUSTOM,
                loopCount = 3,
                speed = 1.5,
            ),
        )
        val graph = valueAfter(command, "-filter_complex")

        assertTrue(graph.contains("setpts=(PTS-STARTPTS)/1.500"))
        assertTrue(graph.contains("crop=w=320:h=180:x=10:y=20:exact=1"))
        assertTrue(graph.contains("fps=23.976"))
        assertTrue(graph.contains("paletteuse=dither=floyd_steinberg"))
        assertEquals("2", valueAfter(command, "-loop"))
    }

    @Test
    fun `APNG output uses native APNG encoder and play count`() {
        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            File("/output/clip.apng"),
            GifOptions(format = AnimationFormat.APNG, loopMode = AnimationLoopMode.ONCE),
        )

        assertEquals("apng", valueAfter(command, "-c:v"))
        assertEquals("apng", valueAfter(command, "-f"))
        assertEquals("1", valueAfter(command, "-plays"))
        assertFalse(valueAfter(command, "-filter_complex").contains("palettegen"))
    }

    @Test
    fun `WebP output uses libwebp encoder and infinite loop metadata`() {
        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            File("/output/clip.webp"),
            GifOptions(format = AnimationFormat.WEBP),
        )

        assertEquals("libwebp", valueAfter(command, "-c:v"))
        assertEquals("webp", valueAfter(command, "-f"))
        assertEquals("0", valueAfter(command, "-loop"))
    }

    @Test
    fun `MP4 output repeats finite loops through input stream looping`() {
        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            File("/output/clip.mp4"),
            GifOptions(format = AnimationFormat.MP4, loopMode = AnimationLoopMode.CUSTOM, loopCount = 2),
        )

        assertEquals("1", valueAfter(command, "-stream_loop"))
        assertEquals("mpeg4", valueAfter(command, "-c:v"))
        assertEquals("mp4", valueAfter(command, "-f"))
        assertFalse(command.contains("-loop"))
    }

    @Test
    fun `MP4 rejects infinite loops`() {
        val error = assertThrows(ConversionException::class.java) {
            builder.gifFromMedia(
                File("/input/clip.mp4"),
                File("/output/clip.mp4"),
                GifOptions(format = AnimationFormat.MP4),
            )
        }

        assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
    }

    @Test
    fun `MP4 still image finite loop extends held duration`() {
        val command = builder.gifFromMedia(
            File("/input/photo.png"),
            File("/output/photo.mp4"),
            GifOptions(
                format = AnimationFormat.MP4,
                loopMode = AnimationLoopMode.CUSTOM,
                loopCount = 3,
                durationSeconds = 1.0,
            ),
            MediaMetadata(width = 640, height = 480, isStillImage = true),
        )

        assertFalse(command.contains("-stream_loop"))
        assertEquals("3.000", valueAfter(command, "-t"))
    }

    @Test
    fun `MP4 selected duration is multiplied by finite loop count`() {
        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            File("/output/clip.mp4"),
            GifOptions(
                format = AnimationFormat.MP4,
                loopMode = AnimationLoopMode.CUSTOM,
                loopCount = 2,
                durationSeconds = 0.5,
            ),
        )

        assertEquals("1", valueAfter(command, "-stream_loop"))
        assertEquals("1.000", valueAfter(command, "-t"))
    }

    @Test
    fun `MP4 image sequence trims before finite looping handoff`() {
        val command = builder.gifFromImages(
            listOf(File("/input/1.png"), File("/input/2.png")),
            File("/output/sequence.mp4"),
            GifOptions(
                format = AnimationFormat.MP4,
                loopMode = AnimationLoopMode.ONCE,
                startSeconds = 0.1,
                durationSeconds = 0.2,
                maxWidth = 320,
                maxHeight = 240,
            ),
        )
        val graph = valueAfter(command, "-filter_complex")

        assertTrue(graph.contains("concat=n=2:v=1:a=0[base]"))
        assertTrue(graph.contains("trim=start=0.100:duration=0.200"))
        assertFalse(graph.contains("split=2"))

        val loopCommand = builder.mp4Loop(File("/output/sequence-base.mp4"), File("/output/sequence.mp4"), 2)
        assertEquals("1", valueAfter(loopCommand, "-stream_loop"))
        assertEquals("copy", valueAfter(loopCommand, "-c"))
    }

    @Test
    fun `timestamped GIF slow playback keeps full selected duration`() {
        val directory = Files.createTempDirectory("volumen-gif-speed").toFile()
        try {
            val first = File(directory, "frame-0000.png")
            val second = File(directory, "frame-0001.png")
            first.writeText("")
            second.writeText("")
            check(first.setLastModified(1_600_000_000_000L))
            check(second.setLastModified(1_600_000_000_200L))
            val command = builder.gifFromTimestampedImages(
                listOf(first, second),
                File(directory, "out.gif"),
                GifOptions(frameDurationsMillis = listOf(200, 200), speed = 0.5),
            )

            assertEquals("0.800", valueAfter(command, "-t"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `image sequence trims output timeline and applies speed after concat`() {
        val command = builder.gifFromImages(
            listOf(File("/input/1.png"), File("/input/2.png")),
            File("/output/sequence.gif"),
            GifOptions(
                startSeconds = 0.1,
                durationSeconds = 0.2,
                speed = 2.0,
                maxWidth = 320,
                maxHeight = 240,
            ),
        )
        val graph = valueAfter(command, "-filter_complex")

        assertTrue("graph=$graph", graph.contains("concat=n=2:v=1:a=0[base];[base]trim=start=0.100:duration=0.200,setpts=PTS-STARTPTS"))
        assertTrue(graph.contains("setpts=(PTS-STARTPTS)/2.000"))
    }

    @Test
    fun `audio adjustment maps one audio stream and applies volume plus fades`() {
        val output = File("/output/clip-adjusted.m4a")

        val command = builder.audio(
            File("/input/clip.mp4"),
            output,
            AudioAdjustOptions(
                volume = 1.5f,
                fadeInMillis = 250,
                fadeOutMillis = 500,
                outputFormat = AudioFormat.M4A,
                bitrateKbps = 160,
            ),
            durationSeconds = 10.0,
        )

        assertCommonArguments(command, output)
        assertEquals("0:a:0", valueAfter(command, "-map"))
        assertTrue(command.contains("-vn"))
        assertEquals("aac", valueAfter(command, "-c:a"))
        assertEquals("160k", valueAfter(command, "-b:a"))
        assertEquals("mp4", valueAfter(command, "-f"))
        val filter = valueAfter(command, "-af")
        assertTrue(filter.startsWith("volume=1.500,afade=t=in:st=0:d=0.250"))
        assertTrue(filter.contains("afade=t=out:st=9.500:d=0.500"))
        assertFalse(filter.contains("areverse"))
    }

    @Test
    fun `audio fade out clamps start when the fade is longer than the media`() {
        val command = builder.audio(
            File("/input/clip.mp4"),
            File("/output/clip-adjusted.m4a"),
            AudioAdjustOptions(fadeOutMillis = 500),
            durationSeconds = 0.2,
        )

        assertTrue(valueAfter(command, "-af").contains("afade=t=out:st=0.000:d=0.500"))
    }

    @Test
    fun `audio fade out requires a known duration`() {
        val error = assertThrows(ConversionException::class.java) {
            builder.audio(
                File("/input/clip.mp4"),
                File("/output/clip-adjusted.m4a"),
                AudioAdjustOptions(fadeOutMillis = 500),
            )
        }

        assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
    }

    @Test
    fun `audio rejects invalid volume before building filters`() {
        listOf(0f, -1f, 100.1f, Float.NaN, Float.POSITIVE_INFINITY).forEach { volume ->
            val error = assertThrows(ConversionException::class.java) {
                builder.audio(
                    File("/input/clip.mp4"),
                    File("/output/clip-adjusted.m4a"),
                    AudioAdjustOptions(volume = volume),
                )
            }
            assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
        }
    }

    @Test
    fun `M4A extraction omits unnecessary audio filters`() {
        val output = File("/output/clip-adjusted.m4a")

        val command = builder.audio(
            File("/input/clip.webm"),
            output,
            AudioAdjustOptions(outputFormat = AudioFormat.M4A),
        )

        assertCommonArguments(command, output)
        assertFalse(command.contains("-af"))
        assertEquals("aac", valueAfter(command, "-c:a"))
        assertEquals("0:a:0", valueAfter(command, "-map"))
        assertEquals("mp4", valueAfter(command, "-f"))
    }

    @Test
    fun `audio compression selects AAC M4A at the requested bitrate`() {
        val output = File("/output/voice-compressed.m4a")

        val command = builder.audio(
            File("/input/voice.wav"),
            output,
            AudioCompressOptions(outputFormat = AudioFormat.M4A, bitrateKbps = 96),
        )

        assertCommonArguments(command, output)
        assertEquals("aac", valueAfter(command, "-c:a"))
        assertEquals("96k", valueAfter(command, "-b:a"))
        assertEquals("mp4", valueAfter(command, "-f"))
        assertFalse(command.contains("-af"))
    }

    @Test
    fun `audio transcode selects AAC M4A`() {
        val output = File("/output/voice-transcoded.m4a")

        val command = builder.audio(
            File("/input/voice.flac"),
            output,
            AudioTranscodeOptions(outputFormat = AudioFormat.M4A, bitrateKbps = 192),
        )

        assertCommonArguments(command, output)
        assertEquals("aac", valueAfter(command, "-c:a"))
        assertEquals("192k", valueAfter(command, "-b:a"))
        assertEquals("mp4", valueAfter(command, "-f"))
    }

    @Test
    fun `animation range and crop options reject oversized or overflowing values`() {
        val invalidOptions = listOf(
            GifOptions(startSeconds = 86_401.0),
            GifOptions(durationSeconds = 86_401.0),
            GifOptions(crop = AnimationCrop(0, 0, 16_385, 10)),
            GifOptions(crop = AnimationCrop(16_384, 0, 1, 10)),
            GifOptions(crop = AnimationCrop(Int.MAX_VALUE, 0, 1, 10)),
            GifOptions(crop = AnimationCrop(-1, 0, 10, 10)),
        )
        invalidOptions.forEach { options ->
            val error = assertThrows(ConversionException::class.java) {
                builder.gifFromMedia(File("/input/clip.mp4"), File("/output/clip.gif"), options)
            }
            assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
        }
    }

    @Test
    fun `sub-millisecond positive durations round up instead of formatting as zero`() {
        val command = builder.gifFromMedia(
            File("/input/photo.png"),
            File("/output/photo.gif"),
            GifOptions(durationSeconds = 0.0004),
            MediaMetadata(width = 64, height = 64, isStillImage = true),
        )

        assertEquals("0.001", valueAfter(command, "-t"))
    }

    @Test
    fun `invalid numeric options fail before process construction`() {
        val error = assertThrows(ConversionException::class.java) {
            builder.image(
                File("/input/photo.png"),
                File("/output/photo.jpg"),
                ImageCompressOptions(quality = 0),
            )
        }

        assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
    }

    private fun assertCommonArguments(command: List<String>, output: File) {
        assertEquals("info", valueAfter(command, "-loglevel"))
        assertEquals("pipe:1", valueAfter(command, "-progress"))
        assertTrue(command.contains("-n"))
        assertEquals(output.absolutePath, command.last())
        assertFalse(command.contains("sh"))
        assertFalse(command.contains("-c"))
        assertFalse(command.any { it.contains(';') && it == it.trim() && it.startsWith("sh ") })
    }

    private fun valueAfter(command: List<String>, option: String): String {
        val index = command.indexOf(option)
        assertTrue("Missing option $option in $command", index >= 0)
        assertTrue("Option $option has no value", index + 1 < command.size)
        return command[index + 1]
    }
}
