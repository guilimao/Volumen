package dev.volumen.android.ui.library

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Copies picked clips into an app-owned cache directory before handing them to the NLE. */
internal object MediaClipImporter {
    private const val TAG = "MediaClipImporter"
    private const val IMPORT_DIRECTORY = "nle-import"
    private const val MAX_IMPORT_BYTES = 2L * 1024 * 1024 * 1024
    private const val MIN_FREE_BYTES = 32L * 1024 * 1024
    private val SAFE_EXTENSION = Regex("[a-z0-9]{1,8}")

    suspend fun import(context: Context, uris: List<Uri>): List<NleMediaSource> = withContext(Dispatchers.IO) {
        buildList {
            for (uri in uris) {
                currentCoroutineContext().ensureActive()
                importOne(context, uri)?.let(::add)
            }
        }
    }

    fun cleanup(context: Context) {
        runCatching { importDirectory(context).deleteRecursively() }
    }

    private suspend fun importOne(context: Context, uri: Uri): NleMediaSource? {
        var destination: File? = null
        return try {
            val name = queryDisplayName(context, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "media_clip"
            val mimeType = resolveMimeType(context, uri, name)
            val directory = importDirectory(context)
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw IOException("Unable to create NLE import directory")
            }
            val file = File(directory, "${UUID.randomUUID()}.${safeExtension(name, uri, mimeType)}")
            destination = file
            copyToCache(context, uri, file)
            currentCoroutineContext().ensureActive()
            val metadata = readMetadata(file)
            currentCoroutineContext().ensureActive()
            NleMediaSource(
                id = UUID.randomUUID().toString(),
                name = name,
                uri = Uri.fromFile(file).toString(),
                mime = mimeType,
                durationMs = metadata.durationMs,
                width = metadata.width,
                height = metadata.height,
                hasVideo = metadata.hasVideo,
                hasAudio = metadata.hasAudio,
                channelCount = metadata.channelCount,
            )
        } catch (cancelled: CancellationException) {
            destination?.delete()
            throw cancelled
        } catch (error: Exception) {
            destination?.delete()
            Log.w(TAG, "Skipping media URI $uri", error)
            null
        }
    }

    private suspend fun copyToCache(context: Context, uri: Uri, destination: File) {
        currentCoroutineContext().ensureActive()
        val knownSize = queryContentSize(context, uri)
        if (knownSize != null && knownSize > MAX_IMPORT_BYTES) {
            throw IOException("Media file is too large to import")
        }
        if (knownSize != null) {
            val usableSpace = destination.parentFile?.usableSpace ?: Long.MAX_VALUE
            if (usableSpace < knownSize + MIN_FREE_BYTES) {
                throw IOException("Not enough free space to import media")
            }
        }
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open media URI")
        var totalBytes = 0L
        input.use { source ->
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = source.read(buffer)
                    if (count < 0) break
                    totalBytes += count
                    if (totalBytes > MAX_IMPORT_BYTES) {
                        throw IOException("Media file is too large to import")
                    }
                    output.write(buffer, 0, count)
                }
            }
        }
        if (!destination.isFile || destination.length() <= 0L) {
            throw IOException("Media URI produced an empty file")
        }
    }

    private fun queryContentSize(context: Context, uri: Uri): Long? {
        val fromColumns = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index)
            }
        }.getOrNull()
        if (fromColumns != null && fromColumns >= 0L) return fromColumns
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length.takeIf { it >= 0L }
            }
        }.getOrNull()
    }

    private fun readMetadata(file: File): ClipMetadata {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: 0L
            if (durationMs <= 0L) throw IOException("Media duration is not positive")

            val encodedWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val encodedHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val swapDimensions = rotation % 180 != 0
            val tracks = detectTracks(file)
            if (!tracks.hasVideo && !tracks.hasAudio) throw IOException("Media has no audio or video track")

            return ClipMetadata(
                durationMs = durationMs,
                width = if (swapDimensions) encodedHeight else encodedWidth,
                height = if (swapDimensions) encodedWidth else encodedHeight,
                hasVideo = tracks.hasVideo,
                hasAudio = tracks.hasAudio,
                channelCount = tracks.channelCount,
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun detectTracks(file: File): TrackInfo {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasVideo = false
            var hasAudio = false
            var channelCount = 0
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME)
                when {
                    mime?.startsWith("video/", ignoreCase = true) == true -> hasVideo = true
                    mime?.startsWith("audio/", ignoreCase = true) == true -> {
                        if (!hasAudio) {
                            channelCount = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                                .getOrDefault(0)
                                .coerceAtLeast(0)
                        }
                        hasAudio = true
                    }
                }
                if (hasVideo && hasAudio) break
            }
            TrackInfo(hasVideo, hasAudio, channelCount)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (_: Exception) {
        null
    }

    private fun resolveMimeType(context: Context, uri: Uri, name: String): String {
        val providedType = try {
            context.contentResolver.getType(uri)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
        if (providedType != null) return providedType

        val extension = name.substringAfterLast('.', "")
            .ifEmpty { uri.lastPathSegment.orEmpty().substringAfterLast('.', "") }
            .lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    private fun safeExtension(name: String, uri: Uri, mimeType: String): String {
        val nameExtension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            .takeIf { it.matches(SAFE_EXTENSION) }
        val uriExtension = uri.lastPathSegment.orEmpty().substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.matches(SAFE_EXTENSION) }
        val mimeExtension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.matches(SAFE_EXTENSION) }
        return nameExtension ?: uriExtension ?: mimeExtension ?: "bin"
    }

    private fun importDirectory(context: Context): File = File(context.cacheDir, IMPORT_DIRECTORY)

    private data class ClipMetadata(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val channelCount: Int,
    )

    private data class TrackInfo(
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val channelCount: Int,
    )
}
