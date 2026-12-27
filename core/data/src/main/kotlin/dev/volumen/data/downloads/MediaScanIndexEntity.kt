package dev.volumen.data.downloads

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A lightweight, permanent fingerprint for a file found in the configured Downloads folder. */
@Entity(
    tableName = "media_scan_index",
    indices = [Index("saveFolder"), Index("taskId")],
)
data class MediaScanIndexEntity(
    @PrimaryKey val uri: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedAtEpochMs: Long,
    val mimeType: String,
    val mediaKind: String,
    val taskId: String?,
    val ignored: Boolean,
    val lastSeenAtEpochMs: Long,
    val saveFolder: String,
)
