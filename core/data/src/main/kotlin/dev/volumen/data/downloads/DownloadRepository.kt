package dev.volumen.data.downloads

import android.content.Context
import android.os.Environment
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Singleton
class DownloadRepository @Inject constructor(
    private val dao: DownloadDao,
    private val database: DownloadDatabase,
    @ApplicationContext private val context: Context,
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
    ): Flow<List<DownloadTask>> {
        val records = merge(
            observe(),
            flow {
            // Room invalidation is not guaranteed to cross Android process
            // boundaries (the service lives in :downloader). A cheap signature poll
            // catches transitions the local observer missed, including fast
            // QUEUED -> RUNNING -> COMPLETED/FAILED changes and inactive
            // PAUSED -> CANCELLED edits. The full table is read while active,
            // when the signature changes, and once more on the active -> idle edge.
            var previousSignature: TaskPollSignature? = null
            var wasActive = false
            while (currentCoroutineContext().isActive) {
                val signature = dao.pollSignature()
                val hasActiveTask = signature.hasActiveTask
                if (shouldEmitPoll(previousSignature, signature, wasActive)) {
                    emit(readAll())
                }
                previousSignature = signature
                wasActive = hasActiveTask
                delay(if (hasActiveTask) 1_000 else 15_000)
            }
            },
        )
        return combine(records, dao.observeProgress()) { entities, progress ->
            val byTask = progress.associateBy(DownloadProgressEntity::taskId)
            entities.map { entity -> entity.toDomain(byTask[entity.id]) }
        }.distinctUntilChanged()
    }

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

    suspend fun getTask(id: String): DownloadTask? = dao.getById(id)?.toDomain(dao.getProgress(id))

    /** Tasks the downloader process may need to resume; completed history is not decoded. */
    suspend fun getActiveTasks(): List<DownloadTask> = dao.getActive().map(DownloadRecordEntity::toDomain)

    suspend fun updateProgress(progress: DownloadProgress) {
        dao.upsertProgress(
            DownloadProgressEntity(
                taskId = progress.taskId,
                downloadedBytes = progress.downloadedBytes,
                totalBytes = progress.totalBytes,
                speedBytesPerSecond = progress.speedBytesPerSecond,
                etaSeconds = progress.etaSeconds,
                fragmentIndex = progress.fragmentIndex,
                fragmentCount = progress.fragmentCount,
            ),
        )
    }

    suspend fun updateStatus(id: String, status: DownloadStatus, error: String? = null) {
        if (status == DownloadStatus.QUEUED) {
            // Resume/retry must not clobber a task that is actively RUNNING.
            dao.updateStatusUnlessRunning(id, status.name, error)
        } else {
            dao.updateStatus(id, status.name, error)
            if (status == DownloadStatus.FAILED || status == DownloadStatus.CANCELLED) {
                dao.deleteProgress(id)
            }
        }
    }

    /** Recovery-only: resets a RUNNING record left behind by a dead process back to QUEUED. */
    suspend fun requeueStaleRunning(id: String, error: String? = null) {
        dao.requeueRunning(id, error)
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
        dao.deleteProgress(id)
    }

    suspend fun delete(id: String) {
        val deleted = database.withTransaction {
            val record = dao.getById(id) ?: return@withTransaction false
            ignoreDeletedRecords(listOf(record))
            dao.delete(id)
            dao.deleteProgress(id)
            true
        }
        if (deleted) deleteStagingDirectory(id)
    }

    /** Applies one scanned directory. Pure planning and JSON decoding happen before the write lock. */
    suspend fun applyMediaScan(saveFolder: String, files: List<ScannedMediaFile>): MediaScanSummary {
        val now = System.currentTimeMillis()
        val previous = dao.getScanIndexes(saveFolder)
        val completedOutputs = dao.getCompletedOutputReferences()
        val plan = planMediaScan(
            saveFolder = saveFolder,
            files = files,
            previous = previous,
            completedOutputs = completedOutputs,
            now = now,
        )
        return database.withTransaction {
            if (plan.taskUpdates.isNotEmpty()) {
                val updatesByTask = plan.taskUpdates.groupBy(ScannedOutputUpdate::taskId)
                val records = updatesByTask.keys.toList()
                    .chunked(SQLITE_VARIABLE_LIMIT)
                    .flatMap { dao.getByIds(it) }
                val updatedRecords = records.map { record ->
                    updatesByTask[record.id]?.fold(record) { updated, update ->
                        updated.withScannedOutput(update.file)
                    } ?: record
                }
                if (updatedRecords.isNotEmpty()) dao.upsertAll(updatedRecords)
            }
            if (plan.supersededScanTaskIds.isNotEmpty()) {
                plan.supersededScanTaskIds
                    .chunked(SQLITE_VARIABLE_LIMIT)
                    .forEach { dao.deleteByIds(it) }
            }
            if (plan.taskUpserts.isNotEmpty()) dao.upsertAll(plan.taskUpserts)
            if (plan.indexUpserts.isNotEmpty()) dao.upsertScanIndexes(plan.indexUpserts)
            pruneTombstones()
            plan.summary
        }
    }

    /** Removes only FAILED and CANCELLED history; COMPLETED media and PAUSED tasks stay. */
    suspend fun clearFinished() {
        val removedIds = database.withTransaction {
            val records = dao.getFinished()
            if (records.isNotEmpty()) ignoreDeletedRecords(records)
            if (records.isNotEmpty()) {
                records.map(DownloadRecordEntity::id)
                    .chunked(SQLITE_VARIABLE_LIMIT)
                    .forEach { dao.deleteProgressByIds(it) }
            }
            dao.clearFinished()
            records.map(DownloadRecordEntity::id)
        }
        if (removedIds.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                removedIds.forEach { taskId -> deleteStagingDirectory(taskId) }
            }
        }
    }

    private suspend fun ignoreDeletedRecords(records: List<DownloadRecordEntity>) {
        if (records.isEmpty()) return
        val now = System.currentTimeMillis()
        val deletedIds = records.mapTo(HashSet()) { it.id }
        // A URI still owned by another live completed record must not be tombstoned.
        val liveTaskByUri = LinkedHashMap<String, String>()
        dao.getCompletedOutputReferences()
            .filter { it.taskId !in deletedIds }
            .forEach { reference ->
                reference.outputUris().forEach { uri -> liveTaskByUri.putIfAbsent(uri, reference.taskId) }
            }
        val existing = records.map(DownloadRecordEntity::id)
            .chunked(SQLITE_VARIABLE_LIMIT)
            .flatMap { dao.getScanIndexesForTasks(it) }
            .associateBy(MediaScanIndexEntity::uri)
        val upserts = LinkedHashMap<String, MediaScanIndexEntity>()
        records.forEach { record ->
            record.indexedOutputs().forEach { output ->
                val liveTaskId = liveTaskByUri[output.uri]
                if (liveTaskId != null) {
                    val prior = existing[output.uri]
                    if (prior != null && (prior.taskId != liveTaskId || prior.ignored)) {
                        upserts[output.uri] = prior.copy(
                            taskId = liveTaskId,
                            ignored = false,
                            lastSeenAtEpochMs = now,
                        )
                    }
                } else {
                    val prior = existing[output.uri]
                    upserts[output.uri] = prior?.copy(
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
        }
        if (upserts.isNotEmpty()) {
            dao.upsertScanIndexes(upserts.values.toList())
            pruneTombstones()
        }
    }

    /** Keeps the tombstone table bounded so deleted outputs never grow it without limit. */
    private suspend fun pruneTombstones() {
        val tombstones = dao.getTombstoneUris()
        if (tombstones.size <= MAX_TOMBSTONES) return
        tombstones.drop(MAX_TOMBSTONES)
            .chunked(SQLITE_VARIABLE_LIMIT)
            .forEach { dao.deleteScanIndexes(it) }
    }

    private suspend fun deleteStagingDirectory(taskId: String) {
        if (!TASK_ID_PATTERN.matches(taskId)) return
        withContext(Dispatchers.IO) {
            runCatching {
                val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                File(base, "Volumen/$taskId").deleteRecursively()
            }
        }
    }

    private companion object {
        // Stay below SQLite's historical 999 bind-variable limit.
        const val SQLITE_VARIABLE_LIMIT = 500
        const val MAX_TOMBSTONES = 1_000
        val TASK_ID_PATTERN = Regex("[a-fA-F0-9-]{1,64}")
    }
}

/**
 * True when the polling fallback should read and emit the full task list. Any change in
 * the aggregate signature (including transitions between inactive states) triggers a read.
 */
internal fun shouldEmitPoll(
    previous: TaskPollSignature?,
    current: TaskPollSignature,
    wasActive: Boolean,
): Boolean = previous != current || current.hasActiveTask || wasActive
