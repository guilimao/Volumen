package dev.volumen.network

import dev.volumen.model.RuntimeRelease
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

@Singleton
class GitHubReleaseSource @Inject constructor(
    private val client: OkHttpClient,
    private val parser: GitHubReleaseParser,
) {
    suspend fun fetchLatest(): RuntimeRelease = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2026-03-10")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub returned HTTP ${response.code}; please try again later")
            }
            val body = response.body?.readUtf8Limited() ?: throw IOException("GitHub returned an empty response")
            parser.parse(body)
        }
    }

    companion object {
        const val USER_AGENT = "Volumen-Android/1.0 (+https://github.com/yt-dlp/yt-dlp)"
    }
}
