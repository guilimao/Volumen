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
            parser.parse(body.readUtf8Limited())
        }
    }
}
