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
        assertNull(format.sizeBytes)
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
                "protocol": "m3u8_native"
              }]
            }
        """.trimIndent()
    }
}
