package dev.volumen.downloader

import dev.volumen.model.DownloadRequest
import dev.volumen.model.QualityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadFormatsTest {
    private fun request(selector: String) = DownloadRequest(
        url = "https://example.com/media",
        formatSelector = selector,
        formatLabel = "test",
        title = "test",
    )

    @Test
    fun `managed modes resolve according to FFmpeg availability`() {
        val withFfmpeg = DownloadFormats.request(request(DownloadFormats.MANAGED_BEST), true)
        assertEquals("bv*+ba/b", withFfmpeg.formatSelector)
        assertEquals("mkv", withFfmpeg.mergeOutputFormat)
        val withoutFfmpeg = DownloadFormats.request(request(DownloadFormats.MANAGED_BEST), false)
        assertNull(withoutFfmpeg.mergeOutputFormat)
        assertFalse(withoutFfmpeg.formatSelector.contains('+'))
    }

    @Test
    fun `M4A extraction is disabled without FFmpeg`() {
        val result = DownloadFormats.request(request(DownloadFormats.MANAGED_AUDIO_M4A), false)
        assertFalse(result.extractAudioM4A)
        assertTrue(result.formatLabel.contains("FFmpeg"))
    }

    @Test
    fun `compatible mode prefers mp4 friendly codecs`() {
        val withFfmpeg = DownloadFormats.forMode(QualityMode.COMPATIBLE, true).first
        assertTrue(withFfmpeg.contains("[ext=mp4]"))
        assertTrue(withFfmpeg.contains("avc1"))
        assertTrue(withFfmpeg.contains("mp4a"))
        assertFalse(withFfmpeg.contains("bv*+ba/b"))
        assertFalse(withFfmpeg.split('/').any { it.trim() == "b" })

        val withoutFfmpeg = DownloadFormats.forMode(QualityMode.COMPATIBLE, false).first
        assertTrue(withoutFfmpeg.contains("[ext=mp4]"))
        assertTrue(withoutFfmpeg.contains("avc1"))
        assertTrue(withoutFfmpeg.contains("mp4a"))
        assertFalse(withoutFfmpeg.contains("bv*+ba/b"))
    }

    @Test
    fun `audio only modes never fall back to a muxed video format`() {
        listOf(QualityMode.AUDIO_ORIGINAL, QualityMode.AUDIO_M4A).forEach { mode ->
            listOf(true, false).forEach { ffmpegAvailable ->
                val (selector, _) = DownloadFormats.forMode(mode, ffmpegAvailable)
                assertFalse("mode=$mode ffmpeg=$ffmpegAvailable selector=$selector", selector.contains("/b"))
                assertTrue(selector.split('/').all { it.contains("ba") })
            }
        }
        assertEquals(
            "ba",
            DownloadFormats.request(request(DownloadFormats.MANAGED_AUDIO_ORIGINAL), true).formatSelector,
        )
        assertEquals(
            "ba",
            DownloadFormats.request(request(DownloadFormats.MANAGED_AUDIO_M4A), true).formatSelector,
        )
    }
}
