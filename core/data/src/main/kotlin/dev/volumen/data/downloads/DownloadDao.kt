package dev.volumen.data.downloads

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<DownloadRecordEntity>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadRecordEntity?

    @Upsert
    suspend fun upsert(record: DownloadRecordEntity)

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

    @Query("DELETE FROM downloads WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinished()
}
