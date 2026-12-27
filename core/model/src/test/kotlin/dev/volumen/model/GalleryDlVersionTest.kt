package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryDlVersionTest {
    @Test
    fun `compares versions numerically`() {
        assertTrue(GalleryDlVersion("1.32.22") > GalleryDlVersion("1.32.9"))
        assertTrue(GalleryDlVersion("1.33.0") > GalleryDlVersion("1.32.99"))
        assertEquals(0, GalleryDlVersion("1.32.22").compareTo(GalleryDlVersion("1.32.22")))
    }

    @Test
    fun `rejects unstable versions`() {
        assertNull(GalleryDlVersion.parseOrNull("1.32.22-dev"))
        assertNull(GalleryDlVersion.parseOrNull("v1.32.22"))
        assertNull(GalleryDlVersion.parseOrNull("nightly"))
    }

    @Test
    fun `rejects overlong numeric components and compares bounded values safely`() {
        assertNull(GalleryDlVersion.parseOrNull("1.32.1234567890"))
        assertFalse(runCatching { GalleryDlVersion("1.1234567890.0") }.isSuccess)
        assertTrue(GalleryDlVersion("1.32.999999999") > GalleryDlVersion("1.32.999999998"))
        assertEquals(0, GalleryDlVersion("1.32.000000001").compareTo(GalleryDlVersion("1.32.1")))
    }
}
