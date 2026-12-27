package dev.volumen.data.downloads

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Live progress lives in its own table so frequent progress writes invalidate only the progress
 * observer, not every query that reads the download library list.
 */
@Entity(tableName = "download_progress")
data class DownloadProgressEntity(
    @PrimaryKey val taskId: String,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSecond: Double?,
    val etaSeconds: Long?,
    val fragmentIndex: Int?,
    val fragmentCount: Int?,
)
