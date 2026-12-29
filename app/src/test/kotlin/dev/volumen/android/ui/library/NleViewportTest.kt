package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NleViewportTest {
    @Test
    fun zoomKeepsVisiblePlayheadUnderTheSameViewportPixel() {
        val scroll = nleScrollForZoom(
            oldPixelsPerMs = 0.1f,
            newPixelsPerMs = 0.2f,
            scrollOffsetPx = 2_000f,
            viewportWidthPx = 1_000,
            playheadMs = 25_000L,
            contentDurationMs = 100_000L,
            density = 1f,
        )
        // The playhead was at viewport x=500 (25_000*0.1 - 2_000). It must stay there.
        assertEquals(4_500f, scroll, 0.001f)
    }

    @Test
    fun zoomClampsAtBothTimelineBoundaries() {
        assertEquals(
            0f,
            nleScrollForZoom(
                oldPixelsPerMs = 0.1f,
                newPixelsPerMs = 0.2f,
                scrollOffsetPx = 0f,
                viewportWidthPx = 1_000,
                playheadMs = 0L,
                contentDurationMs = 100_000L,
                density = 1f,
            ),
            0.001f,
        )
        // Zooming out near the start must not expose negative scroll.
        assertEquals(
            0f,
            nleScrollForZoom(
                oldPixelsPerMs = 0.1f,
                newPixelsPerMs = 0.05f,
                scrollOffsetPx = 0f,
                viewportWidthPx = 1_000,
                playheadMs = 1_000L,
                contentDurationMs = 100_000L,
                density = 1f,
            ),
            0.001f,
        )
        // At the end, the playhead is pinned to the right edge and scroll reaches the new max.
        assertEquals(
            19_000f,
            nleScrollForZoom(
                oldPixelsPerMs = 0.1f,
                newPixelsPerMs = 0.2f,
                scrollOffsetPx = 9_000f,
                viewportWidthPx = 1_000,
                playheadMs = 100_000L,
                contentDurationMs = 100_000L,
                density = 1f,
            ),
            0.001f,
        )
    }

    @Test
    fun zoomUsesViewportCenterWhenPlayheadIsOffScreen() {
        val scroll = nleScrollForZoom(
            oldPixelsPerMs = 0.1f,
            newPixelsPerMs = 0.2f,
            scrollOffsetPx = 5_000f,
            viewportWidthPx = 1_000,
            playheadMs = 10_000L,
            contentDurationMs = 100_000L,
            density = 1f,
        )
        // Old center was 55_000 ms; new center must remain 55_000 ms.
        assertEquals(10_500f, scroll, 0.001f)
    }

    @Test
    fun viewportResizeKeepsTheSameCenterTimeAcrossRotation() {
        val scroll = nleScrollForViewportResize(
            oldScrollOffsetPx = 3_000f,
            oldViewportWidthPx = 1_000,
            newViewportWidthPx = 600,
            oldPixelsPerMs = 0.1f,
            newPixelsPerMs = 0.1f,
            contentDurationMs = 100_000L,
            density = 1f,
        )
        // Center was (3000+500)/0.1 = 35_000 ms; with a 600px viewport scroll is 3500-300.
        assertEquals(3_200f, scroll, 0.001f)
    }

    @Test
    fun viewportResizeHandlesSimultaneousZoomClamp() {
        val scroll = nleScrollForViewportResize(
            oldScrollOffsetPx = 3_000f,
            oldViewportWidthPx = 1_000,
            newViewportWidthPx = 600,
            oldPixelsPerMs = 0.1f,
            newPixelsPerMs = 0.05f,
            contentDurationMs = 100_000L,
            density = 1f,
        )
        assertEquals(1_450f, scroll, 0.001f)
    }

    @Test
    fun canvasLanesSeparateOverlappingItemsAndReuseFinishedLanes() {
        val a = canvasItem("a", 0L, 1_000L)
        val b = canvasItem("b", 500L, 1_500L)
        val c = canvasItem("c", 1_000L, 2_000L)
        val d = canvasItem("d", 1_600L, 1_800L)

        val lanes = nleCanvasLanes(listOf(d, c, b, a))

        assertEquals(2, lanes.size)
        assertEquals(listOf("a", "c"), lanes[0].map { it.id })
        assertEquals(listOf("b", "d"), lanes[1].map { it.id })
        lanes.forEach { lane ->
            lane.zipWithNext().forEach { (first, second) ->
                assertTrue("${first.id} and ${second.id} overlap", first.endMs <= second.startMs)
            }
        }
        assertEquals(setOf("a", "b", "c", "d"), lanes.flatten().map { it.id }.toSet())
        assertTrue(nleCanvasLanes(emptyList()).isEmpty())
    }

    @Test
    fun canvasLanesCreateOneRowPerSimultaneousLayer() {
        val lanes = nleCanvasLanes(
            listOf(
                canvasItem("one", 0L, 3_000L),
                canvasItem("two", 500L, 2_500L),
                canvasItem("three", 1_000L, 2_000L),
            ),
        )
        assertEquals(3, lanes.size)
        assertEquals(listOf("one"), lanes[0].map { it.id })
        assertEquals(listOf("two"), lanes[1].map { it.id })
        assertEquals(listOf("three"), lanes[2].map { it.id })
    }

    private fun canvasItem(id: String, startMs: Long, endMs: Long) = MediaCanvasItem(
        id = id,
        type = MediaCanvasType.RECTANGLE,
        startMs = startMs,
        endMs = endMs,
        x = 0.1f,
        y = 0.1f,
        width = 0.2f,
        height = 0.2f,
    )
}
