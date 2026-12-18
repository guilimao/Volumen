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
import dev.volumen.data.images.ImageFormat
import dev.volumen.data.images.ImageSniffer
import dev.volumen.data.settings.SaveFolder
import dev.volumen.data.settings.SettingsRepository
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/** Publishes an app-private completed file into the shared Downloads collection. */
@Singleton
class MediaStorePublisher @Inject constructor(
    @ApplicationContext
    private val context: Context,
    private val settingsRepository: SettingsRepository,
) {
    suspend fun publish(source: File): Uri? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        require(source.isFile && source.length() > 0) { "Downloaded file is missing or empty" }
        val saveFolder = settingsRepository.settings.first().saveFolder
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishScoped(source, saveFolder)
        } else {
            publishLegacy(source, saveFolder)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishScoped(source: File, saveFolder: String): Uri? {
        val metadata = source.publishMetadata()
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/${mediaCategoryPath(saveFolder, metadata.category)}"
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val collectionName = "Downloads"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, metadata.displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, metadata.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values)
            ?: throw IOException("Could not create a $collectionName entry")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                FileInputStream(source).use { input -> input.copyTo(output) }
            } ?: throw IOException("Could not open the $collectionName entry")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun publishLegacy(source: File, saveFolder: String): Uri? {
        val metadata = source.publishMetadata()
        val relativePath = mediaCategoryPath(saveFolder, metadata.category)
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            relativePath,
        )
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create ${Environment.DIRECTORY_DOWNLOADS}/$relativePath")
        }
        val destination = uniqueDestination(directory, metadata.displayName)
        source.copyTo(destination, overwrite = false)
        MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath), arrayOf(metadata.mimeType), null)
        return Uri.fromFile(destination)
    }

    private fun uniqueDestination(directory: File, name: String): File {
        var candidate = File(directory, name)
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "")
        val suffix = if (extension.isBlank()) "" else ".$extension"
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base ($index)$suffix")
            index++
        }
        return candidate
    }

    private fun File.publishMetadata(): PublishMetadata {
        val imageFormat = ImageSniffer.detect(this)
        if (imageFormat != null) {
            return PublishMetadata(
                displayName = imageDisplayName(imageFormat),
                mimeType = imageFormat.mimeType,
                category = PublishCategory.IMAGES,
            )
        }
        val mimeType = mimeType()
        if (ImageFormat.fromExtension(extension) != null || mimeType.startsWith("image/")) {
            throw IOException("Downloaded image has an unsupported or invalid header")
        }
        return PublishMetadata(name, mimeType, category = categoryFor(mimeType))
    }

    private fun File.imageDisplayName(format: ImageFormat): String {
        val base = name.substringBeforeLast('.', name).ifBlank { "image" }
        return "$base.${format.extension}"
    }

    private fun File.mimeType(): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
            ?: "application/octet-stream"

    private data class PublishMetadata(
        val displayName: String,
        val mimeType: String,
        val category: PublishCategory,
    )
}

internal enum class PublishCategory(val directoryName: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGES("Images"),
}

internal fun mediaCategoryPath(saveFolder: String, category: PublishCategory): String =
    "${SaveFolder.normalize(saveFolder)}/${category.directoryName}"

internal fun categoryFor(mimeType: String): PublishCategory = when {
    mimeType.startsWith("image/") -> PublishCategory.IMAGES
    mimeType.startsWith("audio/") -> PublishCategory.AUDIO
    else -> PublishCategory.VIDEO
}
