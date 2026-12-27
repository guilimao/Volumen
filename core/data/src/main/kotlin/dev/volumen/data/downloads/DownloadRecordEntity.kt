package dev.volumen.data.downloads

import androidx.room.Entity
import androidx.room.Index
import androidx.room.ColumnInfo
import androidx.room.PrimaryKey
import dev.volumen.model.DownloadOutput
import dev.volumen.model.MediaKind
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Entity(
    tableName = "downloads",
    indices = [
        Index(value = ["status"]),
        Index(value = ["createdAtEpochMs"]),
        Index(value = ["extractor"]),
    ],
)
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
    @ColumnInfo(defaultValue = "'yt-dlp'")
    val engine: String,
    @ColumnInfo(defaultValue = "'VIDEO'")
    val mediaKind: String,
    val directUrl: String?,
    val directExtension: String?,
    val status: String,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSecond: Double?,
    val etaSeconds: Long?,
    val fragmentIndex: Int?,
    val fragmentCount: Int?,
    val outputName: String?,
    val outputUri: String?,
    val outputsJson: String?,
    val error: String?,
    val createdAtEpochMs: Long,
    val completedAtEpochMs: Long?,
) {
    fun toDomain(liveProgress: DownloadProgressEntity? = null): DownloadTask = DownloadTask(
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
            engine = engine,
            mediaKind = MediaKind.valueOf(mediaKind),
            directUrl = directUrl,
            directExtension = directExtension,
        ),
        status = DownloadStatus.valueOf(status),
        progress = DownloadProgress(
            taskId = id,
            downloadedBytes = liveProgress?.downloadedBytes ?: downloadedBytes,
            totalBytes = liveProgress?.totalBytes ?: totalBytes,
            speedBytesPerSecond = liveProgress?.speedBytesPerSecond ?: speedBytesPerSecond,
            etaSeconds = liveProgress?.etaSeconds ?: etaSeconds,
            fragmentIndex = liveProgress?.fragmentIndex ?: fragmentIndex,
            fragmentCount = liveProgress?.fragmentCount ?: fragmentCount,
        ),
        outputName = outputName,
        outputUri = outputUri,
        outputs = outputsJson?.let { encoded ->
            runCatching { Json.decodeFromString(ListSerializer(DownloadOutput.serializer()), encoded) }.getOrDefault(emptyList())
        } ?: emptyList(),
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
    engine = request.engine,
    mediaKind = request.mediaKind.name,
    directUrl = request.directUrl,
    directExtension = request.directExtension,
    status = status.name,
    downloadedBytes = progress.downloadedBytes,
    totalBytes = progress.totalBytes,
    speedBytesPerSecond = progress.speedBytesPerSecond,
    etaSeconds = progress.etaSeconds,
    fragmentIndex = progress.fragmentIndex,
    fragmentCount = progress.fragmentCount,
    outputName = outputName,
    outputUri = outputUri,
    outputsJson = outputs.takeIf { it.isNotEmpty() }?.let {
        Json.encodeToString(ListSerializer(DownloadOutput.serializer()), it)
    },
    error = error,
    createdAtEpochMs = createdAtEpochMs,
    completedAtEpochMs = completedAtEpochMs,
)
