package dev.volumen.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.volumen.android.ui.download.DownloadViewModel
import dev.volumen.android.ui.download.extractUrlFromText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedUrlTest {
    @Test
    fun extractsFirstUrlFromSharedText() {
        assertEquals(
            "https://example.com/watch?v=1",
            extractUrlFromText("Check this out https://example.com/watch?v=1"),
        )
        assertEquals(
            "https://example.com/a",
            extractUrlFromText("标题 https://example.com/a，不错"),
        )
        assertEquals(
            "https://example.com/a",
            extractUrlFromText("See (https://example.com/a)."),
        )
        assertEquals(
            "https://example.com/a",
            extractUrlFromText("  https://example.com/a  "),
        )
    }

    @Test
    fun acceptsUppercaseSchemeAndIdnHosts() {
        assertEquals("HTTPS://Example.com/Path", extractUrlFromText("HTTPS://Example.com/Path"))
        assertEquals("https://例子.测试/路径", extractUrlFromText("https://例子.测试/路径"))
        assertTrue(DownloadViewModel.isSupportedUrl("HTTP://example.com"))
    }

    @Test
    fun rejectsNonHttpUrlsAndPlainText() {
        assertNull(extractUrlFromText(""))
        assertNull(extractUrlFromText("example.com/watch"))
        assertNull(extractUrlFromText("ftp://example.com/file"))
        assertNull(extractUrlFromText("file:///sdcard/Download/a.mp4"))
        assertNull(extractUrlFromText("just some text without a link"))
        assertNull(extractUrlFromText("https://"))
        assertFalse(DownloadViewModel.isSupportedUrl("javascript:alert(1)"))
    }
}
