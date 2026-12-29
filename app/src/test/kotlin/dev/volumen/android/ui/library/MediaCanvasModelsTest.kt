package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCanvasModelsTest {
    @Test
    fun dragRectClampsAtEveryCanvasCornerAndProducesValidGeometry() {
        val coordinates = listOf(0f, 0.001f, 0.5f, 0.999f, 1f)
        for (sx in coordinates) {
            for (sy in coordinates) {
                for (ex in coordinates) {
                    for (ey in coordinates) {
                        val rect = canvasDragRect(CanvasPoint(sx, sy), CanvasPoint(ex, ey))
                        assertTrue(rect.x >= 0f && rect.y >= 0f)
                        assertTrue(rect.x < 1f && rect.y < 1f)
                        assertTrue(rect.width > 0f && rect.height > 0f)
                        assertTrue(rect.x + rect.width <= 1.00001f)
                        assertTrue(rect.y + rect.height <= 1.00001f)
                        val item = MediaCanvasItem(
                            id = "drag",
                            type = MediaCanvasType.RECTANGLE,
                            startMs = 0L,
                            endMs = 1_000L,
                            x = rect.x,
                            y = rect.y,
                            width = rect.width,
                            height = rect.height,
                        )
                        assertTrue(item.x + item.width <= 1.00001f)
                        assertTrue(item.y + item.height <= 1.00001f)
                    }
                }
            }
        }
    }

    @Test
    fun dragRectMatchesNormalizedDragDirection() {
        val forward = canvasDragRect(CanvasPoint(0.2f, 0.3f), CanvasPoint(0.7f, 0.8f))
        assertEquals(0.2f, forward.x, 0.0001f)
        assertEquals(0.3f, forward.y, 0.0001f)
        assertEquals(0.5f, forward.width, 0.0001f)
        assertEquals(0.5f, forward.height, 0.0001f)
        val backward = canvasDragRect(CanvasPoint(0.7f, 0.8f), CanvasPoint(0.2f, 0.3f))
        assertEquals(forward, backward)
    }

    @Test
    fun moveAndResizeClampGeometryAtTheCanvasEdge() {
        val edge = MediaCanvasItem(
            id = "edge",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 1_000L,
            x = 0.8f,
            y = 0.8f,
            width = 0.2f,
            height = 0.2f,
        )
        val moved = edge.movedBy(0.5f, 0.5f)
        assertEquals(0.8f, moved.x, 0.0001f)
        assertEquals(0.8f, moved.y, 0.0001f)
        assertTrue(moved.x + moved.width <= 1.00001f)
        assertTrue(moved.y + moved.height <= 1.00001f)
        val resized = edge.resizedTo(0.6f, 0.6f)
        assertEquals(0.2f, resized.width, 0.0001f)
        assertEquals(0.2f, resized.height, 0.0001f)
        assertTrue(resized.x + resized.width <= 1.00001f)
        val clamped = MediaCanvasItem(
            id = "clamp",
            type = MediaCanvasType.ELLIPSE,
            startMs = 0L,
            endMs = 1_000L,
            x = 0.9999995f,
            y = 0.9999995f,
            width = 0.000001f,
            height = 0.000001f,
        ).clampedGeometry()
        assertTrue(clamped.x < 1f && clamped.y < 1f)
        assertTrue(clamped.width > 0f && clamped.height > 0f)
        assertTrue(clamped.x + clamped.width <= 1.00001f)
        assertTrue(clamped.y + clamped.height <= 1.00001f)
    }

    @Test
    fun wrappedTextFontSizeScalesWithMeasuredLineCount() {
        assertEquals(80f, canvasTextFontSizePx(100f, 1), 0.0001f)
        assertEquals(40f, canvasTextFontSizePx(100f, 2), 0.0001f)
        assertEquals(1f, canvasTextFontSizePx(0f, 100), 0.0001f)
        assertTrue(canvasTextFontSizePx(100f, 3) < canvasTextFontSizePx(100f, 2))
    }

    @Test
    fun textLayoutBoxMayExtendBelowCanvasWhileItsStartStaysInside() {
        val item = MediaCanvasItem(
            id = "text",
            type = MediaCanvasType.TEXT,
            startMs = 0L,
            endMs = 1_000L,
            x = 0.1f,
            y = 0.9f,
            width = 0.7f,
            height = 0.22f,
            text = "HELLO",
        )
        assertTrue(item.y + item.height > 1f)
        assertTrue(item.x in 0f..1f && item.y in 0f..1f)
    }
}
