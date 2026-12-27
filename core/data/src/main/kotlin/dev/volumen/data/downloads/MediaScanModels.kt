package dev.volumen.data.downloads

import dev.volumen.model.MediaKind

/** Metadata collected without opening or probing the media file. */
data class ScannedMediaFile(
    val uri: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedAtEpochMs: Long,
    val mimeType: String,
    val mediaKind: MediaKind,
)

data class MediaScanSummary(
    val added: Int = 0,
    val updated: Int = 0,
    val unchanged: Int = 0,
    val ignored: Int = 0,
    val missing: Int = 0,
) {
    val total: Int get() = added + updated + unchanged + ignored
}

/** The columns needed to associate an existing download output with a scanned URI. */
data class CompletedOutputReference(
    val taskId: String,
    val outputUri: String?,
    val outputsJson: String?,
)

data class ScannedOutputUpdate(
    val taskId: String,
    val file: ScannedMediaFile,
)

const val SCANNED_TASK_PREFIX = "scan:"

private val imageExtensions = setOf("jpg", "jpeg", "png", "apng", "webp", "bmp", "heic", "heif", "avif")
private val audioExtensions = setOf("m4a", "m4b", "mp3", "aac", "ogg", "oga", "opus", "flac", "wav", "mka")
private val videoExtensions = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "mpeg", "mpg", "3gp", "ts")

/** MIME is authoritative; the extension also recognizes files reported as octet-stream. */
fun mediaKindForScan(name: String, mimeType: String?): MediaKind? {
    val extension = name.substringAfterLast('.', "").lowercase()
    val mime = mimeType.orEmpty().lowercase()
    return when {
        mime == "image/gif" || extension == "gif" -> MediaKind.GIF
        mime.startsWith("image/") || extension in imageExtensions -> MediaKind.IMAGE
        mime.startsWith("audio/") || extension in audioExtensions -> MediaKind.AUDIO
        mime.startsWith("video/") || extension in videoExtensions -> MediaKind.VIDEO
        else -> null
    }
}
