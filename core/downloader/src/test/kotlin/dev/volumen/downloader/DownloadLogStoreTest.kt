package dev.volumen.downloader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadLogStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `redacts credentials queries and fragments case insensitively`() {
        val redacted = DownloadLogStore.redactLogMessage(
            "GET HTTPS://alice:secret@example.com/video?token=abc#frag and http://bob@example.com/a?x=1",
        )

        assertEquals(
            "GET HTTPS://<redacted>@example.com/video?<redacted>#<redacted> and http://<redacted>@example.com/a?<redacted>",
            redacted,
        )
        assertFalse(redacted.contains("secret"))
        assertFalse(redacted.contains("abc"))
        assertFalse(redacted.contains("frag"))
        assertFalse(redacted.contains("bob"))
    }

    @Test
    fun `prunes oldest logs when the file count cap is exceeded`() {
        val root = temporaryFolder.newFolder("logs")
        val files = (0 until 5).map { index ->
            File(root, "log-$index.log").apply {
                writeText("x".repeat(10))
                setLastModified(1_000L + index * 1_000L)
            }
        }

        val removed = DownloadLogStore.pruneLogs(root, keep = files.last(), maxFiles = 2, maxTotalBytes = Long.MAX_VALUE)

        assertEquals(3, removed)
        assertEquals(listOf("log-3.log", "log-4.log"), root.listFiles()!!.map { it.name }.sorted())
    }

    @Test
    fun `prunes oldest logs when the total size cap is exceeded`() {
        val root = temporaryFolder.newFolder("logs-size")
        (0 until 3).forEach { index ->
            File(root, "task-$index.log").apply {
                writeText("x".repeat(100))
                setLastModified(1_000L + index * 1_000L)
            }
        }

        val removed = DownloadLogStore.pruneLogs(
            root,
            keep = File(root, "task-2.log"),
            maxFiles = 10,
            maxTotalBytes = 150,
        )

        assertEquals(2, removed)
        assertEquals(listOf("task-2.log"), root.listFiles()!!.map { it.name })
    }

    @Test
    fun `task id validation rejects traversal and overlong names`() {
        assertTrue(DownloadLogStore.TASK_ID_PATTERN.matches("a-f0-9-"))
        assertFalse(DownloadLogStore.TASK_ID_PATTERN.matches("../secret"))
        assertFalse(DownloadLogStore.TASK_ID_PATTERN.matches("a".repeat(65)))
        assertFalse(DownloadLogStore.TASK_ID_PATTERN.matches(""))
    }
}
