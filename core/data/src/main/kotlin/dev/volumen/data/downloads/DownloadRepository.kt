package dev.volumen.data.downloads

import androidx.room.withTransaction
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive

@Singleton
class DownloadRepository @Inject constructor(
    private val dao: DownloadDao,
    private val database: DownloadDatabase,
) {
    fun observeTasks(): Flow<List<DownloadTask>> = observeTaskRecords(
        observe = { dao.observeDownloads() },
        readAll = { dao.getDownloads() },
    )

    fun observeLibraryTasks(): Flow<List<DownloadTask>> = observeTaskRecords(
        observe = { dao.observeAll() },
        readAll = { dao.getAll() },
    )

    private fun observeTaskRecords(
        observe: () -> Flow<List<DownloadRecordEntity>>,
        readAll: suspend () -> List<DownloadRecordEntity>,
    ): Flow<List<DownloadTask>> = merge(
        observe(),
        flow {
            // Room invalidation is not guaranteed to cross Android process
            // boundaries. A low-frequency poll keeps the UI in sync with the
            // isolated :downloader process while retaining instant local updates.
            // Stable idle libraries only run a COUNT; the full table is read while
            // active and once more on the active -> idle transition.
            var wasActive = false
            while (currentCoroutineContext().isActive) {
                val hasActiveTask = dao.activeTaskCount() > 0
                if (hasActiveTask || wasActive) emit(readAll())
                wasActive = hasActiveTask
                delay(if (hasActiveTask) 1_000 else 15_000)
            }
        },
    ).distinctUntilChanged().map { records -> records.map(DownloadRecordEntity::toDomain) }

    suspend fun enqueue(request: DownloadRequest): DownloadTask {
        val now = System.currentTimeMillis()
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            request = request,
            status = DownloadStatus.QUEUED,
            createdAtEpochMs = now,
        )
        dao.upsert(task.toEntity())
        return task
    }

    suspend fun getTask(id: String): DownloadTask? = dao.getById(id)?.toDomain()

    suspend fun updateProgress(progress: DownloadProgress) {
        dao.updateProgress(
            id = progress.taskId,
            downloadedBytes = progress.downloadedBytes,
            totalBytes = progress.totalBytes,
            speed = progress.speedBytesPerSecond,
            eta = progress.etaSeconds,
            fragmentIndex = progress.fragmentIndex,
            fragmentCount = progress.fragmentCount,
        )
    }

    suspend fun updateStatus(id: String, status: DownloadStatus, error: String? = null) {
        dao.updateStatus(id, status.name, error)
    }

    suspend fun complete(id: String, outputs: List<DownloadOutput>) = database.withTransaction {
        val first = outputs.firstOrNull()
        val name = first?.name ?: "${outputs.size} 个文件"
        val encoded = outputs.takeIf { it.isNotEmpty() }?.let {
            kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(DownloadOutput.serializer()),
                it,
            )
        }
        dao.updateCompletion(id, name, first?.uri, encoded, System.currentTimeMillis())
        dao.updateStatus(id, DownloadStatus.COMPLETED.name, null)
    }

    suspend fun delete(id: String) = database.withTransaction {
        val record = dao.getById(id) ?: return@withTransaction
        ignoreDeletedRecords(listOf(record))
        dao.delete(id)
    }

    /** Applies one scanned directory as a single transaction with no per-file IO. */
    suspend fun applyMediaScan(saveFolder: String, files: List<ScannedMediaFile>): MediaScanSummary =
        database.withTransaction {
            val plan = planMediaScan(
                saveFolder = saveFolder,
                files = files,
                previous = dao.getScanIndexes(saveFolder),
                completedOutputs = dao.getCompletedOutputReferences(),
                now = System.currentTimeMillis(),
            )
            if (plan.taskUpdates.isNotEmpty()) {
                val updatesByTask = plan.taskUpdates.groupBy(ScannedOutputUpdate::taskId)
                val records = plan.taskUpdates.map(ScannedOutputUpdate::taskId)
                    .chunked(SQLITE_VARIABLE_LIMIT)
                    .flatMap { dao.getByIds(it) }
                val updatedRecords = records.map { record ->
                    updatesByTask[record.id]?.fold(record) { updated, update ->
                        updated.withScannedOutput(update.file)
                    } ?: record
                }
                if (updatedRecords.isNotEmpty()) dao.upsertAll(updatedRecords)
            }
            if (plan.taskUpserts.isNotEmpty()) dao.upsertAll(plan.taskUpserts)
            if (plan.indexUpserts.isNotEmpty()) dao.upsertScanIndexes(plan.indexUpserts)
            plan.summary
        }

    suspend fun clearFinished() = database.withTransaction {
        val records = dao.getFinished()
        if (records.isNotEmpty()) ignoreDeletedRecords(records)
        dao.clearFinished()
    }

    private suspend fun ignoreDeletedRecords(records: List<DownloadRecordEntity>) {
        if (records.isEmpty()) return
        val now = System.currentTimeMillis()
        val existing = records.map(DownloadRecordEntity::id)
            .chunked(SQLITE_VARIABLE_LIMIT)
            .flatMap { dao.getScanIndexesForTasks(it) }
            .associateBy(MediaScanIndexEntity::uri)
        val tombstones = records.flatMap { record ->
            record.indexedOutputs().map { output ->
                val prior = existing[output.uri]
                prior?.copy(
                    name = output.name,
                    ignored = true,
                    taskId = null,
                    lastSeenAtEpochMs = now,
                    saveFolder = "",
                ) ?: MediaScanIndexEntity(
                    uri = output.uri,
                    name = output.name,
                    sizeBytes = record.totalBytes ?: -1L,
                    modifiedAtEpochMs = record.completedAtEpochMs ?: record.createdAtEpochMs,
                    mimeType = "",
                    mediaKind = record.mediaKind,
                    taskId = null,
                    ignored = true,
                    lastSeenAtEpochMs = now,
                    saveFolder = "",
                )
            }
        }
        if (tombstones.isNotEmpty()) dao.upsertScanIndexes(tombstones)
    }

    private companion object {
        // Stay below SQLite's historical 999 bind-variable limit.
        const val SQLITE_VARIABLE_LIMIT = 500
    }
}
