package dev.volumen.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubReleaseParserTest {
    private val parser = GitHubReleaseParser()

    @Test
    fun `parses the official stable release`() {
        val release = parser.parse(validResponse())
        assertEquals("2026.12.12", release.version.raw)
        assertEquals("a".repeat(64), release.sha256)
        assertEquals(3_072_000L, release.sizeBytes)
        assertEquals("https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12", release.releasePageUrl)
    }

    @Test
    fun `accepts missing optional digest but not invalid URLs`() {
        assertNull(parser.parse(validResponse(includeDigest = false)).sha256)
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(validResponse().replace("github.com/yt-dlp", "example.com/yt-dlp"))
        }
    }

    @Test
    fun `rejects pre-releases`() {
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(validResponse().replace("\"prerelease\": false", "\"prerelease\": true"))
        }
    }

    private fun validResponse(includeDigest: Boolean = true): String {
        val digest = if (includeDigest) ",\"digest\":\"sha256:${"a".repeat(64)}\"" else ""
        return """
            {
              "tag_name": "2026.12.12",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-12T10:00:00Z",
              "assets": [
                {
                  "name": "yt-dlp",
                  "browser_download_url": "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp",
                  "size": 3072000$digest
                },
                {
                  "name": "SHA2-256SUMS",
                  "browser_download_url": "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/SHA2-256SUMS",
                  "size": 1595
                },
                {
                  "name": "SHA2-256SUMS.sig",
                  "browser_download_url": "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/SHA2-256SUMS.sig",
                  "size": 566
                }
              ]
            }
        """.trimIndent()
    }
}
