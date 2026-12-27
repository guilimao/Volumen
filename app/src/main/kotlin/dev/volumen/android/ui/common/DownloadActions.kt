package dev.volumen.android.ui.common

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import dev.volumen.downloader.DownloadService
import dev.volumen.model.DownloadTask
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatBytes(bytes: Long): String = DownloadService.formatBytes(bytes.toDouble())

fun formatEta(seconds: Long): String = DownloadService.formatDuration(seconds)

fun formatDate(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))

fun openDownload(context: Context, task: DownloadTask): Boolean {
    val uri = resolveOpenableUri(context, task)
    if (uri == null) {
        toast(context, "无法打开：文件不存在或无法读取")
        return false
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, resolveMimeType(context, uri, task))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (notFound: ActivityNotFoundException) {
        toast(context, "没有可打开此文件的应用")
        false
    } catch (error: Exception) {
        toast(context, "无法打开该文件")
        false
    }
}

fun shareDownload(context: Context, task: DownloadTask): Boolean {
    val uri = resolveOpenableUri(context, task)
    if (uri == null) {
        toast(context, "无法分享：文件不存在或无法读取")
        return false
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = resolveMimeType(context, uri, task)
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(Intent.createChooser(send, task.request.title))
        true
    } catch (error: Exception) {
        toast(context, "无法分享该文件")
        false
    }
}

private fun resolveOpenableUri(context: Context, task: DownloadTask): Uri? {
    val raw = task.outputUri?.takeIf { it.isNotBlank() } ?: return null
    val original = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
    return runCatching {
        when (original.scheme?.lowercase(Locale.ROOT)) {
            "file" -> {
                val path = original.path ?: return null
                val file = File(path)
                if (!file.isFile || !file.canRead()) return null
                if (!isWithinSharedRoots(context, file)) return null
                FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            }
            "content" -> if (isReadableContent(context, original)) original else null
            else -> null
        }
    }.getOrNull()
}

/** Only files under public Download/ or the app's external Download/ may be shared via FileProvider. */
private fun isWithinSharedRoots(context: Context, file: File): Boolean {
    val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
    val roots = buildList {
        add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let(::add)
    }
    return roots.any { root ->
        val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
        canonical.path == rootPath || canonical.path.startsWith(rootPath + File.separator)
    }
}

private fun isReadableContent(context: Context, uri: Uri): Boolean {
    val resolver = context.contentResolver
    val fromDescriptor = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)
    if (fromDescriptor) return true
    return runCatching { resolver.openInputStream(uri)?.use { true } == true }.getOrDefault(false)
}

private fun resolveMimeType(context: Context, uri: Uri, task: DownloadTask): String {
    val fromResolver = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    if (!fromResolver.isNullOrBlank()) return fromResolver
    val candidates = listOfNotNull(
        task.outputName,
        task.outputs.firstOrNull { it.name.isNotBlank() }?.name,
        uri.lastPathSegment,
        task.request.title,
    )
    for (candidate in candidates) {
        val extension = candidate.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension.isBlank() || extension == candidate.lowercase(Locale.ROOT)) continue
        val fromExtension = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        if (!fromExtension.isNullOrBlank()) return fromExtension
    }
    return "application/octet-stream"
}

private fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
