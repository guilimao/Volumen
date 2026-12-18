package dev.volumen.network

import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request

@Singleton
class RuntimeAssetDownloader @Inject constructor(
    private val client: OkHttpClient,
) {
    /** Emits cumulative downloaded bytes. The caller owns and always deletes [destination]. */
    fun download(
        url: String,
        destination: File,
        expectedBytes: Long? = null,
        maxBytes: Long = MAX_RUNTIME_BYTES,
        userAgent: String = GitHubReleaseSource.USER_AGENT,
    ): Flow<Long> = flow {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", userAgent)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Runtime download returned HTTP ${response.code}")
            val body = response.body ?: throw IOException("Runtime download returned an empty body")
            val expectedLength = body.contentLength().takeIf { it >= 0 } ?: expectedBytes
            require(expectedLength == null || expectedLength <= maxBytes) { "Download exceeds the size limit" }
            destination.outputStream().use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var downloaded = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > maxBytes) throw IOException("Download exceeds the size limit")
                        output.write(buffer, 0, count)
                        emit(downloaded)
                    }
                    output.fd.sync()
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val MAX_RUNTIME_BYTES = 64L * 1024 * 1024
        const val MAX_VERIFICATION_BYTES = 2L * 1024 * 1024
    }
}
