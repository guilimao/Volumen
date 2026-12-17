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
            val total = totalBytes?.takeIf { it > 0 } ?: return null
            return (downloadedBytes.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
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
    val error: String? = null,
    val createdAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
)
