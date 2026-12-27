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

    @Test
    fun `clamps oversized fragment counters and drops negative values`() {
        val clamped = DownloadEventParser.parse(
            """{"type":"progress","task_id":"abc","downloaded_bytes":1,"fragment_index":4294967297,"fragment_count":-3}""",
        ) as DownloadEngineEvent.Progress
        assertEquals(Int.MAX_VALUE, clamped.progress.fragmentIndex)
        assertNull(clamped.progress.fragmentCount)

        val large = DownloadEventParser.parse(
            """{"type":"progress","task_id":"abc","downloaded_bytes":1,"fragment_index":-1,"fragment_count":9999999999}""",
        ) as DownloadEngineEvent.Progress
        assertNull(large.progress.fragmentIndex)
        assertEquals(Int.MAX_VALUE, large.progress.fragmentCount)
    }
}
