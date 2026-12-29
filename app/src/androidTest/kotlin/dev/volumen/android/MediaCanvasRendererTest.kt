package dev.volumen.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.volumen.android.ui.library.CanvasPoint
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasOverlay
import dev.volumen.android.ui.library.MediaCanvasRenderer
import dev.volumen.android.ui.library.MediaCanvasType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaCanvasRendererTest {
    @Test
    fun renderReturnsNullForEmptyInputAndTransparentArgbBitmapForLayers() {
        assertNull(MediaCanvasRenderer.render(emptyList(), width = 160, height = 120))

        val item = MediaCanvasItem(
            id = "rectangle",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.2f,
            y = 0.2f,
            width = 0.4f,
            height = 0.3f,
        )
        val bitmap = requireNotNull(MediaCanvasRenderer.render(listOf(item), width = 160, height = 120))
        try {
            assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
            assertEquals(0, bitmap.getPixel(0, 0))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun everyPrimitiveTypeDrawsVisiblePixels() {
        val items = listOf(
            MediaCanvasItem(
                id = "stroke",
                type = MediaCanvasType.STROKE,
                startMs = 0,
                endMs = 1_000,
                color = Color.RED,
                strokeWidth = 0.02f,
                points = listOf(CanvasPoint(0.1f, 0.1f), CanvasPoint(0.9f, 0.9f)),
            ),
            MediaCanvasItem(
                id = "rectangle",
                type = MediaCanvasType.RECTANGLE,
                startMs = 0,
                endMs = 1_000,
                color = Color.GREEN,
                strokeWidth = 0.02f,
                x = 0.2f,
                y = 0.2f,
                width = 0.4f,
                height = 0.3f,
            ),
            MediaCanvasItem(
                id = "ellipse",
                type = MediaCanvasType.ELLIPSE,
                startMs = 0,
                endMs = 1_000,
                color = Color.BLUE,
                strokeWidth = 0.02f,
                x = 0.2f,
                y = 0.2f,
                width = 0.4f,
                height = 0.3f,
            ),
            MediaCanvasItem(
                id = "text",
                type = MediaCanvasType.TEXT,
                startMs = 0,
                endMs = 1_000,
                color = Color.WHITE,
                strokeWidth = 0.01f,
                x = 0.1f,
                y = 0.1f,
                width = 0.8f,
                height = 0.4f,
                text = "First\nSecond",
            ),
        )

        for (item in items) {
            val bitmap = requireNotNull(
                MediaCanvasRenderer.render(listOf(item), width = 160, height = 120),
            )
            try {
                assertEquals(0, bitmap.getPixel(0, 0))
                assertTrue("${item.type} drew no visible pixels", visiblePixelCount(bitmap) > 0)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test
    fun wrappedTextInSmallBoxStillDrawsVisiblePixels() {
        val item = MediaCanvasItem(
            id = "title",
            type = MediaCanvasType.TEXT,
            startMs = 0,
            endMs = 1_000,
            color = Color.MAGENTA,
            x = 0.05f,
            y = 0.1f,
            width = 0.9f,
            height = 0.8f,
            text = "HELLO",
        )
        val bitmap = requireNotNull(MediaCanvasRenderer.render(listOf(item), width = 64, height = 64))
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val magenta = pixels.count { pixel ->
                val red = pixel shr 16 and 0xFF
                val green = pixel shr 8 and 0xFF
                val blue = pixel and 0xFF
                red > 180 && blue > 180 && green < 100
            }
            assertTrue("Expected magenta text pixels, got $magenta", magenta > 100)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun textVisualBoundsHugTheGlyphsAndCanMoveToTheCanvasBottom() {
        val item = MediaCanvasItem(
            id = "title",
            type = MediaCanvasType.TEXT,
            startMs = 0,
            endMs = 1_000,
            color = Color.WHITE,
            strokeWidth = 0.01f,
            x = 0.1f,
            y = 0.7f,
            width = 0.7f,
            height = 0.22f,
            text = "HELLO",
        )
        val bounds = requireNotNull(MediaCanvasRenderer.visualBounds(item, width = 320, height = 180))
        assertTrue(
            "Text frame height ${bounds.bottom - bounds.top} should hug the glyphs, not the box",
            bounds.bottom - bounds.top < item.height * 0.8f,
        )
        assertTrue(
            "Text frame width ${bounds.right - bounds.left} should hug the glyphs",
            bounds.right - bounds.left < item.width * 0.8f,
        )

        val moved = item.movedBy(0f, 1f, boundsOverride = bounds)
        assertTrue("Text should move down", moved.y > item.y)
        assertTrue(
            "The layout box may extend below the canvas once the ink reaches the bottom",
            moved.y + moved.height > 1f,
        )
        val movedBounds = requireNotNull(
            MediaCanvasRenderer.visualBounds(moved, width = 320, height = 180),
        )
        assertTrue("Visible text must stay inside the canvas", movedBounds.bottom <= 1.001f)

        val pinned = moved.movedBy(0f, 1f, boundsOverride = movedBounds)
        assertEquals(moved.y, pinned.y, 0.0001f)
    }

    @Test
    fun overlayDrawsActiveTextAtTimelinePosition() {
        val item = MediaCanvasItem(
            id = "title",
            type = MediaCanvasType.TEXT,
            startMs = 300,
            endMs = 450,
            color = Color.MAGENTA,
            x = 0.05f,
            y = 0.1f,
            width = 0.9f,
            height = 0.8f,
            text = "HELLO",
        )
        val overlay = MediaCanvasOverlay(listOf(item))
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            overlay.onDraw(Canvas(bitmap), 100_000L)
            assertEquals(0, magentaCount(bitmap))
            overlay.onDraw(Canvas(bitmap), 400_000L)
            val count = magentaCount(bitmap)
            assertTrue("Expected overlay text pixels, got $count", count > 10)
        } finally {
            bitmap.recycle()
        }
    }

    private fun magentaCount(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { pixel ->
            val red = pixel shr 16 and 0xFF
            val green = pixel shr 8 and 0xFF
            val blue = pixel and 0xFF
            red > 180 && blue > 180 && green < 100
        }
    }

    @Test
    fun drawPreservesCallerBitmapAndExistingPixels() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            val item = MediaCanvasItem(
                id = "rectangle",
                type = MediaCanvasType.RECTANGLE,
                startMs = 0,
                endMs = 1_000,
                color = Color.RED,
                strokeWidth = 0.03f,
                x = 0.2f,
                y = 0.2f,
                width = 0.4f,
                height = 0.4f,
            )

            MediaCanvasRenderer.draw(Canvas(bitmap), listOf(item), width = 64, height = 64)

            assertFalse(bitmap.isRecycled)
            assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
            assertTrue(visiblePixelCount(bitmap) > 0)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun boundsActivityAndMovementStayWithinCanvas() {
        val stroke = MediaCanvasItem(
            id = "stroke",
            type = MediaCanvasType.STROKE,
            startMs = 100,
            endMs = 200,
            strokeWidth = 0.01f,
            points = listOf(CanvasPoint(0.2f, 0.2f), CanvasPoint(0.4f, 0.4f)),
        )
        val bounds = requireNotNull(stroke.bounds)
        assertEquals(0.195f, bounds.left, 0.00001f)
        assertEquals(0.195f, bounds.top, 0.00001f)
        assertEquals(0.405f, bounds.right, 0.00001f)
        assertEquals(0.405f, bounds.bottom, 0.00001f)
        val wideVideoBounds = requireNotNull(stroke.boundsForVideo(width = 200, height = 100))
        assertEquals(0.1975f, wideVideoBounds.left, 0.00001f)
        assertEquals(0.195f, wideVideoBounds.top, 0.00001f)
        assertEquals(0.4025f, wideVideoBounds.right, 0.00001f)
        assertEquals(0.405f, wideVideoBounds.bottom, 0.00001f)
        assertFalse(stroke.isActiveAt(99))
        assertTrue(stroke.isActiveAt(100))
        assertTrue(stroke.isActiveAt(199))
        assertFalse(stroke.isActiveAt(200))

        val movedStroke = stroke.movedBy(10f, 10f)
        assertTrue(movedStroke.points.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals(1f, movedStroke.points.maxOf { it.x }, 0f)
        assertEquals(1f, movedStroke.points.maxOf { it.y }, 0f)

        val rectangle = MediaCanvasItem(
            id = "rectangle",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.7f,
            y = 0.7f,
            width = 0.2f,
            height = 0.2f,
        )
        val movedRightAndDown = rectangle.movedBy(10f, 10f)
        assertEquals(0.8f, movedRightAndDown.x, 0f)
        assertEquals(0.8f, movedRightAndDown.y, 0f)
        val movedLeftAndUp = rectangle.movedBy(-10f, -10f)
        assertEquals(0f, movedLeftAndUp.x, 0f)
        assertEquals(0f, movedLeftAndUp.y, 0f)

        val resized = rectangle.resizedTo(1f, 1f)
        assertEquals(0.3f, resized.width, 0.00001f)
        assertEquals(0.3f, resized.height, 0.00001f)
        assertEquals(1f, resized.x + resized.width, 0.00001f)
        assertEquals(1f, resized.y + resized.height, 0.00001f)
    }

    private fun visiblePixelCount(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.alpha(it) != 0 }
    }
}
