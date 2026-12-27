package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun segmentSplitEnablementUsesOutputMillisecondsAtNonUnitSpeed() {
        val fast = TrimSegment("fast", 0, 1_000, speed = 4f)
        assertFalse(fast.canSplitAtSourcePosition(200))
        assertTrue(fast.canSplitAtSourcePosition(400))
        assertNull(listOf(fast).splitAtSourcePosition("fast", 200))
        val split = requireNotNull(listOf(fast).splitAtSourcePosition("fast", 400))
        assertEquals(100L, split[0].outputDurationMs)
        assertEquals(150L, split[1].outputDurationMs)
        assertTrue(TrimSegment("slow", 0, 100, speed = 0.25f).canSplitAtSourcePosition(50))
        assertFalse(fast.canSplitAtSourcePosition(0))
        assertFalse(fast.canSplitAtSourcePosition(1_000))
    }
}
