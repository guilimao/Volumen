package dev.volumen.data.downloads

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Cheap aggregate of the downloads table. It changes whenever a row is added, removed,
 * or moves between statuses, which lets the cross-process poller notice fast transitions
 * (for example QUEUED -> RUNNING -> COMPLETED between two polls) without reading the table.
 */
data class TaskPollSignature(
    val total: Long,
    val queued: Long,
    val running: Long,
    val completed: Long,
    val failed: Long,
    val paused: Long,
    val cancelled: Long,
    val maxCompletedAt: Long?,
    val maxCreatedAt: Long?,
) {
    val hasActiveTask: Boolean get() = queued > 0 || running > 0
}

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

    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED', 'RUNNING') ORDER BY createdAtEpochMs ASC")
    suspend fun getActive(): List<DownloadRecordEntity>

    @Query("SELECT COUNT(*) FROM downloads WHERE status IN ('QUEUED', 'RUNNING')")
    suspend fun activeTaskCount(): Int

    @Query("""
        SELECT
            COUNT(*) AS total,
            COALESCE(SUM(CASE WHEN status = 'QUEUED' THEN 1 ELSE 0 END), 0) AS queued,
            COALESCE(SUM(CASE WHEN status = 'RUNNING' THEN 1 ELSE 0 END), 0) AS running,
            COALESCE(SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END), 0) AS completed,
            COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failed,
            COALESCE(SUM(CASE WHEN status = 'PAUSED' THEN 1 ELSE 0 END), 0) AS paused,
            COALESCE(SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END), 0) AS cancelled,
            MAX(completedAtEpochMs) AS maxCompletedAt,
            MAX(createdAtEpochMs) AS maxCreatedAt
        FROM downloads
    """)
    suspend fun pollSignature(): TaskPollSignature

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadRecordEntity?

    @Upsert
    suspend fun upsert(record: DownloadRecordEntity)

    @Upsert
    suspend fun upsertAll(records: List<DownloadRecordEntity>)

    @Query("UPDATE downloads SET status = :status, error = :error WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, error: String?)

    /** Re-queueing never overwrites a task that is still RUNNING. */
    @Query("UPDATE downloads SET status = :status, error = :error WHERE id = :id AND status != 'RUNNING'")
    suspend fun updateStatusUnlessRunning(id: String, status: String, error: String?)

    /** Recovery-only transition for a RUNNING record left behind by a dead process. */
    @Query("UPDATE downloads SET status = 'QUEUED', error = :error WHERE id = :id AND status = 'RUNNING'")
    suspend fun requeueRunning(id: String, error: String?)

    @Query("SELECT * FROM download_progress")
    fun observeProgress(): Flow<List<DownloadProgressEntity>>

    @Query("SELECT * FROM download_progress WHERE taskId = :taskId")
    suspend fun getProgress(taskId: String): DownloadProgressEntity?

    @Upsert
    suspend fun upsertProgress(progress: DownloadProgressEntity)

    @Query("DELETE FROM download_progress WHERE taskId = :taskId")
    suspend fun deleteProgress(taskId: String)

    @Query("DELETE FROM download_progress WHERE taskId IN (:taskIds)")
    suspend fun deleteProgressByIds(taskIds: List<String>)

    @Query("UPDATE downloads SET outputName = :name, outputUri = :uri, outputsJson = :outputsJson, completedAtEpochMs = :completedAt WHERE id = :id")
    suspend fun updateCompletion(id: String, name: String, uri: String?, outputsJson: String?, completedAt: Long)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM downloads WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("SELECT * FROM downloads WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<DownloadRecordEntity>

    /** Failed and cancelled tasks are the only removable history; completed media stays in the library. */
    @Query("SELECT * FROM downloads WHERE status IN ('FAILED', 'CANCELLED') AND (extractor IS NULL OR extractor != 'local-scan')")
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

    @Query("DELETE FROM downloads WHERE status IN ('FAILED', 'CANCELLED') AND (extractor IS NULL OR extractor != 'local-scan')")
    suspend fun clearFinished()

    @Query("SELECT uri FROM media_scan_index WHERE ignored = 1 AND saveFolder = '' ORDER BY lastSeenAtEpochMs DESC, uri ASC")
    suspend fun getTombstoneUris(): List<String>

    @Query("DELETE FROM media_scan_index WHERE uri IN (:uris)")
    suspend fun deleteScanIndexes(uris: List<String>)
}
