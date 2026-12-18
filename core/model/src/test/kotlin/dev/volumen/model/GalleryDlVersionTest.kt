package dev.volumen.model

import org.junit.Assert.assertEquals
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
}
