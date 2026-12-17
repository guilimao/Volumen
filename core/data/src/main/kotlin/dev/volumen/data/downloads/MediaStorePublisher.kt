package dev.volumen.data.downloads

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Publishes an app-private completed file into the shared Downloads collection. */
@Singleton
class MediaStorePublisher @Inject constructor(
    @ApplicationContext
    private val context: Context,
) {
    suspend fun publish(source: File): Uri? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        require(source.isFile && source.length() > 0) { "Downloaded file is missing or empty" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishScoped(source)
        } else {
            publishLegacy(source)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishScoped(source: File): Uri? {
        val mimeType = source.mimeType()
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Volumen")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create a Downloads entry")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                FileInputStream(source).use { input -> input.copyTo(output) }
            } ?: throw IOException("Could not open the Downloads entry")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun publishLegacy(source: File): Uri? {
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Volumen",
        )
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Could not create Downloads/Volumen")
        val destination = uniqueDestination(directory, source.name)
        source.copyTo(destination, overwrite = false)
        MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath), arrayOf(source.mimeType()), null)
        return Uri.fromFile(destination)
    }

    private fun uniqueDestination(directory: File, name: String): File {
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "")
        var candidate = File(directory, name)
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base ($index).$extension")
            index++
        }
        return candidate
    }

    private fun File.mimeType(): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
            ?: "application/octet-stream"
}
