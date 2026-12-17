package dev.volumen.data.downloads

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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive

@Singleton
class DownloadRepository @Inject constructor(
    private val dao: DownloadDao,
) {
    fun observeTasks(): Flow<List<DownloadTask>> = merge(
        dao.observeAll(),
        flow {
            // Room invalidation is not guaranteed to cross Android process
            // boundaries. A low-frequency poll keeps the UI in sync with the
            // isolated :downloader process while retaining instant local updates.
            while (currentCoroutineContext().isActive) {
                emit(dao.getAll())
                delay(1_000)
            }
        },
    ).map { records -> records.map(DownloadRecordEntity::toDomain) }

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

    suspend fun complete(id: String, outputs: List<DownloadOutput>) {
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

    suspend fun clearFinished() = dao.clearFinished()

    suspend fun delete(id: String) = dao.delete(id)
}
