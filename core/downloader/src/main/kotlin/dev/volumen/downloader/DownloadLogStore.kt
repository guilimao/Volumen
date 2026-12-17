package dev.volumen.downloader

import android.content.Context
import java.io.File
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadLogStore @Inject constructor(@ApplicationContext context: Context) {
    private val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }

    @Synchronized
    fun append(taskId: String, level: String, message: String) {
        require(taskId.matches(Regex("[a-fA-F0-9-]{1,64}"))) { "Invalid task id" }
        val file = File(root, "$taskId.log")
        if (file.length() > MAX_LOG_BYTES) {
            file.writeText("")
        }
        val safeMessage = REDACT_URL_QUERY.replace(message.trim(), "$1?<redacted>")
        file.appendText("${System.currentTimeMillis()} [$level] $safeMessage\n")
    }

    companion object {
        private const val MAX_LOG_BYTES = 512L * 1024
        private val REDACT_URL_QUERY = Regex("""(https?://[^\s?]+)\?[^\s]+""")
    }
}
