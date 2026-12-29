package dev.volumen.android.ui.library

import kotlinx.serialization.Serializable

/** A point in normalized canvas coordinates, where (0, 0) is the top-left corner. */
@Serializable
data class CanvasPoint(val x: Float, val y: Float) {
    init {
        require(x.isFinite() && x in 0f..1f) { "CanvasPoint.x must be finite and in 0..1" }
        require(y.isFinite() && y in 0f..1f) { "CanvasPoint.y must be finite and in 0..1" }
    }
}

@Serializable
enum class MediaCanvasType { STROKE, RECTANGLE, ELLIPSE, TEXT }

enum class MediaCanvasTool { SELECT, PEN, TEXT, RECTANGLE, ELLIPSE, ERASER }

/**
 * A timed canvas layer. Times are absolute positions on the edited output timeline.
 * Shape geometry and stroke points are stored in normalized canvas coordinates.
 */
@Serializable
data class MediaCanvasItem(
    val id: String,
    val type: MediaCanvasType,
    val startMs: Long,
    val endMs: Long,
    val color: Int = 0xFFFFFFFF.toInt(),
    val strokeWidth: Float = 0.008f,
    val points: List<CanvasPoint> = emptyList(),
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 0f,
    val height: Float = 0f,
    val text: String = "",
) {
    init {
        require(id.isNotBlank()) { "A canvas item needs an id" }
        require(startMs >= 0L && endMs > startMs) {
            "Invalid timeline range for canvas item $id"
        }
        require(strokeWidth.isFinite() && strokeWidth in 0.001f..0.1f) {
            "Canvas stroke width must be between 0.001 and 0.1"
        }
        require(x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite()) {
            "Canvas geometry must be finite"
        }
        require(x in 0f..1f && y in 0f..1f) {
            "Canvas geometry must use normalized coordinates"
        }

        when (type) {
            MediaCanvasType.STROKE -> {
                require(points.size >= 2) { "A stroke needs at least two points" }
                require(width == 0f && height == 0f) { "A stroke cannot have width or height" }
            }

            MediaCanvasType.TEXT -> {
                require(text.isNotBlank()) { "Text canvas item $id needs text" }
                requirePositiveNormalizedSize()
            }

            MediaCanvasType.RECTANGLE,
            MediaCanvasType.ELLIPSE,
            -> requirePositiveNormalizedSize()
        }
    }

    /** Visual bounds, expanded by half a stroke width on every side. */
    val bounds: CanvasBounds?
        get() = geometryBounds.expandedBy(strokeWidth / 2f)

    /** Selection/hit bounds in normalized coordinates for a specific output aspect ratio. */
    fun boundsForVideo(width: Int, height: Int): CanvasBounds? {
        if (width <= 0 || height <= 0) return bounds
        val minimumDimension = minOf(width, height).toFloat()
        return geometryBounds.expandedBy(
            horizontal = strokeWidth * minimumDimension / (2f * width),
            vertical = strokeWidth * minimumDimension / (2f * height),
        )
    }

    /** Timeline activity is start-inclusive and end-exclusive. */
    fun isActiveAt(timelinePositionMs: Long): Boolean =
        timelinePositionMs >= startMs && timelinePositionMs < endMs

    /**
     * Translates the layer and clamps the translation so its geometry remains inside the canvas.
     * Stroke caps may still extend to the canvas edge because [bounds] includes stroke width.
     */
    fun movedBy(
        dx: Float,
        dy: Float,
        boundsOverride: CanvasBounds? = null,
    ): MediaCanvasItem {
        require(dx.isFinite() && dy.isFinite()) { "Canvas movement must be finite" }
        if (dx == 0f && dy == 0f) return this

        val currentBounds = boundsOverride ?: geometryBounds
        val maxDx = (1f - currentBounds.right).coerceAtLeast(0f)
        val maxDy = (1f - currentBounds.bottom).coerceAtLeast(0f)
        val constrainedDx = dx.coerceIn(-currentBounds.left, maxDx)
        val constrainedDy = dy.coerceIn(-currentBounds.top, maxDy)

        // Text uses its rendered ink bounds for movement. Its layout box may extend past the
        // canvas edge while the visible glyphs stay inside, so it must not be clamped back to
        // the box's original top-left/size.
        if (type == MediaCanvasType.TEXT && boundsOverride != null) {
            val maxStart = 1f - CANVAS_EDGE_TOLERANCE
            return copy(
                x = (x + constrainedDx).coerceIn(0f, maxStart),
                y = (y + constrainedDy).coerceIn(0f, maxStart),
            )
        }

        return when (type) {
            MediaCanvasType.STROKE -> copy(
                points = points.map { point ->
                    CanvasPoint(
                        x = (point.x + constrainedDx).coerceIn(0f, 1f),
                        y = (point.y + constrainedDy).coerceIn(0f, 1f),
                    )
                },
            )

            else -> copy(
                x = (x + constrainedDx).coerceIn(0f, 1f),
                y = (y + constrainedDy).coerceIn(0f, 1f),
            ).clampedGeometry()
        }
    }

    /** Resizes a shape or text layer, clamping it to the space available inside the canvas. */
    fun resizedTo(width: Float, height: Float): MediaCanvasItem {
        require(type != MediaCanvasType.STROKE) { "A stroke cannot be resized by width and height" }
        require(width.isFinite() && height.isFinite() && width > 0f && height > 0f) {
            "Canvas size must be finite and positive"
        }
        return copy(
            width = width.coerceAtMost(1f - x),
            height = height.coerceAtMost(1f - y),
        ).clampedGeometry()
    }

    /**
     * Clamps shape/text geometry inside the normalized canvas. Coordinates stay strictly below 1
     * and sizes stay positive, so floating-point drift at the canvas edge cannot fail validation.
     */
    fun clampedGeometry(): MediaCanvasItem {
        if (type == MediaCanvasType.STROKE) return this
        val maxStart = 1f - CANVAS_EDGE_TOLERANCE
        val safeX = x.coerceIn(0f, maxStart)
        val safeY = y.coerceIn(0f, maxStart)
        val safeWidth = width.coerceIn(
            CANVAS_EDGE_TOLERANCE,
            (1f - safeX).coerceAtLeast(CANVAS_EDGE_TOLERANCE),
        )
        val safeHeight = height.coerceIn(
            CANVAS_EDGE_TOLERANCE,
            (1f - safeY).coerceAtLeast(CANVAS_EDGE_TOLERANCE),
        )
        return if (safeX == x && safeY == y && safeWidth == width && safeHeight == height) {
            this
        } else {
            copy(x = safeX, y = safeY, width = safeWidth, height = safeHeight)
        }
    }

    private val geometryBounds: CanvasBounds
        get() = when (type) {
            MediaCanvasType.STROKE -> {
                var left = points.first().x
                var top = points.first().y
                var right = left
                var bottom = top
                for (point in points) {
                    left = minOf(left, point.x)
                    top = minOf(top, point.y)
                    right = maxOf(right, point.x)
                    bottom = maxOf(bottom, point.y)
                }
                CanvasBounds(left = left, top = top, right = right, bottom = bottom)
            }

            else -> CanvasBounds(
                left = x,
                top = y,
                right = x + width,
                bottom = y + height,
            )
        }

    private fun requirePositiveNormalizedSize() {
        require(width > 0f && height > 0f) { "Canvas item $id needs positive width and height" }
        require(x < 1f && y < 1f) { "Canvas item $id must start inside the canvas" }
        // Text boxes are wrapping/layout bounds. The selection border and dragging follow the
        // rendered ink bounds, so a text layout box may extend past the canvas edge while the
        // visible text itself stays inside.
        if (type == MediaCanvasType.TEXT) return
        // A small tolerance avoids rejecting decimal values such as 0.2f + 0.8f because of
        // binary floating-point representation, while still rejecting meaningful overflow.
        val tolerance = 0.000001
        require(x.toDouble() + width.toDouble() <= 1.0 + tolerance) {
            "Canvas item $id extends beyond the right edge"
        }
        require(y.toDouble() + height.toDouble() <= 1.0 + tolerance) {
            "Canvas item $id extends beyond the bottom edge"
        }
    }
}

