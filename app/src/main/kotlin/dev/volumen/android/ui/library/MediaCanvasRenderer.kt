package dev.volumen.android.ui.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/** Draws normalized canvas layers at the native video frame size. */
internal object MediaCanvasRenderer {
    private const val MAX_CACHED_LAYERS = 32

    // Paint/Path/StaticLayout creation is expensive and the overlay redraws every frame. Each
    // rendering thread keeps a tiny LRU cache keyed by item content and frame dimensions, so
    // repeated frames (and unchanged layers) reuse immutable draw objects safely.
    private val layerCache = ThreadLocal.withInitial { LayerCache() }

    fun render(items: List<MediaCanvasItem>, width: Int, height: Int): Bitmap? {
        if (items.isEmpty()) return null
        require(width > 0 && height > 0) { "Canvas dimensions must be positive" }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), items, width, height)
        return bitmap
    }

    fun draw(canvas: Canvas, items: List<MediaCanvasItem>, width: Int, height: Int) {
        if (items.isEmpty()) return
        require(width > 0 && height > 0) { "Canvas dimensions must be positive" }

        val cache = layerCache.get()
        for (item in items) {
            drawItem(canvas, item, width, height, cache)
        }
    }

    /**
     * Resolves every layer active at [timelinePositionMs] to its keyframed geometry at that time.
     * Inactive layers are dropped; layers without keyframes are returned unchanged.
     */
    fun resolvedActiveItems(
        items: List<MediaCanvasItem>,
        timelinePositionMs: Long,
    ): List<MediaCanvasItem> = buildList {
        for (item in items) {
            if (item.isActiveAt(timelinePositionMs)) add(item.resolvedAt(timelinePositionMs))
        }
    }

    /**
     * Draws only layers active at [timelinePositionMs] without allocating a filtered list.
     * Keyframed geometry is resolved at that position, so preview overlays and exported frames
     * animate between keyframes instead of drawing the static base geometry.
     */
    fun drawActive(
        canvas: Canvas,
        items: List<MediaCanvasItem>,
        width: Int,
        height: Int,
        timelinePositionMs: Long,
    ) {
        if (items.isEmpty()) return
        require(width > 0 && height > 0) { "Canvas dimensions must be positive" }

        val cache = layerCache.get()
        for (item in items) {
            if (item.isActiveAt(timelinePositionMs)) {
                drawItem(canvas, item.resolvedAt(timelinePositionMs), width, height, cache)
            }
        }
    }

    /**
     * Tight visual bounds for selection, hit testing and dragging. Shapes use their geometry plus
     * half a stroke; text uses the actual glyph ink bounds intersected with its layout box, so a
     * single line of text does not get a two-line-tall selection frame.
     *
     * Pass the item already resolved at the playhead (see [resolvedActiveItems]) so selection and
     * hit testing follow keyframed geometry rather than the static base item.
     */
    fun visualBounds(item: MediaCanvasItem, width: Int, height: Int): CanvasBounds? {
        if (item.type != MediaCanvasType.TEXT) return item.boundsForVideo(width, height)
        if (width <= 0 || height <= 0) return item.bounds
        val layer = layerCache.get().get(item, width, height)
        val rect = layer.textBounds ?: return item.boundsForVideo(width, height)
        val left = (rect.left / width).coerceIn(0f, 1f)
        val top = (rect.top / height).coerceIn(0f, 1f)
        val right = (rect.right / width).coerceIn(left, 1f)
        val bottom = (rect.bottom / height).coerceIn(top, 1f)
        return CanvasBounds(left = left, top = top, right = right, bottom = bottom)
    }

    private fun drawItem(
        canvas: Canvas,
        item: MediaCanvasItem,
        width: Int,
        height: Int,
        cache: LayerCache,
    ) {
        val layer = cache.get(item, width, height)
        when (item.type) {
            MediaCanvasType.STROKE,
            MediaCanvasType.CURVE,
            MediaCanvasType.ARROW,
            -> canvas.drawPath(requireNotNull(layer.path), requireNotNull(layer.paint))
            MediaCanvasType.RECTANGLE -> canvas.drawRect(
                requireNotNull(layer.rect),
                requireNotNull(layer.paint),
            )
            MediaCanvasType.ELLIPSE -> canvas.drawOval(
                requireNotNull(layer.rect),
                requireNotNull(layer.paint),
            )
            MediaCanvasType.TEXT -> {
                val outlineLayout = layer.outlineLayout ?: return
                val fillLayout = layer.fillLayout ?: return
                canvas.save()
                canvas.clipRect(requireNotNull(layer.clipRect))
                canvas.translate(item.x * width, item.y * height)
                outlineLayout.draw(canvas)
                fillLayout.draw(canvas)
                canvas.restore()
            }
        }
    }

    private class LayerCache {
        private val entries = object : LinkedHashMap<LayerKey, CachedLayer>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LayerKey, CachedLayer>?): Boolean =
                size > MAX_CACHED_LAYERS
        }

        fun get(item: MediaCanvasItem, width: Int, height: Int): CachedLayer {
            val key = LayerKey(item, width, height)
            entries[key]?.let { return it }
            val layer = buildLayer(item, width, height)
            entries[key] = layer
            return layer
        }

        private fun buildLayer(item: MediaCanvasItem, width: Int, height: Int): CachedLayer {
            val minimumDimension = minOf(width, height).toFloat()
            val layer = CachedLayer()
            when (item.type) {
                MediaCanvasType.STROKE -> {
                    // Consecutive pen strokes merged into one clip are drawn as separate contours
                    // of a single path so they share color, width and a single cache entry.
                    layer.path = Path().apply {
                        for (strokePath in item.strokePaths) {
                            if (strokePath.isEmpty()) continue
                            moveTo(strokePath.first().x * width, strokePath.first().y * height)
                            for (point in strokePath.drop(1)) {
                                lineTo(point.x * width, point.y * height)
                            }
                        }
                    }
                    layer.paint = strokePaint(item, minimumDimension)
                }

                MediaCanvasType.CURVE -> {
                    layer.path = curvePath(item, width, height)
                    layer.paint = strokePaint(item, minimumDimension)
                }

                MediaCanvasType.ARROW -> {
                    layer.path = arrowPath(item, width, height)
                    layer.paint = strokePaint(item, minimumDimension)
                }

                MediaCanvasType.RECTANGLE, MediaCanvasType.ELLIPSE -> {
                    layer.rect = RectF(
                        item.x * width,
                        item.y * height,
                        (item.x + item.width) * width,
                        (item.y + item.height) * height,
                    )
                    layer.paint = strokePaint(item, minimumDimension)
                }

                MediaCanvasType.TEXT -> buildTextLayer(item, width, height, minimumDimension, layer)
            }
            return layer
        }
    }

    private data class LayerKey(
        val item: MediaCanvasItem,
        val width: Int,
        val height: Int,
    )

    private class CachedLayer {
        var paint: Paint? = null
        var path: Path? = null
        var rect: RectF? = null
        var outlineLayout: StaticLayout? = null
        var fillLayout: StaticLayout? = null
        var clipRect: RectF? = null
        var textBounds: RectF? = null
    }

    private fun strokePaint(item: MediaCanvasItem, minimumDimension: Float): Paint = Paint(
        Paint.ANTI_ALIAS_FLAG,
    ).apply {
        color = item.color
        style = Paint.Style.STROKE
        strokeWidth = item.strokeWidth * minimumDimension
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** Smooth S-curve from the bottom-left to the top-right of the item's bounds. */
    private fun curvePath(item: MediaCanvasItem, width: Int, height: Int): Path {
        val left = item.x * width
        val top = item.y * height
        val right = (item.x + item.width) * width
        val bottom = (item.y + item.height) * height
        val spanX = right - left
        return Path().apply {
            moveTo(left, bottom)
            // Control points stay inside the bounds so the curve never leaves the item rectangle.
            cubicTo(
                left + spanX * 0.42f,
                bottom,
                left + spanX * 0.58f,
                top,
                right,
                top,
            )
        }
    }

    /** Diagonal arrow from the bottom-left to the top-right of the item's bounds. */
    private fun arrowPath(item: MediaCanvasItem, width: Int, height: Int): Path {
        val left = item.x * width
        val top = item.y * height
        val right = (item.x + item.width) * width
        val bottom = (item.y + item.height) * height
        val headLength = minOf(right - left, bottom - top) * 0.34f
        return Path().apply {
            moveTo(left, bottom)
            lineTo(right, top)
            // Right-angle arrowhead at the top-right tip, kept inside the bounds.
            moveTo(right - headLength, top)
            lineTo(right, top)
            lineTo(right, top + headLength)
        }
    }

    private fun buildTextLayer(
        item: MediaCanvasItem,
        width: Int,
        height: Int,
        minimumDimension: Float,
        layer: CachedLayer,
    ) {
        val boxHeightPx = (item.height * height).coerceAtLeast(1f)
        val layoutWidth = (item.width * width).toInt().coerceAtLeast(1)
        val outlineWidthPx = (item.strokeWidth * minimumDimension).coerceAtLeast(1f)

        var textSizePx = canvasTextFontSizePx(boxHeightPx, lineCount = 1)
        // Do not shrink wrapped text below half of its natural size; very narrow boxes clip the
        // overflow instead of turning the layer into an unreadable speck.
        val minimumReadableTextSizePx = (textSizePx * 0.5f).coerceAtLeast(1f)
        var fillPaint = fillTextPaint(item.color, textSizePx)
        var fillLayout = buildTextLayout(item.text, fillPaint, layoutWidth)
        if (fillLayout.height > boxHeightPx + 0.5f) {
            // Wrapped text can occupy more lines than explicit newlines. Fit using the measured
            // line count first, then proportionally if wrapping still exceeds the box height.
            val fittedByLines = canvasTextFontSizePx(boxHeightPx, fillLayout.lineCount)
                .coerceAtLeast(minimumReadableTextSizePx)
            if (fittedByLines < textSizePx) {
                textSizePx = fittedByLines
                fillPaint = fillTextPaint(item.color, textSizePx)
                fillLayout = buildTextLayout(item.text, fillPaint, layoutWidth)
            }
            var attempts = 0
            while (fillLayout.height > boxHeightPx + 0.5f && attempts < 4 && textSizePx > 1f) {
                val scaled = (textSizePx * (boxHeightPx / fillLayout.height) * 0.98f)
                    .coerceAtLeast(minimumReadableTextSizePx)
                if (scaled >= textSizePx) break
                textSizePx = scaled
                fillPaint = fillTextPaint(item.color, textSizePx)
                fillLayout = buildTextLayout(item.text, fillPaint, layoutWidth)
                attempts++
            }
        }
        val outlinePaint = outlineTextPaint(textSizePx, outlineWidthPx)
        val outlineLayout = buildTextLayout(item.text, outlinePaint, layoutWidth)
        val clipRect = RectF(
            item.x * width,
            item.y * height,
            (item.x + item.width) * width,
            (item.y + item.height) * height,
        )
        layer.fillLayout = fillLayout
        layer.outlineLayout = outlineLayout
        layer.clipRect = clipRect
        layer.textBounds = computeTextInkBounds(
            item = item,
            layout = fillLayout,
            paint = fillPaint,
            outlineWidthPx = outlineWidthPx,
            clipRect = clipRect,
        )
    }

    private fun computeTextInkBounds(
        item: MediaCanvasItem,
        layout: StaticLayout,
        paint: TextPaint,
        outlineWidthPx: Float,
        clipRect: RectF,
    ): RectF? {
        val glyphBounds = Rect()
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (lineIndex in 0 until layout.lineCount) {
            val lineStart = layout.getLineStart(lineIndex)
            val lineEnd = layout.getLineEnd(lineIndex)
            if (lineEnd <= lineStart) continue
            val line = item.text.substring(lineStart, lineEnd).trimEnd('\n', '\r')
            if (line.isBlank()) continue
            paint.getTextBounds(line, 0, line.length, glyphBounds)
            val lineLeft = layout.getLineLeft(lineIndex)
            val baseline = layout.getLineBaseline(lineIndex).toFloat()
            left = minOf(left, lineLeft + glyphBounds.left)
            top = minOf(top, baseline + glyphBounds.top)
            right = maxOf(right, lineLeft + glyphBounds.right)
            bottom = maxOf(bottom, baseline + glyphBounds.bottom)
        }
        if (!left.isFinite() || !right.isFinite() || right <= left || bottom <= top) return null
        // Include the outline stroke plus a hair of padding so the selection frame never cuts
        // into the glyphs, then intersect with the item's own clip rectangle.
        val expansion = outlineWidthPx / 2f + 1f
        val bounds = RectF(
            clipRect.left + left - expansion,
            clipRect.top + top - expansion,
            clipRect.left + right + expansion,
            clipRect.top + bottom + expansion,
        )
        return if (bounds.intersect(clipRect)) bounds else null
    }

    private fun fillTextPaint(color: Int, textSizePx: Float): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = textSizePx
            style = Paint.Style.FILL
        }

    private fun outlineTextPaint(textSizePx: Float, strokeWidthPx: Float): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = textSizePx
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            strokeJoin = Paint.Join.ROUND
        }

    private fun buildTextLayout(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setIncludePad(false)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
}

/** Font size for a text box split into [lineCount] measured lines, leaving a small bottom margin. */
internal fun canvasTextFontSizePx(boxHeightPx: Float, lineCount: Int): Float =
    (boxHeightPx.coerceAtLeast(1f) / lineCount.coerceAtLeast(1) * 0.8f).coerceAtLeast(1f)
