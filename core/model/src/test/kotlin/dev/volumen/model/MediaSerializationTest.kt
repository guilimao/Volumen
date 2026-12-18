package dev.volumen.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaSerializationTest {
    @Test
    fun `decodes yt-dlp floating point bitrate`() {
        val info = Json.decodeFromString(MediaInfo.serializer(), MEDIA_JSON)
        val format = info.formats.single()
        assertEquals("hls-590", format.formatId)
        assertEquals(590.864, format.bitrate!!, 0.001)
        assertEquals(568, format.height)
        assertEquals("568p", format.resolution)
        assertNull(format.sizeBytes)
    }

    @Test
    fun `decodes direct GIF metadata`() {
        val info = Json.decodeFromString(MediaInfo.serializer(), DIRECT_GIF_JSON)
        assertEquals(MediaKind.GIF, info.kind)
        assertEquals("https://example.com/animation.gif", info.directUrl)
        assertEquals("gif", info.extension)
        assertEquals("animation.gif", info.items.single().url.substringAfterLast('/'))
    }

    @Test
    fun `decodes gallery-dl items`() {
        val info = Json.decodeFromString(MediaInfo.serializer(), GALLERY_JSON)
        assertEquals(MediaKind.GALLERY, info.kind)
        assertEquals("gallery-dl", info.engine)
        assertEquals(2, info.items.size)
        assertEquals("png", info.items[1].extension)
    }

    private companion object {
        val MEDIA_JSON = """
            {
              "id": "sample",
              "title": "Sample",
              "webpage_url": "https://example.com/watch",
              "extractor": "generic",
              "uploader": null,
              "thumbnail": null,
              "duration": 12.5,
              "is_live": false,
              "formats": [{
                "format_id": "hls-590",
                "extension": "mp4",
                "width": 320,
                "height": 568,
                "fps": null,
                "video_codec": "avc1.4d401e",
                "audio_codec": "none",
                "size_bytes": null,
                "bitrate": 590.864,
                "note": null,
                "protocol": "m3u8_native",
                "resolution": "568p"
              }]
            }
        """.trimIndent()

        val DIRECT_GIF_JSON = """
            {
              "id": "gif",
              "title": "Animation",
              "webpage_url": "https://example.com/animation.gif",
              "kind": "GIF",
              "direct_url": "https://example.com/animation.gif",
              "extension": "gif",
              "engine": "yt-dlp",
              "items": [{
                "id": "gif",
                "url": "https://example.com/animation.gif",
                "extension": "gif",
                "size_bytes": 1234
              }],
              "formats": []
            }
        """.trimIndent()

        val GALLERY_JSON = """
            {
              "id": "1",
              "title": "Gallery",
              "webpage_url": "https://example.com/gallery",
              "kind": "GALLERY",
              "engine": "gallery-dl",
              "items": [
                {"id": "1", "url": "https://example.com/a.png", "extension": "png"},
                {"id": "2", "url": "https://example.com/b.png", "extension": "png"}
              ],
              "formats": []
            }
        """.trimIndent()
    }
}
