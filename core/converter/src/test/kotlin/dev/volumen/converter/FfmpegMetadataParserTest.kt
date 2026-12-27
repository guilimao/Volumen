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
}
