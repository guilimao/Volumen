package dev.volumen.downloader

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle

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
        if (error != null) throw IllegalStateException(error)
        return bundle.getString(EngineProvider.KEY_RESULT)
            ?: throw IllegalStateException("Empty engine response")
    }
}
