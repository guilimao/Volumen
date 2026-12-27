package dev.volumen.data.downloads

import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaStorePublisherTest {
    @Test
    fun `all media categories use the configured Downloads folder`() {
        assertEquals("Media/Video", mediaCategoryPath("Media", PublishCategory.VIDEO))
        assertEquals("Media/Audio", mediaCategoryPath("Media", PublishCategory.AUDIO))
        assertEquals("Media/Images", mediaCategoryPath("Media", PublishCategory.IMAGES))
        assertEquals("Volumen/Images", mediaCategoryPath(" Volumen ", PublishCategory.IMAGES))
    }

    @Test
    fun `mime types select the matching media category`() {
        assertEquals(PublishCategory.VIDEO, categoryFor("video/mp4"))
        assertEquals(PublishCategory.AUDIO, categoryFor("audio/mp4"))
        assertEquals(PublishCategory.IMAGES, categoryFor("image/png"))
        assertEquals(PublishCategory.VIDEO, categoryFor("application/octet-stream"))
    }

    @Test
    fun `audio only webm downloads use audio mime and audio category`() {
        assertEquals("audio/webm", resolvedMimeType("webm", "video/webm", MediaKind.AUDIO))
        assertEquals(PublishCategory.AUDIO, categoryFor("audio/webm", MediaKind.AUDIO))
        assertEquals(PublishCategory.AUDIO, categoryFor("video/webm", MediaKind.AUDIO))
    }

    @Test
    fun `preferred kind selects category while null keeps mime detection`() {
        assertEquals("audio/mp4", resolvedMimeType("m4a", "audio/mp4", MediaKind.AUDIO))
        assertEquals("audio/ogg", resolvedMimeType("opus", "audio/ogg", MediaKind.AUDIO))
        assertEquals("audio/mpeg", resolvedMimeType("mp3", "application/octet-stream", MediaKind.AUDIO))
        assertEquals("video/webm", resolvedMimeType("webm", "video/webm", MediaKind.VIDEO))
        assertEquals("video/webm", resolvedMimeType("webm", "video/webm", null))
        assertEquals(PublishCategory.VIDEO, categoryFor("video/webm", MediaKind.VIDEO))
        assertEquals(PublishCategory.IMAGES, categoryFor("image/png", MediaKind.IMAGE))
        assertEquals(PublishCategory.AUDIO, categoryFor("audio/mpeg"))
    }
}
