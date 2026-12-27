package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaErrorMapperTest {
    @Test
    fun `maps common extraction failures to friendly messages`() {
        assertEquals(MediaErrorCode.NO_MEDIA, MediaErrorMapper.classify("no downloadable media"))
        assertEquals(MediaErrorCode.LOGIN_REQUIRED, MediaErrorMapper.classify("This video is private; sign in to view"))
        assertEquals(MediaErrorCode.RATE_LIMITED, MediaErrorMapper.classify("HTTP Error 429: Too Many Requests"))
        assertEquals(MediaErrorCode.NETWORK, MediaErrorMapper.classify("Failed to establish a new connection"))
        assertEquals(MediaErrorCode.DRM_UNSUPPORTED, MediaErrorMapper.classify("This content is DRM protected"))
    }

    @Test
    fun `keeps structured user facing errors`() {
        val error = MediaException(MediaErrorCode.ACCESS_DENIED, "平台拒绝了访问", "technical")
        assertEquals(error, MediaErrorMapper.fromThrowable(error))
        assertTrue(MediaErrorMapper.userMessage(MediaErrorCode.NO_MEDIA).contains("没有可下载"))
    }

    @Test
    fun `classifies status codes and regions without substring false positives`() {
        assertEquals(MediaErrorCode.ACCESS_DENIED, MediaErrorMapper.classify("HTTP Error 403: Forbidden"))
        assertEquals(MediaErrorCode.ACCESS_DENIED, MediaErrorMapper.classify("401 Unauthorized"))
        assertEquals(MediaErrorCode.NOT_FOUND, MediaErrorMapper.classify("HTTP Error 404: Not Found"))
        assertEquals(MediaErrorCode.GEO_RESTRICTED, MediaErrorMapper.classify("This video is not available in your region"))
        assertEquals(MediaErrorCode.TIMEOUT, MediaErrorMapper.classify("Read timed out"))
        assertEquals(MediaErrorCode.EXTRACTION_FAILED, MediaErrorMapper.classify("video id 14029 failed"))
        assertEquals(MediaErrorCode.EXTRACTION_FAILED, MediaErrorMapper.classify("channel george uploaded a drum cover"))
    }

    @Test
    fun `redacts url credentials query tokens and fragments from raw errors`() {
        val raw = "ERROR: unable to fetch https://alice:secret@example.com/video/1?token=abc123#frag-9\nsecond line"
        val mapped = MediaErrorMapper.fromThrowable(IllegalStateException(raw))

        assertEquals(MediaErrorCode.EXTRACTION_FAILED, mapped.code)
        val details = mapped.details.orEmpty()
        assertTrue(details.contains("https://<redacted>@example.com/video/1?<redacted>#<redacted>"))
        assertFalse(details.contains("secret"))
        assertFalse(details.contains("abc123"))
        assertFalse(details.contains("frag-9"))
        assertFalse(mapped.message.contains("secret"))
        assertFalse(mapped.message.contains("abc123"))
        assertFalse(mapped.message.contains("frag-9"))
        assertTrue(mapped.message.startsWith("ERROR: unable to fetch https://<redacted>@example.com/video/1"))
    }

    @Test
    fun `redaction handles uppercase schemes and token only urls`() {
        assertEquals(
            "GET HTTPS://Example.com/a?<redacted>",
            MediaErrorMapper.redactSensitive("GET HTTPS://Example.com/a?x=1"),
        )
        assertEquals(
            "https://example.com/path#<redacted>",
            MediaErrorMapper.redactSensitive("https://example.com/path#section"),
        )
        assertEquals(
            "https://example.com/path@not-userinfo",
            MediaErrorMapper.redactSensitive("https://example.com/path@not-userinfo"),
        )
    }
}
