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
        assertTrue(groups[0].customChoices.none { it.id == "format:drm" })
        assertTrue(groups[1].customChoices.any { it.id == "format:a1" })
    }

    @Test
    fun `custom list keeps all usable formats and sorts unknown resolution last`() {
        val info = MediaInfo(
            id = "1",
            title = "Media",
            webpageUrl = "https://example.com",
            formats = listOf(
                MediaFormat("unknown", "mp4", videoCodec = "h264", audioCodec = "none", resolution = "none"),
                MediaFormat("360", "mp4", height = 360, videoCodec = "h264", audioCodec = "aac"),
                MediaFormat("1080", "mp4", height = 1080, videoCodec = "h264", audioCodec = "aac"),
                MediaFormat("720", "mp4", height = 720, videoCodec = "h264", audioCodec = "none"),
            ),
        )
        val group = FormatCatalog.build(info, true).first()
        assertEquals(listOf("format:1080", "format:720", "format:360", "format:unknown"), group.customChoices.map { it.id })
        assertTrue(group.customChoices.last().title.contains("未知分辨率"))
        assertTrue(group.customChoices.first { it.id == "format:720" }.needsAudio)
        assertTrue(!group.customChoices.first { it.id == "format:1080" }.needsAudio)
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

    @Test
    fun `video only custom format merges selected audio`() {
        val video = FormatChoice(
            id = "format:v",
            category = FormatCategory.VIDEO,
            title = "720p",
            subtitle = "",
            selector = "v",
            mediaKind = MediaKind.VIDEO,
            needsAudio = true,
        )
        val audio = FormatChoice(
            id = "format:a",
            category = FormatCategory.AUDIO,
            title = "M4A 音轨",
            subtitle = "",
            selector = "a",
            mediaKind = MediaKind.AUDIO,
        )
        val merged = FormatCatalog.resolveDownload(video, audio)
        assertEquals("v+a", merged.selector)
        assertEquals("mkv", merged.mergeOutputFormat)
        assertEquals("720p + M4A 音轨", merged.label)
        assertTrue(merged.mergesAudio)
        val silent = FormatCatalog.resolveDownload(video, null)
        assertEquals("v", silent.selector)
        assertEquals(null, silent.mergeOutputFormat)
        assertEquals("720p（无音轨）", silent.label)
    }

    @Test
    fun `audio tracks survive missing codec metadata`() {
        val explicitAudioOnly = MediaFormat("a1", "m4a", videoCodec = "none", audioCodec = null)
        val inferredAudioOnly = MediaFormat("a2", "m4a", videoCodec = null, audioCodec = null)
        val inferredVideoOnly = MediaFormat("v1", "mp4", videoCodec = null, audioCodec = null)
        val notedAudioOnly = MediaFormat("a3", "mp4", videoCodec = null, audioCodec = null, note = "DASH audio only")
        assertTrue(explicitAudioOnly.isAudioOnly)
        assertTrue(inferredAudioOnly.isAudioOnly)
        assertTrue(inferredVideoOnly.isVideoOnly)
        assertTrue(notedAudioOnly.isAudioOnly)
        val groups = FormatCatalog.build(
            MediaInfo("1", "Media", "https://example.com", formats = listOf(inferredVideoOnly, inferredAudioOnly)),
            true,
        )
        assertEquals(listOf("format:a2"), groups.first { it.category == FormatCategory.AUDIO }.customChoices.map { it.id })
    }
}