data class CanvasBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) {
            "Canvas bounds must be finite"
        }
        require(left <= right && top <= bottom) { "Canvas bounds must be ordered" }
    }
}

/** Normalized rectangle produced while dragging a rectangle/ellipse on the canvas. */
data class CanvasRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

internal const val CANVAS_MIN_ITEM_SIZE = 0.001f
private const val CANVAS_EDGE_TOLERANCE = 0.000001f

/**
 * Computes a drag rectangle that always satisfies [MediaCanvasItem]'s geometry invariants, even
 * when the pointer starts or ends exactly on the canvas edge.
 */
internal fun canvasDragRect(
    start: CanvasPoint,
    end: CanvasPoint,
    minimumSize: Float = CANVAS_MIN_ITEM_SIZE,
): CanvasRect {
    val maxStart = 1f - minimumSize
    val left = minOf(start.x, end.x).coerceIn(0f, maxStart)
    val top = minOf(start.y, end.y).coerceIn(0f, maxStart)
    val right = maxOf(start.x, end.x).coerceIn(0f, 1f)
    val bottom = maxOf(start.y, end.y).coerceIn(0f, 1f)
    val width = (right - left).coerceAtLeast(minimumSize).coerceAtMost(1f - left)
    val height = (bottom - top).coerceAtLeast(minimumSize).coerceAtMost(1f - top)
    return CanvasRect(left, top, width, height)
}

private fun CanvasBounds.expandedBy(amount: Float): CanvasBounds =
    expandedBy(horizontal = amount, vertical = amount)

private fun CanvasBounds.expandedBy(horizontal: Float, vertical: Float): CanvasBounds = CanvasBounds(
    left = left - horizontal,
    top = top - vertical,
    right = right + horizontal,
    bottom = bottom + vertical,
)
