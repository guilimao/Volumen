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
import dev.volumen.model.MediaKind
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A file that was atomically moved into the shared Downloads collection. */
data class PublishedMedia(
    val uri: Uri,
    val displayName: String,
)

/** Publishes an app-private completed file into the shared Downloads collection. */
@Singleton
class MediaStorePublisher @Inject constructor(
    @ApplicationContext
    private val context: Context,
) {
    suspend fun publish(
        source: File,
        saveFolder: String,
        preferredKind: MediaKind? = null,
    ): PublishedMedia = withContext(Dispatchers.IO) {
        require(source.isFile && source.length() > 0) { "Downloaded file is missing or empty" }
        val normalizedFolder = SaveFolder.normalize(saveFolder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishScoped(source, normalizedFolder, preferredKind)
        } else {
            publishLegacy(source, normalizedFolder, preferredKind)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishScoped(source: File, saveFolder: String, preferredKind: MediaKind?): PublishedMedia {
        val metadata = source.publishMetadata(preferredKind)
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/${mediaCategoryPath(saveFolder, metadata.category)}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, metadata.displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, metadata.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create a Downloads entry")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                FileInputStream(source).use { input -> input.copyTo(output) }
            } ?: throw IOException("Could not open the Downloads entry")
            val completed = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            if (resolver.update(uri, completed, null, null) <= 0) {
                throw IOException("Could not finalize the Downloads entry")
            }
            val finalName = queryDisplayName(uri) ?: metadata.displayName
            return PublishedMedia(uri, finalName)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf(String::isNotBlank) else null
        }
    }.getOrNull()

    private fun publishLegacy(source: File, saveFolder: String, preferredKind: MediaKind?): PublishedMedia {
        val metadata = source.publishMetadata(preferredKind)
        val relativePath = mediaCategoryPath(saveFolder, metadata.category)
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            relativePath,
        )
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create ${Environment.DIRECTORY_DOWNLOADS}/$relativePath")
        }
        val temp = File.createTempFile(".volumen-publish-", ".tmp", directory)
        var reserved: File? = null
        try {
            source.copyTo(temp, overwrite = true)
            val destination = reserveUniqueDestination(directory, metadata.displayName)
            reserved = destination
            try {
                Files.move(
                    temp.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(destination.absolutePath),
                arrayOf(metadata.mimeType),
                null,
            )
            return PublishedMedia(Uri.fromFile(destination), destination.name)
        } catch (error: Exception) {
            runCatching { temp.delete() }
            reserved?.let { file -> runCatching { file.delete() } }
            throw error
        }
    }

    /** Reserves the final name atomically so concurrent publishers never overwrite each other. */
    private fun reserveUniqueDestination(directory: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot + 1) else ""
        val suffix = if (extension.isBlank()) "" else ".$extension"
        var index = 0
        while (true) {
            val candidate = File(directory, if (index == 0) name else "$base ($index)$suffix")
            if (candidate.createNewFile()) return candidate
            index++
        }
    }

    private fun File.publishMetadata(preferredKind: MediaKind?): PublishMetadata {
        val imageFormat = ImageSniffer.detect(this)
        if (imageFormat != null) {
            return PublishMetadata(
                displayName = imageDisplayName(imageFormat),
                mimeType = imageFormat.mimeType,
                category = PublishCategory.IMAGES,
            )
        }
        val extension = extension.lowercase()
        val baseMimeType = rawMimeType(extension)
        if (ImageFormat.fromExtension(extension) != null || baseMimeType.startsWith("image/")) {
            throw IOException("Downloaded image has an unsupported or invalid header")
        }
        val mimeType = resolvedMimeType(extension, baseMimeType, preferredKind)
        return PublishMetadata(name, mimeType, categoryFor(mimeType, preferredKind))
    }

    private fun File.imageDisplayName(format: ImageFormat): String {
        val base = name.substringBeforeLast('.', name).ifBlank { "image" }
        return "$base.${format.extension}"
    }

    private fun File.rawMimeType(extension: String): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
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

internal fun categoryFor(mimeType: String, preferredKind: MediaKind? = null): PublishCategory = when {
    mimeType.startsWith("image/") -> PublishCategory.IMAGES
    preferredKind == MediaKind.AUDIO -> PublishCategory.AUDIO
    preferredKind == MediaKind.IMAGE || preferredKind == MediaKind.GIF -> PublishCategory.IMAGES
    preferredKind == MediaKind.VIDEO -> PublishCategory.VIDEO
    mimeType.startsWith("audio/") -> PublishCategory.AUDIO
    else -> PublishCategory.VIDEO
}

/** Audio-only downloads keep an audio MIME type even when the container is also used for video. */
internal fun resolvedMimeType(extension: String, baseMimeType: String, preferredKind: MediaKind?): String {
    if (preferredKind != MediaKind.AUDIO) return baseMimeType
    return when (extension.lowercase()) {
        "webm", "weba" -> "audio/webm"
        "mp4", "m4a", "m4b" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "mka", "mkv" -> "audio/x-matroska"
        "3gp" -> "audio/3gpp"
        else -> when {
            baseMimeType.startsWith("audio/") -> baseMimeType
            baseMimeType.startsWith("video/") -> "audio/" + baseMimeType.removePrefix("video/")
            extension.isNotBlank() -> "audio/$extension"
            else -> "audio/mpeg"
        }
    }
}
