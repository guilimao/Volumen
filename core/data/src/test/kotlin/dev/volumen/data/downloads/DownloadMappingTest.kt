package dev.volumen.data.downloads

import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadMappingTest {
    @Test
    fun `database mapping preserves progress and request`() {
        val task = DownloadTask(
            id = "download-id",
            request = DownloadRequest(
                url = "https://example.com/watch",
                formatSelector = "best",
                formatLabel = "Best compatible",
                title = "Example",
            ),
            status = DownloadStatus.RUNNING,
            progress = DownloadProgress("download-id", 12, 100, 4.0, 22, 1, 3),
            createdAtEpochMs = 123,
        )
        assertEquals(task, task.toEntity().toDomain())
    }
}
