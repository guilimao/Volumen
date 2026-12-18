package dev.volumen.downloader

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import dev.volumen.model.MediaErrorCode
import dev.volumen.model.MediaErrorMapper
import dev.volumen.model.MediaException

internal class EngineContentClient(private val context: Context) {
    private val authority = "${context.packageName}${EngineProvider.AUTHORITY_SUFFIX}"
    private val uri: Uri = Uri.Builder()
        .scheme(ContentResolver.SCHEME_CONTENT)
        .authority(authority)
        .build()

    fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle =
        context.contentResolver.call(uri, method, arg, extras)
            ?: throw IllegalStateException("Engine provider is unavailable")

    fun requirePayload(bundle: Bundle): String {
        val error = bundle.getString(EngineProvider.KEY_ERROR)
        if (error != null) {
            val code = bundle.getString(EngineProvider.KEY_ERROR_CODE)
                ?.let { value -> runCatching { MediaErrorCode.valueOf(value) }.getOrNull() }
                ?: MediaErrorMapper.classify(error)
            throw MediaException(code, error, bundle.getString(EngineProvider.KEY_ERROR_DETAILS))
        }
        return bundle.getString(EngineProvider.KEY_RESULT)
            ?: throw IllegalStateException("Empty engine response")
    }
}
