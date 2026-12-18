package dev.volumen.data.downloads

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
}
