package dev.volumen.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadEventParserTest {
    @Test
    fun `parses progress with an unknown total`() {
        val event = DownloadEventParser.parse(
            """{"type":"progress","task_id":"abc","downloaded_bytes":12,"total_bytes":null,"speed":3.5,"eta":9,"fragment_index":1,"fragment_count":4}""",
        ) as DownloadEngineEvent.Progress
        assertEquals(12L, event.progress.downloadedBytes)
        assertNull(event.progress.totalBytes)
        assertEquals(3.5, event.progress.speedBytesPerSecond!!, 0.01)
        assertEquals(1, event.progress.fragmentIndex)
    }

    @Test
    fun `ignores malformed or unrelated events`() {
        assertNull(DownloadEventParser.parse("not-json"))
        assertNull(DownloadEventParser.parse("""{"type":"heartbeat","task_id":"abc"}"""))
        assertNull(DownloadEventParser.parse("""{"type":"progress"}"""))
    }
}
