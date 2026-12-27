package dev.volumen.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegProgressParserTest {
    @Test
    fun `parses out_time_ms as microseconds and speed`() {
        val parser = FfmpegProgressParser(10_000)

        assertNull(parser.parse("out_time_ms=1_500_000"))
        val progress = parser.parse("out_time_ms=1500000")

        assertEquals(1_500L, progress!!.mediaTimeMillis)
        assertEquals(10_000L, progress.totalDurationMillis)
        assertEquals(0.15f, progress.fraction!!, 0.0001f)
        assertNull(progress.speed)
        assertNull(parser.parse("speed=2.5x"))
        assertEquals(2.5, parser.parse("out_time_us=2000000")!!.speed!!, 0.001)
    }

    @Test
    fun `learns duration from stderr and clamps fraction`() {
        val parser = FfmpegProgressParser()

        parser.updateTotalDurationFromStderr("  Duration: 00:00:04.50, start: 0.000000, bitrate: 100 kb/s")
        val halfway = parser.parse("out_time_ms=2250000")!!
        val beyondEnd = parser.parse("out_time_us=9000000")!!

        assertEquals(4_500L, halfway.totalDurationMillis)
        assertEquals(0.5f, halfway.fraction!!, 0.0001f)
        assertEquals(1f, beyondEnd.fraction!!, 0.0001f)
    }

    @Test
    fun `parses timestamp records and end marker`() {
        val parser = FfmpegProgressParser(2_000)

        val timestamp = parser.parse("out_time=00:00:01.250000")!!
        assertEquals(1_250L, timestamp.mediaTimeMillis)
        assertEquals(0.625f, timestamp.fraction!!, 0.0001f)

        val end = parser.parse("progress=end")!!
        assertEquals(1f, end.fraction!!, 0f)
        assertEquals(1_250L, end.mediaTimeMillis)
    }

    @Test
    fun `ignores malformed and unrelated records`() {
        val parser = FfmpegProgressParser()

        assertNull(parser.parse(""))
        assertNull(parser.parse("frame=12"))
        assertNull(parser.parse("out_time_ms=N/A"))
        assertNull(parser.parse("out_time=not-a-time"))
        assertNull(parser.parse("speed=fast"))
        assertNull(parser.parse("progress=continue"))
        assertTrue(parser.parse("out_time_ms=-10")!!.mediaTimeMillis == 0L)
    }

    @Test
    fun `clamps negative out_time timestamps`() {
        val parser = FfmpegProgressParser(2_000)

        val negative = parser.parse("out_time=-00:00:00.033333")!!

        assertEquals(0L, negative.mediaTimeMillis)
        assertEquals(0f, negative.fraction!!, 0f)
    }

    @Test
    fun `duration regex only matches anchored banner lines and rejects overflow`() {
        val parser = FfmpegProgressParser()

        parser.updateTotalDurationFromStderr("    comment         : Duration: 00:00:09.00, bitrate: 1 kb/s")
        assertNull(parser.totalDurationMillis)
        parser.updateTotalDurationFromStderr("Duration: 999999999999999999999:00:00.00, bitrate: 1 kb/s")
        assertNull(parser.totalDurationMillis)
        parser.updateTotalDurationFromStderr("  Duration: 00:99:00.00, start: 0.000000, bitrate: 1 kb/s")
        assertNull(parser.totalDurationMillis)
        parser.updateTotalDurationFromStderr("  Duration: 00:00:02.50, start: 0.000000, bitrate: 1 kb/s")
        assertEquals(2_500L, parser.totalDurationMillis)
    }

    @Test
    fun `rejects malformed timestamp components`() {
        val parser = FfmpegProgressParser()

        assertNull(parser.parse("out_time=00:99:00.000000"))
        assertNull(parser.parse("out_time=00:00:60.000000"))
        assertNull(parser.parse("out_time=999999999999999999999:00:00.000000"))
    }
}
