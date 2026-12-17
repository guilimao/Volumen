package dev.volumen.model

import kotlinx.serialization.Serializable

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    PAUSED,
    CANCELLED,
}

enum class QualityMode {
    COMPATIBLE,
    BEST,
    AUDIO_ORIGINAL,
    AUDIO_M4A,
}

@Serializable
data class DownloadRequest(
    val url: String,
    val formatSelector: String,
    val formatLabel: String,
    val title: String,
    val webpageUrl: String = url,
    val thumbnail: String? = null,
    val extractor: String? = null,
    val mergeOutputFormat: String? = null,
    val extractAudioM4A: Boolean = false,
    val engine: String = "yt-dlp",
    val mediaKind: MediaKind = MediaKind.VIDEO,
    val directUrl: String? = null,
    val directExtension: String? = null,
)

@Serializable
data class DownloadProgress(
    val taskId: String,
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
    val speedBytesPerSecond: Double? = null,
    val etaSeconds: Long? = null,
    val fragmentIndex: Int? = null,
    val fragmentCount: Int? = null,
) {
    val fraction: Float?
        get() {
            val total = totalBytes?.takeIf { it > 0 }
            if (total != null) return (downloadedBytes.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
            val items = fragmentCount?.takeIf { it > 0 } ?: return null
            val completed = fragmentIndex ?: return null
            return (completed.toDouble() / items).coerceIn(0.0, 1.0).toFloat()
        }
}

@Serializable
data class DownloadTask(
    val id: String,
    val request: DownloadRequest,
    val status: DownloadStatus,
    val progress: DownloadProgress = DownloadProgress(id),
    val outputName: String? = null,
    val outputUri: String? = null,
    val outputs: List<DownloadOutput> = emptyList(),
    val error: String? = null,
    val createdAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
)

@Serializable
data class DownloadOutput(
    val name: String,
    val uri: String,
)
