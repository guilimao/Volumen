package dev.volumen.network

import dev.volumen.model.GalleryDlTrustModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GalleryDlReleaseParserTest {
    private val parser = GalleryDlReleaseParser()

    @Test
    fun `parses the official pure Python wheel`() {
        val release = parser.parse(validResponse())
        assertEquals("1.32.22", release.version.raw)
        assertEquals("f174599733cb80aa579efc14304850de9b1704f217b220b52bbd34f9d5187655", release.sha256)
        assertEquals(963_745L, release.sizeBytes)
        assertEquals(GalleryDlTrustModel.OFFICIAL_PYPI_UNSIGNED_SHA256, release.trustModel)
        assertEquals("https://pypi.org/project/gallery-dl/1.32.22/", release.releasePageUrl)
    }

    @Test
    fun `rejects yanked wheels`() {
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(validResponse().replace("\"yanked\": false", "\"yanked\": true"))
        }
    }

    @Test
    fun `rejects non-official artifact URLs`() {
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(validResponse().replace("files.pythonhosted.org", "example.com"))
        }
    }

    @Test
    fun `rejects invalid checksums`() {
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(validResponse().replace("f174599733cb80aa579efc14304850de9b1704f217b220b52bbd34f9d5187655", "bad"))
        }
    }

    @Test
    fun `rejects non GPL releases`() {
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(validResponse().replace("GPL-2.0-only", "MIT"))
        }
    }

    private fun validResponse() = """
        {
          "info": {
            "name": "gallery-dl",
            "version": "1.32.22",
            "license_expression": null,
            "license": "GPL-2.0-only"
          },
          "urls": [
            {
              "filename": "gallery_dl-1.32.22-py3-none-any.whl",
              "packagetype": "bdist_wheel",
              "yanked": false,
              "size": 963745,
              "upload_time_iso_8601": "2026-12-04T17:39:13.980816Z",
              "url": "https://files.pythonhosted.org/packages/9a/17/a923cb2070245a450d306b17918d5e6ba8d152c3edb7a2855d34cae6e5d3/gallery_dl-1.32.22-py3-none-any.whl",
              "digests": {
                "sha256": "f174599733cb80aa579efc14304850de9b1704f217b220b52bbd34f9d5187655"
              }
            }
          ]
        }
    """.trimIndent()
}
