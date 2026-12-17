package dev.volumen.data.downloads

import androidx.room.Entity
import androidx.room.PrimaryKey
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask

@Entity(tableName = "downloads")
data class DownloadRecordEntity(
    @PrimaryKey val id: String,
    val url: String,
    val title: String,
    val webpageUrl: String,
    val thumbnail: String?,
    val extractor: String?,
    val formatSelector: String,
    val formatLabel: String,
    val mergeOutputFormat: String?,
    val extractAudioM4A: Boolean,
    val status: String,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSecond: Double?,
    val etaSeconds: Long?,
    val fragmentIndex: Int?,
    val fragmentCount: Int?,
    val outputName: String?,
    val outputUri: String?,
    val error: String?,
    val createdAtEpochMs: Long,
    val completedAtEpochMs: Long?,
) {
    fun toDomain(): DownloadTask = DownloadTask(
        id = id,
        request = DownloadRequest(
            url = url,
            webpageUrl = webpageUrl,
            title = title,
            thumbnail = thumbnail,
            extractor = extractor,
            formatSelector = formatSelector,
            formatLabel = formatLabel,
            mergeOutputFormat = mergeOutputFormat,
            extractAudioM4A = extractAudioM4A,
        ),
        status = DownloadStatus.valueOf(status),
        progress = DownloadProgress(
            taskId = id,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            speedBytesPerSecond = speedBytesPerSecond,
            etaSeconds = etaSeconds,
            fragmentIndex = fragmentIndex,
            fragmentCount = fragmentCount,
        ),
        outputName = outputName,
        outputUri = outputUri,
        error = error,
        createdAtEpochMs = createdAtEpochMs,
        completedAtEpochMs = completedAtEpochMs,
    )
}

fun DownloadTask.toEntity(): DownloadRecordEntity = DownloadRecordEntity(
    id = id,
    url = request.url,
    title = request.title,
    webpageUrl = request.webpageUrl,
    thumbnail = request.thumbnail,
    extractor = request.extractor,
    formatSelector = request.formatSelector,
    formatLabel = request.formatLabel,
    mergeOutputFormat = request.mergeOutputFormat,
    extractAudioM4A = request.extractAudioM4A,
    status = status.name,
    downloadedBytes = progress.downloadedBytes,
    totalBytes = progress.totalBytes,
    speedBytesPerSecond = progress.speedBytesPerSecond,
    etaSeconds = progress.etaSeconds,
    fragmentIndex = progress.fragmentIndex,
    fragmentCount = progress.fragmentCount,
    outputName = outputName,
    outputUri = outputUri,
    error = error,
    createdAtEpochMs = createdAtEpochMs,
    completedAtEpochMs = completedAtEpochMs,
)
