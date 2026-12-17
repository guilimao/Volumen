package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadProgressTest {
    @Test
    fun `fraction is bounded and unknown totals stay unknown`() {
        assertEquals(0.5f, DownloadProgress("id", 50, 100).fraction!!, 0.001f)
        assertEquals(1f, DownloadProgress("id", 200, 100).fraction!!, 0.001f)
        assertNull(DownloadProgress("id", 50, null).fraction)
        assertNull(DownloadProgress("id", 50, 0).fraction)
    }

    @Test
    fun `gallery progress falls back to completed item count`() {
        assertEquals(0.5f, DownloadProgress("id", fragmentIndex = 1, fragmentCount = 2).fraction!!, 0.001f)
        assertEquals(1f, DownloadProgress("id", fragmentIndex = 3, fragmentCount = 3).fraction!!, 0.001f)
    }
}
