package dev.volumen.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.ResponseBody

internal const val MAX_METADATA_BYTES = 2L * 1024 * 1024

/** Streams a response body while enforcing a hard upper bound on its size. */
internal fun readUtf8Limited(
    input: InputStream,
    declaredLength: Long,
    maxBytes: Long = MAX_METADATA_BYTES,
): String {
    if (declaredLength > maxBytes) throw IOException("Response metadata is too large")
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    input.use { stream ->
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) throw IOException("Response metadata is too large")
            output.write(buffer, 0, count)
        }
    }
    return output.toByteArray().toString(Charsets.UTF_8)
}

internal fun ResponseBody.readUtf8Limited(maxBytes: Long = MAX_METADATA_BYTES): String =
    readUtf8Limited(byteStream(), contentLength(), maxBytes)
