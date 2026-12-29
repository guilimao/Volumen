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
import dev.volumen.android.ui.library.NleTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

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

    @Test
    fun mergedStrokeDrawsEverySubPathAndRefreshesCacheWhenPathsChange() {
        val firstStroke = listOf(CanvasPoint(0.1f, 0.2f), CanvasPoint(0.35f, 0.2f))
        val secondStroke = listOf(CanvasPoint(0.65f, 0.8f), CanvasPoint(0.9f, 0.8f))
        val merged = MediaCanvasItem(
            id = "merged-stroke",
            type = MediaCanvasType.STROKE,
            startMs = 0,
            endMs = 1_000,
            color = Color.RED,
            strokeWidth = 0.03f,
            points = firstStroke,
            additionalStrokes = listOf(secondStroke),
        )

        // Bounds cover every sub-path so hit testing and selection can see the merged clip.
        val bounds = requireNotNull(merged.bounds)
        assertEquals(0.085f, bounds.left, 0.0001f)
        assertEquals(0.185f, bounds.top, 0.0001f)
        assertEquals(0.915f, bounds.right, 0.0001f)
        assertEquals(0.815f, bounds.bottom, 0.0001f)
        val videoBounds = requireNotNull(merged.boundsForVideo(width = 200, height = 200))
        assertEquals(0.085f, videoBounds.left, 0.0001f)
        assertEquals(0.915f, videoBounds.right, 0.0001f)

        val mergedBitmap = requireNotNull(
            MediaCanvasRenderer.render(listOf(merged), width = 200, height = 200),
        )
        try {
            assertTrue("first sub-path should draw", hasVisiblePixelNear(mergedBitmap, 0.2f, 0.2f))
            assertTrue("second sub-path should draw", hasVisiblePixelNear(mergedBitmap, 0.8f, 0.8f))
            assertFalse(
                "merged sub-paths must not be joined by a connecting segment",
                hasVisiblePixelNear(mergedBitmap, 0.5f, 0.5f, radiusPx = 4),
            )
        } finally {
            mergedBitmap.recycle()
        }

        // The layer cache keys on the whole item, so dropping additionalStrokes must invalidate it.
        val firstOnly = merged.copy(additionalStrokes = emptyList())
        val firstBitmap = requireNotNull(
            MediaCanvasRenderer.render(listOf(firstOnly), width = 200, height = 200),
        )
        try {
            assertTrue(hasVisiblePixelNear(firstBitmap, 0.2f, 0.2f))
            assertFalse(hasVisiblePixelNear(firstBitmap, 0.8f, 0.8f))
        } finally {
            firstBitmap.recycle()
        }
        val mergedAgain = requireNotNull(
            MediaCanvasRenderer.render(listOf(merged), width = 200, height = 200),
        )
        try {
            assertTrue(
                "cache must redraw restored sub-paths",
                hasVisiblePixelNear(mergedAgain, 0.8f, 0.8f),
            )
        } finally {
            mergedAgain.recycle()
        }
    }

    @Test
    fun overlayResolvesShapeKeyframesAtPresentationTime() {
        val base = MediaCanvasItem(
            id = "animated-rect",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 2_000,
            color = Color.RED,
            strokeWidth = 0.04f,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        val animated = base
            .upsertCanvasKeyframe(0L, base.geometryTransform())
            .upsertCanvasKeyframe(1_000L, NleTransform(0.6f, 0.6f, 0.3f, 0.3f))
        val overlay = MediaCanvasOverlay(listOf(animated))
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        try {
            // Start keyframe: left edge at x=20px, y 20..60px.
            overlay.onDraw(Canvas(bitmap), 0L)
            assertTrue("start frame should draw the base position", hasVisiblePixelNear(bitmap, 0.1f, 0.2f))
            assertFalse("start frame must not draw the end position", hasVisiblePixelNear(bitmap, 0.6f, 0.75f))

            // Quarter way: smoothstep(0.25)=0.15625 puts the left edge at x~0.178 (35.6px).
            overlay.onDraw(Canvas(bitmap), 250_000L)
            assertTrue(
                "intermediate frame should follow smoothstep interpolation",
                hasVisiblePixelNear(bitmap, 0.18f, 0.23f, radiusPx = 3),
            )
            assertFalse(
                "intermediate frame must clear the start position",
                hasVisiblePixelNear(bitmap, 0.1f, 0.2f),
            )

            // Halfway: smoothstep(0.5)=0.5 moves the rect to x=0.35, y=0.35, w=0.25, h=0.25.
            overlay.onDraw(Canvas(bitmap), 500_000L)
            assertTrue(hasVisiblePixelNear(bitmap, 0.35f, 0.45f))
            assertFalse(hasVisiblePixelNear(bitmap, 0.1f, 0.2f))

            // End keyframe: x=0.6 (120px), y 120..180px.
            overlay.onDraw(Canvas(bitmap), 1_000_000L)
            assertTrue("end frame should draw the end position", hasVisiblePixelNear(bitmap, 0.6f, 0.75f))
            assertFalse("end frame must clear the start position", hasVisiblePixelNear(bitmap, 0.1f, 0.2f))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun curveAndArrowRenderInsideTheirBounds() {
        val curve = MediaCanvasItem(
            id = "curve",
            type = MediaCanvasType.CURVE,
            startMs = 0,
            endMs = 1_000,
            color = Color.RED,
            strokeWidth = 0.02f,
            x = 0.2f,
            y = 0.2f,
            width = 0.6f,
            height = 0.6f,
        )
        val curveBounds = requireNotNull(
            MediaCanvasRenderer.visualBounds(curve, width = 200, height = 200),
        )
        assertEquals(0.19f, curveBounds.left, 0.0001f)
        assertEquals(0.19f, curveBounds.top, 0.0001f)
        assertEquals(0.81f, curveBounds.right, 0.0001f)
        assertEquals(0.81f, curveBounds.bottom, 0.0001f)
        val curveBitmap = requireNotNull(
            MediaCanvasRenderer.render(listOf(curve), width = 200, height = 200),
        )
        try {
            // The S-curve runs from bottom-left to top-right through the center of its bounds.
            assertTrue(
                "curve should draw through its center",
                hasVisiblePixelNear(curveBitmap, 0.5f, 0.5f),
            )
            assertFalse(hasVisiblePixelNear(curveBitmap, 0.1f, 0.1f))
            assertFalse(hasVisiblePixelNear(curveBitmap, 0.9f, 0.9f))
        } finally {
            curveBitmap.recycle()
        }

        val arrow = MediaCanvasItem(
            id = "arrow",
            type = MediaCanvasType.ARROW,
            startMs = 0,
            endMs = 1_000,
            color = Color.RED,
            strokeWidth = 0.02f,
            x = 0.2f,
            y = 0.2f,
            width = 0.6f,
            height = 0.6f,
        )
        val arrowBounds = requireNotNull(
            MediaCanvasRenderer.visualBounds(arrow, width = 200, height = 200),
        )
        assertEquals(0.19f, arrowBounds.left, 0.0001f)
        assertEquals(0.81f, arrowBounds.right, 0.0001f)
        val arrowBitmap = requireNotNull(
            MediaCanvasRenderer.render(listOf(arrow), width = 200, height = 200),
        )
        try {
            // Diagonal shaft plus the two arrowhead wings near the top-right corner.
            assertTrue(
                "arrow shaft should cross the center",
                hasVisiblePixelNear(arrowBitmap, 0.5f, 0.5f),
            )
            assertTrue(
                "arrowhead top wing",
                hasVisiblePixelNear(arrowBitmap, 0.7f, 0.2f),
            )
            assertTrue(
                "arrowhead right wing",
                hasVisiblePixelNear(arrowBitmap, 0.8f, 0.3f),
            )
            assertFalse(hasVisiblePixelNear(arrowBitmap, 0.1f, 0.1f))
            assertFalse(hasVisiblePixelNear(arrowBitmap, 0.9f, 0.9f))
        } finally {
            arrowBitmap.recycle()
        }
    }

    @Test
    fun arrowKeyframesMoveGeometryAtPresentationTime() {
        val base = MediaCanvasItem(
            id = "animated-arrow",
            type = MediaCanvasType.ARROW,
            startMs = 0,
            endMs = 2_000,
            color = Color.RED,
            strokeWidth = 0.03f,
            x = 0.1f,
            y = 0.1f,
            width = 0.3f,
            height = 0.3f,
        )
        val animated = base
            .upsertCanvasKeyframe(0L, base.geometryTransform())
            .upsertCanvasKeyframe(1_000L, NleTransform(0.5f, 0.5f, 0.4f, 0.4f))
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        try {
            MediaCanvasRenderer.drawActive(Canvas(bitmap), listOf(animated), 200, 200, 0L)
            assertTrue(
                "start arrow should cross its base center",
                hasVisiblePixelNear(bitmap, 0.25f, 0.25f),
            )
            assertFalse(hasVisiblePixelNear(bitmap, 0.7f, 0.7f))

            bitmap.eraseColor(Color.TRANSPARENT)
            MediaCanvasRenderer.drawActive(Canvas(bitmap), listOf(animated), 200, 200, 1_000L)
            assertTrue(
                "end arrow should cross its keyframed center",
                hasVisiblePixelNear(bitmap, 0.7f, 0.7f),
            )
            assertFalse(
                "start position should be cleared at the end keyframe",
                hasVisiblePixelNear(bitmap, 0.25f, 0.25f),
            )
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun strokeKeyframesAnimateEveryMergedSubPathThroughDrawActive() {
        val stroke = MediaCanvasItem(
            id = "animated-stroke",
            type = MediaCanvasType.STROKE,
            startMs = 0,
            endMs = 2_000,
            color = Color.RED,
            strokeWidth = 0.04f,
            points = listOf(CanvasPoint(0.1f, 0.2f), CanvasPoint(0.3f, 0.2f)),
            additionalStrokes = listOf(
                listOf(CanvasPoint(0.1f, 0.6f), CanvasPoint(0.3f, 0.6f)),
            ),
        )
        val animated = stroke
            .upsertCanvasKeyframe(0L, stroke.geometryTransform())
            .upsertCanvasKeyframe(1_000L, NleTransform(0.4f, 0.4f, 0.5f, 0.5f))

        val resolved = MediaCanvasRenderer.resolvedActiveItems(
            items = listOf(animated),
            timelinePositionMs = 1_000L,
        )
        assertEquals(1, resolved.size)
        val resolvedStroke = resolved.single()
        assertEquals(2, resolvedStroke.strokePaths.size)
        assertTrue(resolvedStroke.keyframes.isEmpty())
        assertEquals(0.4f, resolvedStroke.points.first().x, 0.001f)
        assertEquals(0.9f, resolvedStroke.points.last().x, 0.001f)
        assertEquals(0.9f, resolvedStroke.additionalStrokes.single().first().y, 0.001f)
        assertTrue(
            MediaCanvasRenderer.resolvedActiveItems(
                items = listOf(animated),
                timelinePositionMs = 2_000L,
            ).isEmpty(),
        )

        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        try {
            MediaCanvasRenderer.drawActive(Canvas(bitmap), listOf(animated), 200, 200, 0L)
            assertTrue("first sub-path at base geometry", hasVisiblePixelNear(bitmap, 0.2f, 0.2f))
            assertTrue("second sub-path at base geometry", hasVisiblePixelNear(bitmap, 0.2f, 0.6f))
            assertFalse(hasVisiblePixelNear(bitmap, 0.65f, 0.4f))

            bitmap.eraseColor(Color.TRANSPARENT)
            MediaCanvasRenderer.drawActive(Canvas(bitmap), listOf(animated), 200, 200, 1_000L)
            // End keyframe (0.4, 0.4, 0.5, 0.5) maps both sub-paths into the scaled target rect.
            assertTrue(
                "first sub-path should move to the keyframe",
                hasVisiblePixelNear(bitmap, 0.65f, 0.4f),
            )
            assertTrue(
                "second sub-path should move to the keyframe",
                hasVisiblePixelNear(bitmap, 0.65f, 0.9f),
            )
            assertFalse(
                "base geometry should be cleared at the end keyframe",
                hasVisiblePixelNear(bitmap, 0.2f, 0.2f),
            )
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

    private fun hasVisiblePixelNear(
        bitmap: Bitmap,
        normalizedX: Float,
        normalizedY: Float,
        radiusPx: Int = 2,
    ): Boolean {
        val centerX = (normalizedX * bitmap.width).roundToInt()
        val centerY = (normalizedY * bitmap.height).roundToInt()
        for (dy in -radiusPx..radiusPx) {
            for (dx in -radiusPx..radiusPx) {
                val x = centerX + dx
                val y = centerY + dy
                if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) continue
                if (Color.alpha(bitmap.getPixel(x, y)) != 0) return true
            }
        }
        return false
    }
}
