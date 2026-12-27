package dev.volumen.data.downloads

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM downloads WHERE (extractor IS NULL OR extractor != 'local-scan') ORDER BY createdAtEpochMs DESC")
    fun observeDownloads(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<DownloadRecordEntity>

    @Query("SELECT * FROM downloads WHERE (extractor IS NULL OR extractor != 'local-scan') ORDER BY createdAtEpochMs DESC")
    suspend fun getDownloads(): List<DownloadRecordEntity>

    @Query("SELECT COUNT(*) FROM downloads WHERE status IN ('QUEUED', 'RUNNING')")
    suspend fun activeTaskCount(): Int

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadRecordEntity?

    @Upsert
    suspend fun upsert(record: DownloadRecordEntity)

    @Upsert
    suspend fun upsertAll(records: List<DownloadRecordEntity>)

    @Query("UPDATE downloads SET status = :status, error = :error WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, error: String?)

    @Query("""
        UPDATE downloads SET
            downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            speedBytesPerSecond = :speed,
            etaSeconds = :eta,
            fragmentIndex = :fragmentIndex,
            fragmentCount = :fragmentCount
        WHERE id = :id AND status = 'RUNNING'
    """)
    suspend fun updateProgress(
        id: String,
        downloadedBytes: Long,
        totalBytes: Long?,
        speed: Double?,
        eta: Long?,
        fragmentIndex: Int?,
        fragmentCount: Int?,
    )

    @Query("UPDATE downloads SET outputName = :name, outputUri = :uri, outputsJson = :outputsJson, completedAtEpochMs = :completedAt WHERE id = :id")
    suspend fun updateCompletion(id: String, name: String, uri: String?, outputsJson: String?, completedAt: Long)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM downloads WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<DownloadRecordEntity>

    @Query("SELECT * FROM downloads WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED') AND (extractor IS NULL OR extractor != 'local-scan')")
    suspend fun getFinished(): List<DownloadRecordEntity>

    @Query("""
        SELECT id AS taskId, outputUri, outputsJson
        FROM downloads
        WHERE status = 'COMPLETED' AND (outputUri IS NOT NULL OR outputsJson IS NOT NULL)
        ORDER BY CASE WHEN extractor = 'local-scan' THEN 1 ELSE 0 END,
                 completedAtEpochMs DESC, createdAtEpochMs DESC
    """)
    suspend fun getCompletedOutputReferences(): List<CompletedOutputReference>

    @Query("SELECT * FROM media_scan_index WHERE saveFolder = :saveFolder OR (saveFolder = '' AND ignored = 1)")
    suspend fun getScanIndexes(saveFolder: String): List<MediaScanIndexEntity>

    @Query("SELECT * FROM media_scan_index WHERE taskId IN (:taskIds)")
    suspend fun getScanIndexesForTasks(taskIds: List<String>): List<MediaScanIndexEntity>

    @Upsert
    suspend fun upsertScanIndexes(indexes: List<MediaScanIndexEntity>)

    @Query("DELETE FROM downloads WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED') AND (extractor IS NULL OR extractor != 'local-scan')")
    suspend fun clearFinished()
}
