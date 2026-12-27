package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RuntimeReleaseTest {
    @Test
    fun `accepts official github release urls`() {
        val release = release()
        assertEquals("2026.12.12", release.version.raw)
        assertEquals("https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12", release.releasePageUrl)
    }

    @Test
    fun `rejects other hosts ports and paths for every asset url`() {
        val badAssetUrls = listOf(
            "https://example.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
            "https://github.com.evil.example/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
            "https://github.com/evil/yt-dlp/releases/download/2026.12.12/yt-dlp",
            "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.13/yt-dlp",
            "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp?x=1",
            "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp#frag",
            "https://user@github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
            "https://github.com:8443/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
            "http://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
            "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/other",
            "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp/extra",
        )
        badAssetUrls.forEach { url ->
            assertThrows(IllegalArgumentException::class.java) { release(assetUrl = url) }
            assertThrows(IllegalArgumentException::class.java) { release(checksumUrl = url) }
            assertThrows(IllegalArgumentException::class.java) { release(signatureUrl = url) }
        }
    }

    @Test
    fun `rejects unexpected checksum signature and release page urls`() {
        assertThrows(IllegalArgumentException::class.java) {
            release(checksumUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/SHA2-256SUMS.sig")
        }
        assertThrows(IllegalArgumentException::class.java) {
            release(signatureUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/SHA2-256SUMS")
        }
        assertThrows(IllegalArgumentException::class.java) {
            release(releasePageUrl = "https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.13")
        }
        assertThrows(IllegalArgumentException::class.java) {
            release(releasePageUrl = "https://example.com/yt-dlp/yt-dlp/releases/tag/2026.12.12")
        }
        assertThrows(IllegalArgumentException::class.java) {
            release(releasePageUrl = "https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12?x=1")
        }
    }

    private fun release(
        assetUrl: String = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
        checksumUrl: String = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/SHA2-256SUMS",
        signatureUrl: String = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/SHA2-256SUMS.sig",
        releasePageUrl: String = "https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12",
    ) = RuntimeRelease(
        version = RuntimeVersion("2026.12.12"),
        assetUrl = assetUrl,
        checksumUrl = checksumUrl,
        signatureUrl = signatureUrl,
        releasePageUrl = releasePageUrl,
    )
}
