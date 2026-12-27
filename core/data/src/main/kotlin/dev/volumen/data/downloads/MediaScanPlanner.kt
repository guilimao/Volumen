package dev.volumen.data.downloads

import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.security.MessageDigest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal data class MediaScanPlan(
    val indexUpserts: List<MediaScanIndexEntity>,
    val taskUpserts: List<DownloadRecordEntity>,
    val taskUpdates: List<ScannedOutputUpdate>,
    val summary: MediaScanSummary,
    /** Local-scan records that are replaced by a real completed download. */
    val supersededScanTaskIds: List<String> = emptyList(),
)

/** Pure O(n) diffing keeps database work batched and avoids per-file probes or queries. */
internal fun planMediaScan(
    saveFolder: String,
    files: List<ScannedMediaFile>,
    previous: List<MediaScanIndexEntity>,
    completedOutputs: List<CompletedOutputReference>,
    now: Long,
): MediaScanPlan {
    val previousByUri = previous.associateBy(MediaScanIndexEntity::uri)
    val completedTaskIds = completedOutputs.mapTo(HashSet()) { it.taskId }
    val outputToTask = LinkedHashMap<String, String>()
    completedOutputs.forEach { record ->
        record.outputUris().forEach { uri -> outputToTask.putIfAbsent(uri, record.taskId) }
    }

    val seen = HashSet<String>(files.size)
    val indexUpserts = ArrayList<MediaScanIndexEntity>()
    val taskUpserts = ArrayList<DownloadRecordEntity>()
    val taskUpdates = ArrayList<ScannedOutputUpdate>()
    val supersededScanTaskIds = LinkedHashSet<String>()
    var unchanged = 0
    var ignored = 0

    files.forEach { file ->
        if (!seen.add(file.uri)) return@forEach
        val existing = previousByUri[file.uri]
        val outputTaskId = outputToTask[file.uri]
        val existingTaskId = existing?.taskId?.takeIf { it in completedTaskIds }
        val linkedTaskId = outputTaskId ?: existingTaskId?.takeIf { existing.ignored != true }

        // A live completed download now owns this URI: the local-scan task it replaces is redundant.
        val scannedId = scannedTaskId(file.uri)
        if (linkedTaskId != null && linkedTaskId != scannedId && scannedId in completedTaskIds) {
            supersededScanTaskIds += scannedId
        }
        val supersededExisting = existing?.taskId?.takeIf {
            it != linkedTaskId && it.startsWith(SCANNED_TASK_PREFIX) && it in completedTaskIds
        }
        if (supersededExisting != null) supersededScanTaskIds += supersededExisting

        // An ignored tombstone stays ignored unless a live completed task references the URI.
        if (existing?.ignored == true && outputTaskId == null) {
            ignored++
            return@forEach
        }
        if (existing != null && existing.taskId != null && existingTaskId == null && outputTaskId == null) {
            // The record was removed outside the repository (or by an older build).
            // Keep a tombstone instead of silently resurrecting it on the next scan.
            indexUpserts += existing.copy(
                taskId = null,
                ignored = true,
                lastSeenAtEpochMs = now,
                saveFolder = "",
            )
            ignored++
            return@forEach
        }

        val isUnchanged = existing != null &&
            !existing.ignored &&
            existing.name == file.name &&
            existing.sizeBytes == file.sizeBytes &&
            existing.modifiedAtEpochMs == file.modifiedAtEpochMs &&
            existing.mimeType.equals(file.mimeType, ignoreCase = true) &&
            existing.mediaKind == file.mediaKind.name &&
            existing.taskId == linkedTaskId
        if (isUnchanged) {
            unchanged++
            return@forEach
        }

        if (linkedTaskId == null) {
            taskUpserts += scannedTask(file).toEntity()
        } else {
            taskUpdates += ScannedOutputUpdate(linkedTaskId, file)
        }
        indexUpserts += MediaScanIndexEntity(
            uri = file.uri,
            name = file.name,
            sizeBytes = file.sizeBytes,
            modifiedAtEpochMs = file.modifiedAtEpochMs,
            mimeType = file.mimeType,
            mediaKind = file.mediaKind.name,
            taskId = linkedTaskId ?: scannedId,
            ignored = false,
            lastSeenAtEpochMs = now,
            saveFolder = saveFolder,
        )
    }

    // A query can be incomplete while permissions change or a file is temporarily moved.
    // Absence is informational only; never delete an index or library record here.
    val missing = previous.count { it.uri !in seen && !it.ignored }

    return MediaScanPlan(
        indexUpserts = indexUpserts,
        taskUpserts = taskUpserts,
        taskUpdates = taskUpdates,
        summary = MediaScanSummary(
            added = taskUpserts.size,
            updated = taskUpdates.size,
            unchanged = unchanged,
            ignored = ignored,
            missing = missing,
        ),
        supersededScanTaskIds = supersededScanTaskIds.toList(),
    )
}

