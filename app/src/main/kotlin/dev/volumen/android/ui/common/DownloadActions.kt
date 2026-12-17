package dev.volumen.android.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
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

fun openDownload(context: Context, task: DownloadTask): Boolean = runCatching {
    val original = Uri.parse(task.outputUri ?: return false)
    val uri = if (original.scheme == "file") {
        FileProvider.getUriForFile(context, "${context.packageName}.files", File(requireNotNull(original.path)))
    } else {
        original
    }
    val mime = context.contentResolver.getType(uri)
        ?: task.outputName?.substringAfterLast('.', "")?.lowercase()
            ?.let(MimeTypeMap.getSingleton()::getMimeTypeFromExtension)
        ?: "application/octet-stream"
    context.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
    )
    true
}.getOrDefault(false)

fun shareDownload(context: Context, task: DownloadTask): Boolean = runCatching {
    val original = Uri.parse(task.outputUri ?: return false)
    val uri = if (original.scheme == "file") {
        FileProvider.getUriForFile(context, "${context.packageName}.files", File(requireNotNull(original.path)))
    } else {
        original
    }
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, task.request.title))
    true
}.getOrDefault(false)
