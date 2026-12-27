package dev.volumen.android.ui.library

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.downloads.MediaScanSummary
import dev.volumen.data.downloads.ScannedMediaFile
import dev.volumen.data.downloads.mediaKindForScan
import dev.volumen.data.settings.SaveFolder
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Enumerates metadata only: no FFmpeg, thumbnails, descriptors, or per-file ContentResolver calls. */
@Singleton
class MediaLibraryScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DownloadRepository,
) {
    suspend fun scan(
        saveFolder: String,
        onProgress: (MediaScanProgress) -> Unit,
    ): MediaScanSummary = withContext(Dispatchers.IO) {
        val folder = SaveFolder.normalize(saveFolder)
        onProgress(MediaScanProgress(MediaScanPhase.ENUMERATING))
        val files = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryDownloads(folder, onProgress)
        } else {
            walkDownloads(folder, onProgress)
        }
        onProgress(MediaScanProgress(MediaScanPhase.WRITING, files.size, files.size))
        repository.applyMediaScan(folder, files)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun queryDownloads(
        saveFolder: String,
        onProgress: (MediaScanProgress) -> Unit,
    ): List<ScannedMediaFile> {
        val prefix = "${Environment.DIRECTORY_DOWNLOADS}/$saveFolder/"
        // Downloads exposes app-owned rows; the media collections expose other files under scoped
        // access (Android 14+ may grant only a user-selected subset). The numeric MediaStore id is
        // shared by all these views, so duplicate rows are collapsed by id below.
        val collections = listOf(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '!' " +
            "AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
        )
        val files = LinkedHashMap<Long, ScannedMediaFile>()
        var total = 0
        var scanned = 0
        var readableCollections = 0
        for (collection in collections) {
            currentCoroutineContext().ensureActive()
            try {
                val cursor = context.contentResolver.query(
                    collection,
                    projection,
                    selection,
                    arrayOf(escapeLike(prefix) + "%"),
                    "${MediaStore.MediaColumns.DATE_ADDED} ASC, ${MediaStore.MediaColumns._ID} ASC",
                ) ?: continue
                cursor.use {
                    readableCollections++
                    total += it.count
                    val idColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modifiedColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val mimeColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    while (it.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val name = it.getString(nameColumn).orEmpty()
                        val mime = it.getString(mimeColumn)
                        val kind = mediaKindForScan(name, mime) ?: continue
                        val id = it.getLong(idColumn)
                        val uri = ContentUris.withAppendedId(collection, id).toString()
                        if (id !in files) {
                            files[id] = ScannedMediaFile(
                                uri = uri,
                                name = name,
                                sizeBytes = if (it.isNull(sizeColumn)) 0L else it.getLong(sizeColumn),
                                modifiedAtEpochMs = if (it.isNull(modifiedColumn)) 0L else it.getLong(modifiedColumn) * 1_000L,
                                mimeType = mime.orEmpty(),
                                mediaKind = kind,
                            )
                        }
                        scanned++
                        if (scanned % PROGRESS_INTERVAL == 0) {
                            onProgress(MediaScanProgress(MediaScanPhase.ENUMERATING, scanned, total))
                        }
                    }
                }
            } catch (denied: SecurityException) {
                // Partial media access (or an OEM provider) can deny one collection; keep going.
            }
        }
        if (readableCollections == 0) throw IllegalStateException("无法读取系统媒体库")
        onProgress(MediaScanProgress(MediaScanPhase.ENUMERATING, scanned, total))
        return files.values.toList()
    }

    private suspend fun walkDownloads(
        saveFolder: String,
        onProgress: (MediaScanProgress) -> Unit,
    ): List<ScannedMediaFile> {
        val root = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            saveFolder,
        )
        if (!root.isDirectory) return emptyList()
        val files = ArrayList<ScannedMediaFile>()
        var scanned = 0
        for (file in root.walkTopDown()) {
            currentCoroutineContext().ensureActive()
            if (!file.isFile) continue
            val mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(file.extension.lowercase())
                .orEmpty()
            val kind = mediaKindForScan(file.name, mime) ?: continue
            files += ScannedMediaFile(
                uri = file.toURI().toString(),
                name = file.name,
                sizeBytes = file.length(),
                modifiedAtEpochMs = file.lastModified(),
                mimeType = mime,
                mediaKind = kind,
            )
            scanned++
            if (scanned % PROGRESS_INTERVAL == 0) {
                onProgress(MediaScanProgress(MediaScanPhase.ENUMERATING, scanned))
            }
        }
        onProgress(MediaScanProgress(MediaScanPhase.ENUMERATING, scanned))
        return files
    }

    private fun escapeLike(value: String): String = buildString(value.length) {
        value.forEach { character ->
            when (character) {
                '!', '%', '_' -> append('!')
            }
            append(character)
        }
    }

    private companion object {
        const val PROGRESS_INTERVAL = 32
    }
}
