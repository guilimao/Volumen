package dev.volumen.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FfmpegMetadataParserTest {
    @Test
    fun `parses dimensions fractional fps and duration from FFmpeg banner`() {
        val metadata = FfmpegMetadataParser.parse(
            """
            Input #0, mov,mp4,m4a,3gp,3g2,mj2, from '/input/clip.mp4':
              Duration: 00:00:12.35, start: 0.000000, bitrate: 2500 kb/s
              Stream #0:0(und): Video: h264 (High), yuv420p(progressive), 1920x1080 [SAR 1:1 DAR 16:9], 29.97 fps, 30 tbr, 90k tbn (default)
              Stream #0:1(und): Audio: aac, 48000 Hz, stereo, fltp
            """.trimIndent(),
        )

        assertEquals(1_920, metadata?.width)
        assertEquals(1_080, metadata?.height)
        assertEquals(29.97, metadata?.fps)
        assertEquals(12.35, metadata?.durationSeconds)
    }

    @Test
    fun `missing fps stays null instead of using the stream timebase`() {
        val metadata = FfmpegMetadataParser.parse(
            "Stream #0:0: Video: h264, yuv420p, 1280x720, 30 tbr, 90k tbn",
        )

        assertEquals(1_280, metadata?.width)
        assertEquals(720, metadata?.height)
        assertNull(metadata?.fps)
    }

    @Test
    fun `rational fps is converted to a decimal rate`() {
        val metadata = FfmpegMetadataParser.parse(
            "Stream #0:0: Video: h264, yuv420p, 1920x1080, 30000/1001 fps, 30 tbr",
        )

        assertEquals(29.97002997002997, metadata?.fps)
    }

    @Test
    fun `stream id hex prefix is not mistaken for video dimensions`() {
        val metadata = FfmpegMetadataParser.parse(
            "Stream #0:0[0x1](und): Video: h264 (High), yuv420p, 64x64 [SAR 1:1 DAR 1:1], 10 fps, 10 tbr",
        )

        assertEquals(64, metadata?.width)
        assertEquals(64, metadata?.height)
        assertEquals(10.0, metadata?.fps)
    }

    @Test
    fun `quarter turn display matrix swaps display dimensions`() {
        val metadata = FfmpegMetadataParser.parse(
            """
            Stream #0:0: Video: h264, yuv420p, 1080x1920, 30 fps, 30 tbr
            Side data:
              displaymatrix: rotation of -90.00 degrees
            """.trimIndent(),
        )

        assertEquals(1_920, metadata?.width)
        assertEquals(1_080, metadata?.height)
        assertEquals(30.0, metadata?.fps)
    }

    @Test
    fun `audio only input has no video metadata`() {
        val metadata = FfmpegMetadataParser.parse(
            """
            Duration: 00:00:05.00, bitrate: 128 kb/s
              Stream #0:0: Audio: aac, 48000 Hz, stereo, fltp
            """.trimIndent(),
        )

        assertNull(metadata)
    }

    @Test
    fun `metadata before Duration cannot spoof a video stream or duration`() {
        val stderr = """
            Input #0, mov,mp4, from '/input/clip.mp4':
              Metadata:
                title           : harmless
            Stream #0:0: Video: h264, yuv420p, 9999x9999, 99 fps
              Duration: 00:00:99.00, start: 0.000000, bitrate: 100 kb/s
              Duration: 00:00:05.00, start: 0.000000, bitrate: 100 kb/s
              Stream #0:0: Video: h264, yuv420p, 320x240, 15 fps
        """.trimIndent()

        val metadata = FfmpegMetadataParser.parse(stderr)

        assertEquals(320, metadata?.width)
        assertEquals(240, metadata?.height)
        assertEquals(15.0, metadata?.fps)
        assertEquals(5.0, metadata?.durationSeconds)
        assertEquals(5.0, FfmpegMetadataParser.parseDuration(stderr))
    }

    @Test
    fun `duration metadata line without leading banner position is ignored`() {
        val metadata = FfmpegMetadataParser.parse(
            """
            Input #0, mov, from '/input/clip.mp4':
              Metadata:
                comment         : Duration: 00:00:99.00, start: 0.000000, bitrate: 1 kb/s
              Duration: 00:00:05.00, start: 0.000000, bitrate: 100 kb/s
              Stream #0:0: Video: h264, yuv420p, 320x240, 15 fps
            """.trimIndent(),
        )

        assertEquals(5.0, metadata?.durationSeconds)
        assertEquals(
            null,
            FfmpegMetadataParser.parseDuration("    comment : Duration: 00:00:99.00, start: 0.000000, bitrate: 1 kb/s"),
        )
    }

    @Test
    fun `oversized dimensions are rejected`() {
        assertNull(
            FfmpegMetadataParser.parse(
                "Stream #0:0: Video: h264, yuv420p, 20000x10000, 30 fps",
            ),
        )
        assertNull(
            FfmpegMetadataParser.parse(
                "Stream #0:0: Video: h264, yuv420p, 8192x8192, 30 fps",
            ),
        )
        val atLimit = FfmpegMetadataParser.parse(
            "Stream #0:0: Video: h264, yuv420p, 8000x8000, 30 fps",
        )
        assertEquals(8000, atLimit?.width)
        assertEquals(8000, atLimit?.height)
    }

    @Test
    fun `overflowing and malformed durations are rejected without throwing`() {
        val overflow = FfmpegMetadataParser.parse(
            """
            Duration: 999999999999999999999:00:00.00, start: 0.000000, bitrate: 1 kb/s
              Stream #0:0: Video: h264, yuv420p, 320x240, 15 fps
            """.trimIndent(),
        )
        assertNull(overflow?.durationSeconds)

        val malformed = FfmpegMetadataParser.parse(
            """
            Duration: 00:99:00.00, start: 0.000000, bitrate: 1 kb/s
              Stream #0:0: Video: h264, yuv420p, 320x240, 15 fps
            """.trimIndent(),
        )
        assertNull(malformed?.durationSeconds)
        assertNull(
            FfmpegMetadataParser.parseDuration(
                "Duration: 00:00:60.00, start: 0.000000, bitrate: 1 kb/s",
            ),
        )
    }

    @Test
    fun `audio only banner still yields a duration for fade-out probing`() {
        val stderr = """
            Input #0, mov,mp4,m4a, from '/input/voice.m4a':
              Metadata:
                major_brand     : M4A
              Duration: 00:00:05.12, start: 0.000000, bitrate: 128 kb/s
              Stream #0:0[0x1](und): Audio: aac (LC), 44100 Hz, stereo, fltp
        """.trimIndent()

        assertNull(FfmpegMetadataParser.parse(stderr))
        assertEquals(5.12, FfmpegMetadataParser.parseDuration(stderr))
    }

    @Test
    fun `display matrix before the video stream is ignored`() {
        val metadata = FfmpegMetadataParser.parse(
            """
            displaymatrix: rotation of -90.00 degrees
            Stream #0:0: Video: h264, yuv420p, 1080x1920, 30 fps, 30 tbr
            """.trimIndent(),
        )

        assertEquals(1080, metadata?.width)
        assertEquals(1920, metadata?.height)
    }
}
