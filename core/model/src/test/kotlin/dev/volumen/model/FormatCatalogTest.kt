package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatCatalogTest {
    @Test
    fun `groups usable formats by media type`() {
        val info = MediaInfo(
            id = "1",
            title = "Media",
            webpageUrl = "https://example.com",
            formats = listOf(
                MediaFormat("v1", "mp4", height = 720, videoCodec = "h264", audioCodec = "aac"),
                MediaFormat("a1", "m4a", audioCodec = "aac"),
                MediaFormat("drm", "mp4", height = 1080, videoCodec = "h264", audioCodec = "aac", available = false),
            ),
        )
        val groups = FormatCatalog.build(info, ffmpegAvailable = true)
        assertEquals(listOf(FormatCategory.VIDEO, FormatCategory.AUDIO), groups.map { it.category })
        assertTrue(groups[0].choices.any { it.id == "managed:best" })
        assertTrue(groups[0].choices.none { it.id == "format:drm" })
        assertTrue(groups[1].choices.any { it.id == "format:a1" })
    }

    @Test
    fun `image gallery gets one original download choice`() {
        val info = MediaInfo(
            id = "1",
            title = "Gallery",
            webpageUrl = "https://example.com",
            kind = MediaKind.GALLERY,
            items = listOf(
                MediaItem("1", "https://example.com/1.jpg", "jpg"),
                MediaItem("2", "https://example.com/2.jpg", "jpg"),
            ),
        )
        val choice = FormatCatalog.defaultChoice(info, FormatCatalog.build(info, true), QualityMode.COMPATIBLE)
        assertEquals("gallery:all", choice?.id)
        assertEquals(MediaKind.GALLERY, choice?.mediaKind)
    }
}
