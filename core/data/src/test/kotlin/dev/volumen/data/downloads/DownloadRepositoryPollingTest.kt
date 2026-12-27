package dev.volumen.data.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRepositoryPollingTest {
    private fun signature(
        total: Long = 0,
        queued: Long = 0,
        running: Long = 0,
        completed: Long = 0,
        failed: Long = 0,
        paused: Long = 0,
        cancelled: Long = 0,
        maxCompletedAt: Long? = null,
        maxCreatedAt: Long? = null,
    ) = TaskPollSignature(
        total = total,
        queued = queued,
        running = running,
        completed = completed,
        failed = failed,
        paused = paused,
        cancelled = cancelled,
        maxCompletedAt = maxCompletedAt,
        maxCreatedAt = maxCreatedAt,
    )

    @Test
    fun `first poll always emits the current list`() {
        assertTrue(shouldEmitPoll(previous = null, current = signature(), wasActive = false))
    }

    @Test
    fun `steady idle library does not reread the table`() {
        val idle = signature(total = 3, completed = 2, failed = 1, maxCompletedAt = 100, maxCreatedAt = 50)
        assertFalse(idle.hasActiveTask)
        assertFalse(shouldEmitPoll(previous = idle, current = idle.copy(), wasActive = false))
    }

    @Test
    fun `fast queued running completed transition between polls still emits`() {
        val before = signature(total = 1, queued = 1, maxCreatedAt = 10)
        val after = signature(total = 1, completed = 1, maxCompletedAt = 20, maxCreatedAt = 10)
        assertFalse(after.hasActiveTask)
        assertTrue(shouldEmitPoll(previous = before, current = after, wasActive = false))
    }

    @Test
    fun `inactive paused to cancelled transition emits`() {
        val before = signature(total = 1, paused = 1, maxCreatedAt = 10)
        val after = signature(total = 1, cancelled = 1, maxCreatedAt = 10)
        assertTrue(shouldEmitPoll(previous = before, current = after, wasActive = false))
    }

    @Test
    fun `deleting an idle record changes the signature`() {
        val before = signature(total = 2, completed = 2, maxCompletedAt = 30, maxCreatedAt = 10)
        val after = signature(total = 1, completed = 1, maxCompletedAt = 20, maxCreatedAt = 10)
        assertTrue(shouldEmitPoll(previous = before, current = after, wasActive = false))
    }

    @Test
    fun `active tasks always emit and the active to idle edge emits once more`() {
        val running = signature(total = 1, running = 1, maxCreatedAt = 10)
        assertTrue(running.hasActiveTask)
        assertTrue(shouldEmitPoll(previous = running, current = running.copy(), wasActive = true))
        val idle = signature(total = 1, completed = 1, maxCompletedAt = 20, maxCreatedAt = 10)
        assertTrue(shouldEmitPoll(previous = running, current = idle, wasActive = true))
        // Even if the signature matched, the edge from active to idle emits one final read.
        assertTrue(shouldEmitPoll(previous = idle, current = idle, wasActive = true))
        assertFalse(idle.hasActiveTask)
    }
}
