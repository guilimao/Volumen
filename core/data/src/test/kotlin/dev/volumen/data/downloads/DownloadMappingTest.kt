package dev.volumen.data.downloads

import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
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
                engine = "gallery-dl",
                mediaKind = MediaKind.GALLERY,
                directUrl = "https://example.com/a.png",
                directExtension = "png",
            ),
            status = DownloadStatus.RUNNING,
            progress = DownloadProgress("download-id", 12, 100, 4.0, 22, 1, 3),
            createdAtEpochMs = 123,
            outputs = listOf(DownloadOutput("a.png", "content://media/1")),
        )
        assertEquals(task, task.toEntity().toDomain())
    }
}
