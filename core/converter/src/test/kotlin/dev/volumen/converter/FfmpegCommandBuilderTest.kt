package dev.volumen.converter

import java.io.File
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
    fun `MP4 transcode selects native MPEG-4 and AAC`() {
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
    }

    @Test
    fun `GIF image sequence passes one input per frame and a concat palette graph`() {
        val output = File("/output/frames-animation.gif")
        val images = listOf(File("/input/1.png"), File("/input/2.jpg"), File("/input/3.webp"))

        val command = builder.gifFromImages(
            images,
            output,
            GifOptions(fps = 12, maxWidth = 320, maxHeight = 240, frameDurationMillis = 150),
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
    fun `GIF video uses seek before input and duration after input`() {
        val output = File("/output/clip-animation.gif")

        val command = builder.gifFromMedia(
            File("/input/clip.mp4"),
            output,
            GifOptions(startSeconds = 1.25, durationSeconds = 3.5, fps = 10),
        )

        assertCommonArguments(command, output)
        assertTrue(command.indexOf("-ss") < command.indexOf("-i"))
        assertEquals("1.250", valueAfter(command, "-ss"))
        assertTrue(command.indexOf("-t") > command.indexOf("-i"))
        assertEquals("3.500", valueAfter(command, "-t"))
        assertTrue(valueAfter(command, "-filter_complex").startsWith("[0:v]fps=10,scale="))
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
        )

        assertCommonArguments(command, output)
        assertEquals("0:a:0", valueAfter(command, "-map"))
        assertTrue(command.contains("-vn"))
        assertEquals("aac", valueAfter(command, "-c:a"))
        assertEquals("160k", valueAfter(command, "-b:a"))
        val filter = valueAfter(command, "-af")
        assertTrue(filter.startsWith("volume=1.500,afade=t=in:st=0:d=0.250"))
        assertTrue(filter.contains("areverse,afade=t=in:st=0:d=0.500,areverse"))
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
