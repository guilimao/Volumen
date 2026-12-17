package dev.volumen.downloader

import dev.volumen.model.DownloadRequest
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
}
