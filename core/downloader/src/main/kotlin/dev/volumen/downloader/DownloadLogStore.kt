package dev.volumen.downloader

import android.content.Context
import dev.volumen.model.UrlRedaction
import java.io.File
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadLogStore @Inject constructor(@ApplicationContext context: Context) {
    private val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }

    @Synchronized
    fun append(taskId: String, level: String, message: String) {
        require(TASK_ID_PATTERN.matches(taskId)) { "Invalid task id" }
        val file = File(root, "$taskId.log")
        if (file.length() > MAX_LOG_BYTES) {
            file.writeText("")
        }
        val safeLevel = level.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(16).ifBlank { "info" }
        val safeMessage = redactLogMessage(message).take(MAX_MESSAGE_CHARS)
        file.appendText("${System.currentTimeMillis()} [$safeLevel] $safeMessage\n")
        pruneLogs(root, keep = file)
    }

    companion object {
        internal const val MAX_LOG_BYTES = 512L * 1024
        internal const val MAX_LOG_FILES = 32
        internal const val MAX_TOTAL_BYTES = 4L * 1024 * 1024
        internal const val MAX_MESSAGE_CHARS = 8_000
        internal val TASK_ID_PATTERN = Regex("[a-fA-F0-9-]{1,64}")

        /** Strips URL credentials, queries and fragments before a line is persisted. */
        internal fun redactLogMessage(message: String): String = UrlRedaction.redact(message.trim())

        /**
         * Deletes the oldest log files until both the file-count and total-size caps hold.
         * The file currently being written is never removed.
         */
        internal fun pruneLogs(
            root: File,
            keep: File? = null,
            maxFiles: Int = MAX_LOG_FILES,
            maxTotalBytes: Long = MAX_TOTAL_BYTES,
        ): Int {
            val logs = root.listFiles { file -> file.isFile && file.name.endsWith(".log") }
                ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
                ?: return 0
            var remainingFiles = logs.size
            var remainingBytes = logs.sumOf { it.length() }
            var removed = 0
            for (log in logs) {
                if (remainingFiles <= maxFiles && remainingBytes <= maxTotalBytes) break
                if (keep != null && log.absolutePath == keep.absolutePath) continue
                val size = log.length()
                if (log.delete()) {
                    removed++
                    remainingFiles--
                    remainingBytes -= size
                }
            }
            return removed
        }
    }
}
