package dev.volumen.data.downloads

import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaScanPlannerTest {
    @Test
    fun `unchanged files do not rewrite indexes or tasks`() {
        val file = mediaFile()
        val taskId = scannedTaskId(file.uri)
        val previous = listOf(index(file, taskId))
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = previous,
            completedOutputs = listOf(CompletedOutputReference(taskId, file.uri, null)),
            now = 9_000,
        )

        assertEquals(1, plan.summary.unchanged)
        assertTrue(plan.indexUpserts.isEmpty())
        assertTrue(plan.taskUpserts.isEmpty())
        assertTrue(plan.taskUpdates.isEmpty())
    }

    @Test
    fun `existing output URI is linked instead of imported twice`() {
        val file = mediaFile()
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = emptyList(),
            completedOutputs = listOf(CompletedOutputReference("download-1", file.uri, null)),
            now = 9_000,
        )

        assertEquals(0, plan.summary.added)
        assertEquals(1, plan.summary.updated)
        assertTrue(plan.taskUpserts.isEmpty())
        assertEquals("download-1", plan.taskUpdates.single().taskId)
        assertEquals("download-1", plan.indexUpserts.single().taskId)
    }

    @Test
    fun `changed file updates its existing task without creating a duplicate`() {
        val file = mediaFile()
        val taskId = scannedTaskId(file.uri)
        val changed = file.copy(sizeBytes = 250, modifiedAtEpochMs = 2_000)
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(changed),
            previous = listOf(index(file, taskId)),
            completedOutputs = listOf(CompletedOutputReference(taskId, file.uri, null)),
            now = 9_000,
        )

        assertEquals(1, plan.summary.updated)
        assertTrue(plan.taskUpserts.isEmpty())
        assertEquals(changed.sizeBytes, plan.indexUpserts.single().sizeBytes)
        assertEquals(9_000L, plan.indexUpserts.single().lastSeenAtEpochMs)
    }

    @Test
    fun `ignored tombstone prevents a deleted record from being resurrected`() {
        val file = mediaFile()
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = listOf(index(file, "download-1").copy(ignored = true, taskId = null)),
            completedOutputs = emptyList(),
            now = 9_000,
        )

        assertEquals(1, plan.summary.ignored)
        assertTrue(plan.indexUpserts.isEmpty())
        assertTrue(plan.taskUpserts.isEmpty())
    }

    @Test
    fun `missing files are reported without deleting indexes or tasks`() {
        val file = mediaFile()
        val scannedId = scannedTaskId(file.uri)
        val nativeId = "download-1"
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = emptyList(),
            previous = listOf(index(file, scannedId), index(file.copy(uri = "content://media/native"), nativeId)),
            completedOutputs = listOf(
                CompletedOutputReference(scannedId, file.uri, null),
                CompletedOutputReference(nativeId, "content://media/native", null),
            ),
            now = 9_000,
        )

        assertEquals(2, plan.summary.missing)
        assertTrue(plan.indexUpserts.isEmpty())
        assertTrue(plan.taskUpserts.isEmpty())
    }

    @Test
    fun `deleted task leaves an ignored tombstone instead of being resurrected`() {
        val file = mediaFile()
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = listOf(index(file, "deleted-task")),
            completedOutputs = emptyList(),
            now = 9_000,
        )

        assertEquals(1, plan.summary.ignored)
        assertTrue(plan.taskUpserts.isEmpty())
        assertTrue(plan.indexUpserts.single().ignored)
        assertNull(plan.indexUpserts.single().taskId)
        assertEquals("", plan.indexUpserts.single().saveFolder)
    }

    @Test
    fun `relinking a scanned file to a completed download supersedes the local scan task`() {
        val file = mediaFile()
        val scanId = scannedTaskId(file.uri)
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = listOf(index(file, scanId)),
            completedOutputs = listOf(
                CompletedOutputReference("download-1", file.uri, null),
                CompletedOutputReference(scanId, file.uri, null),
            ),
            now = 9_000,
        )

        assertEquals(listOf(scanId), plan.supersededScanTaskIds)
        assertTrue(plan.taskUpserts.isEmpty())
        assertEquals("download-1", plan.taskUpdates.single().taskId)
        assertEquals("download-1", plan.indexUpserts.single().taskId)
        assertEquals(1, plan.summary.updated)
        assertEquals(0, plan.summary.added)
    }

    @Test
    fun `superseded scan task is also detected when the index is missing`() {
        val file = mediaFile()
        val scanId = scannedTaskId(file.uri)
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = emptyList(),
            completedOutputs = listOf(
                CompletedOutputReference("download-1", file.uri, null),
                CompletedOutputReference(scanId, file.uri, null),
            ),
            now = 9_000,
        )

        assertEquals(listOf(scanId), plan.supersededScanTaskIds)
        assertEquals("download-1", plan.taskUpdates.single().taskId)
        assertEquals("download-1", plan.indexUpserts.single().taskId)
    }

    @Test
    fun `ignored tombstone is relinked when a live completed download references the uri`() {
        val file = mediaFile()
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = listOf(index(file, "download-1").copy(ignored = true, taskId = null, saveFolder = "")),
            completedOutputs = listOf(CompletedOutputReference("download-1", file.uri, null)),
            now = 9_000,
        )

        assertEquals(0, plan.summary.ignored)
        assertEquals(1, plan.summary.updated)
        val updated = plan.indexUpserts.single()
        assertFalse(updated.ignored)
        assertEquals("download-1", updated.taskId)
        assertEquals("Volumen", updated.saveFolder)
        assertEquals("download-1", plan.taskUpdates.single().taskId)
    }

    @Test
    fun `index pointing to a deleted task relinks to the live completed owner`() {
        val file = mediaFile()
        val plan = planMediaScan(
            saveFolder = "Volumen",
            files = listOf(file),
            previous = listOf(index(file, "deleted-task")),
            completedOutputs = listOf(CompletedOutputReference("download-1", file.uri, null)),
            now = 9_000,
        )

        assertEquals(0, plan.summary.ignored)
        assertEquals(1, plan.summary.updated)
        assertEquals("download-1", plan.indexUpserts.single().taskId)
        assertFalse(plan.indexUpserts.single().ignored)
    }

    @Test
    fun `scanned task ids are stable and local records are completed`() {
        val file = mediaFile()
        val plan = planMediaScan("Volumen", listOf(file), emptyList(), emptyList(), now = 9_000)
        val record = plan.taskUpserts.single()

        assertEquals(scannedTaskId(file.uri), record.id)
        assertEquals(record.id, plan.indexUpserts.single().taskId)
        assertEquals(DownloadStatus.COMPLETED.name, record.status)
        assertEquals("local-scan", record.extractor)
        assertEquals(MediaKind.VIDEO.name, record.mediaKind)
        assertEquals(file.sizeBytes, record.totalBytes)
        assertFalse(record.title.isBlank())
    }

    @Test
    fun `updating one output preserves a multi output download`() {
        val file = mediaFile()
        val other = DownloadOutput("other.mp4", "content://media/other")
        val task = DownloadTask(
            id = "download-1",
            request = DownloadRequest("https://example.com", "best", "Best", "Example"),
            status = DownloadStatus.COMPLETED,
            progress = DownloadProgress("download-1", totalBytes = 500),
            outputName = file.name,
            outputUri = file.uri,
            outputs = listOf(DownloadOutput(file.name, file.uri), other),
            createdAtEpochMs = 1,
        ).toEntity()

        val updated = task.withScannedOutput(file.copy(name = "renamed.mp4", sizeBytes = 200))

        assertEquals("renamed.mp4", updated.outputName)
        assertEquals(2, updated.indexedOutputs().size)
        assertTrue(updated.indexedOutputs().any { it.uri == other.uri })
        assertEquals(500L, updated.totalBytes)
        assertEquals(0L, updated.downloadedBytes)
    }

    @Test
    fun `updating a single output scanned record refreshes downloaded bytes`() {
        val file = mediaFile()
        val taskId = scannedTaskId(file.uri)
        val record = DownloadTask(
            id = taskId,
            request = DownloadRequest(
                url = file.uri,
                formatSelector = "scan",
                formatLabel = "MP4",
                title = file.name,
                extractor = "local-scan",
                engine = "local",
                mediaKind = file.mediaKind,
            ),
            status = DownloadStatus.COMPLETED,
            progress = DownloadProgress(taskId, downloadedBytes = file.sizeBytes, totalBytes = file.sizeBytes),
            outputName = file.name,
            outputUri = file.uri,
            outputs = listOf(DownloadOutput(file.name, file.uri)),
            createdAtEpochMs = file.modifiedAtEpochMs,
            completedAtEpochMs = file.modifiedAtEpochMs,
        ).toEntity()

        val updated = record.withScannedOutput(file.copy(sizeBytes = 321, modifiedAtEpochMs = 2_000))

        assertEquals(321L, updated.downloadedBytes)
        assertEquals(321L, updated.totalBytes)
        assertEquals(2_000L, updated.completedAtEpochMs)
    }

    @Test
    fun `classification uses MIME and extension without probing`() {
        assertEquals(MediaKind.GIF, mediaKindForScan("clip.gif", "application/octet-stream"))
        assertEquals(MediaKind.IMAGE, mediaKindForScan("animation.apng", "application/octet-stream"))
        assertEquals(MediaKind.IMAGE, mediaKindForScan("photo.avif", null))
        assertEquals(MediaKind.AUDIO, mediaKindForScan("song", "audio/mpeg"))
        assertEquals(MediaKind.VIDEO, mediaKindForScan("clip.mkv", "application/octet-stream"))
        assertNull(mediaKindForScan("notes.txt", "text/plain"))
    }

    private fun mediaFile() = ScannedMediaFile(
        uri = "content://media/external/downloads/1",
        name = "clip.mp4",
        sizeBytes = 100,
        modifiedAtEpochMs = 1_000,
        mimeType = "video/mp4",
        mediaKind = MediaKind.VIDEO,
    )

    private fun index(file: ScannedMediaFile, taskId: String) = MediaScanIndexEntity(
        uri = file.uri,
        name = file.name,
        sizeBytes = file.sizeBytes,
        modifiedAtEpochMs = file.modifiedAtEpochMs,
        mimeType = file.mimeType,
        mediaKind = file.mediaKind.name,
        taskId = taskId,
        ignored = false,
        lastSeenAtEpochMs = 1_000,
        saveFolder = "Volumen",
    )
}