internal fun scannedTaskId(uri: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray(Charsets.UTF_8))
    val hex = StringBuilder(digest.size * 2)
    digest.forEach { byte ->
        val value = byte.toInt() and 0xff
        hex.append(Character.forDigit(value ushr 4, 16))
        hex.append(Character.forDigit(value and 0x0f, 16))
    }
    return SCANNED_TASK_PREFIX + hex
}

private fun scannedTask(file: ScannedMediaFile): DownloadTask {
    val id = scannedTaskId(file.uri)
    return DownloadTask(
        id = id,
        request = DownloadRequest(
            url = file.uri,
            webpageUrl = file.uri,
            title = file.name,
            thumbnail = file.uri.takeIf { file.mediaKind == MediaKind.IMAGE || file.mediaKind == MediaKind.GIF },
            extractor = "local-scan",
            engine = "local",
            formatSelector = "scan",
            formatLabel = file.name.substringAfterLast('.', "媒体").uppercase(),
            mediaKind = file.mediaKind,
            directExtension = file.name.substringAfterLast('.', "").takeIf(String::isNotBlank),
        ),
        status = DownloadStatus.COMPLETED,
        progress = DownloadProgress(
            taskId = id,
            downloadedBytes = file.sizeBytes,
            totalBytes = file.sizeBytes,
        ),
        outputName = file.name,
        outputUri = file.uri,
        outputs = listOf(DownloadOutput(file.name, file.uri)),
        createdAtEpochMs = file.modifiedAtEpochMs,
        completedAtEpochMs = file.modifiedAtEpochMs,
    )
}

internal fun CompletedOutputReference.outputUris(): List<String> = buildList {
    outputUri?.takeIf(String::isNotBlank)?.let(::add)
    outputsJson?.let { encoded ->
        val outputs = runCatching {
            Json.decodeFromString(ListSerializer(DownloadOutput.serializer()), encoded)
        }.getOrDefault(emptyList())
        outputs.forEach { output -> output.uri.takeIf(String::isNotBlank)?.let(::add) }
    }
}.distinct()

internal fun DownloadRecordEntity.indexedOutputs(): List<DownloadOutput> {
    val encodedOutputs = outputsJson?.let { encoded ->
        runCatching {
            Json.decodeFromString(ListSerializer(DownloadOutput.serializer()), encoded)
        }.getOrDefault(emptyList())
    }.orEmpty()
    val legacyUri = outputUri?.takeIf(String::isNotBlank)
    if (legacyUri == null) return encodedOutputs
    return buildList {
        addAll(encodedOutputs)
        if (none { it.uri == legacyUri }) {
            add(DownloadOutput(outputName ?: legacyUri.substringAfterLast('/').ifBlank { "媒体文件" }, legacyUri))
        }
    }
}

internal fun DownloadRecordEntity.withScannedOutput(file: ScannedMediaFile): DownloadRecordEntity {
    val outputs = indexedOutputs()
    val singleOutput = outputs.size <= 1
    val replacesPrimary = singleOutput || outputUri == file.uri
    val updatedOutputs = outputs.map { output ->
        if (output.uri == file.uri) output.copy(name = file.name) else output
    }.ifEmpty { listOf(DownloadOutput(file.name, file.uri)) }
    return copy(
        title = if (extractor == "local-scan") file.name else title,
        outputName = if (replacesPrimary) file.name else outputName,
        outputUri = if (replacesPrimary) file.uri else outputUri,
        outputsJson = Json.encodeToString(ListSerializer(DownloadOutput.serializer()), updatedOutputs),
        downloadedBytes = if (singleOutput) file.sizeBytes else downloadedBytes,
        totalBytes = if (singleOutput) file.sizeBytes else totalBytes,
        completedAtEpochMs = if (singleOutput) file.modifiedAtEpochMs else completedAtEpochMs,
    )
}
