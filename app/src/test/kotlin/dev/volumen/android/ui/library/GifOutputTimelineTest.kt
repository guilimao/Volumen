package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GifOutputTimelineTest {
    @Test
    fun cumulativeFrameRangesMatchRoundedSegmentDurationExactly() {
        val segment = TrimSegment("gif", 0, 1_000, speed = 3f)
        val ranges = (0 until 10).map { index ->
            requireNotNull(
                gifFrameOutputRange(
                    segment = segment,
                    segmentOutputStartMs = 0,
                    overlapStartMs = index * 100L,
                    overlapEndMs = (index + 1) * 100L,
                ),
            )
        }
        assertEquals(333L, ranges.sumOf { it.last - it.first + 1 })
        assertEquals(0L..32L, ranges.first())
        assertEquals(300L..332L, ranges.last())
        assertEquals(333L, ranges.last().last + 1)
    }

    @Test
    fun collapsedSubMillisecondOutputFramesAreSkippedWithoutShiftingLaterFrames() {
        val segment = TrimSegment("gif", 0, 2, speed = 4f)
        assertNull(gifFrameOutputRange(segment, 0, overlapStartMs = 0, overlapEndMs = 1))
        assertEquals(0L..0L, gifFrameOutputRange(segment, 0, overlapStartMs = 1, overlapEndMs = 2))
    }
}
