package dev.volumen.android.ui.library

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.volumen.data.settings.SaveFolder
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LibraryMediaInfo(
    val output: DownloadOutput,
    val kind: MediaKind,
    val exists: Boolean,
)

internal fun DownloadTask.withLegacyOutput(): DownloadTask {
    if (outputs.isNotEmpty()) return this
    val legacyName = outputName?.takeIf { it.isNotBlank() }
        ?: outputUri?.takeIf { it.isNotBlank() }
            ?.let { Uri.parse(it).lastPathSegment?.takeIf { name -> name.isNotBlank() } }
    val name = legacyName ?: request.title.takeIf { it.isNotBlank() } ?: "媒体文件"
    return copy(outputs = listOf(DownloadOutput(name = name, uri = outputUri.orEmpty())))
}

internal object LibraryMediaResolver {
    private const val CACHE_LIMIT = 256

    // Access-ordered LRU so repaired URIs cannot grow without bound over a long session.
    private val resolvedOutputs = object : LinkedHashMap<String, DownloadOutput>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DownloadOutput>?): Boolean =
            size > CACHE_LIMIT
    }

    suspend fun resolveTask(
        context: Context,
        task: DownloadTask,
        saveFolder: String? = null,
    ): DownloadTask = withContext(Dispatchers.IO) {
        val outputs = task.outputs.map { output -> resolveOutput(context, output, saveFolder) }
        val first = outputs.firstOrNull()
        task.copy(
            outputName = first?.name ?: task.outputName,
            outputUri = first?.uri ?: task.outputUri,
            outputs = outputs,
        )
    }

    suspend fun resolveOutput(
        context: Context,
        output: DownloadOutput,
        saveFolder: String? = null,
    ): DownloadOutput = withContext(Dispatchers.IO) {
        val key = "${saveFolder.orEmpty()}\n${output.name}\n${output.uri}"
        synchronized(resolvedOutputs) { resolvedOutputs[key] }?.let { cached ->
            if (isReadable(context, cached.uri)) return@withContext cached
            synchronized(resolvedOutputs) { resolvedOutputs.remove(key) }
        }
        if (output.uri.isNotBlank() && isReadable(context, output.uri)) {
            return@withContext output
        }
        val repaired = findByFileName(context, output.name, saveFolder)
            ?.takeIf { isReadable(context, it) }
            ?: return@withContext output
        val resolved = output.copy(uri = repaired)
        synchronized(resolvedOutputs) { resolvedOutputs[key] = resolved }
        resolved
    }

    suspend fun inspect(
        context: Context,
        task: DownloadTask,
        output: DownloadOutput,
        saveFolder: String? = null,
    ): LibraryMediaInfo = withContext(Dispatchers.IO) {
        val resolved = resolveOutput(context, output, saveFolder)
        LibraryMediaInfo(
            output = resolved,
            kind = resolveMediaKind(context, task, resolved),
            exists = resolved.uri.isNotBlank() && isReadable(context, resolved.uri),
        )
    }

    /** Pure, main-thread-safe kind lookup used by UI; avoids ContentResolver calls on the main thread. */
    @Suppress("UNUSED_PARAMETER")
    fun mediaKind(context: Context, task: DownloadTask, output: DownloadOutput): MediaKind =
        mediaKindFromOutput(task, output)

    private fun resolveMediaKind(context: Context, task: DownloadTask, output: DownloadOutput): MediaKind {
        val mime = output.uri.takeIf { it.isNotBlank() }
            ?.let { runCatching { context.contentResolver.getType(Uri.parse(it)) }.getOrNull() }
        kindFromMime(mime)?.let { return it }
        return mediaKindFromOutput(task, output)
    }

    private fun mediaKindFromOutput(task: DownloadTask, output: DownloadOutput): MediaKind {
        kindFromExtension(output.name.substringAfterLast('.', "").lowercase())?.let { return it }
        val uriName = output.uri.takeIf { it.isNotBlank() }
            ?.let { Uri.parse(it).lastPathSegment }
            ?.substringBefore('?')
        val uriExtension = uriName?.substringAfterLast('.', "")?.lowercase()
        uriExtension?.let(::kindFromExtension)?.let { return it }
        return task.request.mediaKind
    }

    private fun kindFromMime(mime: String?): MediaKind? = when {
        mime.equals("image/gif", ignoreCase = true) -> MediaKind.GIF
        mime?.startsWith("image/", ignoreCase = true) == true -> MediaKind.IMAGE
        mime?.startsWith("audio/", ignoreCase = true) == true -> MediaKind.AUDIO
        mime?.startsWith("video/", ignoreCase = true) == true -> MediaKind.VIDEO
        else -> null
    }

    private fun kindFromExtension(extension: String): MediaKind? = when (extension) {
        "jpg", "jpeg", "png", "apng", "webp", "bmp", "heic", "heif" -> MediaKind.IMAGE
        "gif" -> MediaKind.GIF
        "m4a", "mp3", "aac", "ogg", "opus", "flac", "wav" -> MediaKind.AUDIO
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "mpeg", "mpg", "3gp", "ts" -> MediaKind.VIDEO
        else -> null
    }

    private fun findByFileName(context: Context, name: String, saveFolder: String?): String? {
        if (name.isBlank()) return null
        val folder = saveFolder?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { SaveFolder.normalize(it) }.getOrNull() }
        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val root = if (folder != null) File(publicDownloads, folder) else publicDownloads
        val prefix = folder?.let { "${Environment.DIRECTORY_DOWNLOADS}/$it/" }
        val collections = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            }
            add(MediaStore.Files.getContentUri("external"))
        }
        for (collection in collections) {
            val candidate = runCatching {
                val selection: String
                val args: Array<String>
                if (prefix != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? COLLATE NOCASE AND " +
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '!'"
                    args = arrayOf(name, escapeLike(prefix) + "%")
                } else {
                    selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? COLLATE NOCASE"
                    args = arrayOf(name)
                }
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    selection,
                    args,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC",
                )?.use { cursor ->
                    var readable: String? = null
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                        val uri = Uri.withAppendedPath(collection, id).toString()
                        if (isReadable(context, uri)) {
                            readable = uri
                            break
                        }
                    }
                    readable
                }
            }.getOrNull()
            if (candidate != null) return candidate
        }

        return runCatching {
            if (!root.isDirectory) return@runCatching null
            root.walkTopDown()
                .maxDepth(8)
                .firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }
                ?.toURI()
                ?.toString()
        }.getOrNull()
    }

    private fun escapeLike(value: String): String = buildString(value.length) {
        value.forEach { character ->
            when (character) {
                '!', '%', '_' -> append('!')
            }
            append(character)
        }
    }

    private fun isReadable(context: Context, uriString: String): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return runCatching {
            when (uri.scheme) {
                "file" -> uri.path?.let { path ->
                    File(path).let { file -> file.isFile && file.canRead() }
                } == true
                "content" -> context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
                else -> false
            }
        }.getOrDefault(false)
    }
}
