package dev.volumen.network

import dev.volumen.model.GalleryDlRelease
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

interface GalleryDlReleaseSource {
    suspend fun fetchLatest(): GalleryDlRelease
}

@Singleton
class PypiGalleryDlReleaseSource @Inject constructor(
    private val client: OkHttpClient,
    private val parser: GalleryDlReleaseParser,
) : GalleryDlReleaseSource {
    override suspend fun fetchLatest(): GalleryDlRelease = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://pypi.org/pypi/gallery-dl/json")
            .header("Accept", "application/json")
            .header("User-Agent", "Volumen-Android/1.0 (+https://pypi.org/project/gallery-dl/)")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("PyPI returned HTTP ${response.code}; please try again later")
            }
            val body = response.body ?: throw IOException("PyPI returned an empty response")
            require(body.contentLength() <= MAX_METADATA_BYTES) { "PyPI metadata is too large" }
            val text = body.string()
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_METADATA_BYTES) {
                "PyPI metadata is too large"
            }
            parser.parse(text)
        }
    }

    companion object {
        private const val MAX_METADATA_BYTES = 2L * 1024 * 1024
    }
}
