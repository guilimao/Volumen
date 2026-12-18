package dev.volumen.model

import org.junit.Assert.assertEquals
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
}
