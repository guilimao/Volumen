package dev.volumen.android.ui.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint

/** Draws normalized canvas layers at the native video frame size. */
internal object MediaCanvasRenderer {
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

        val minimumDimension = minOf(width, height).toFloat()
        for (item in items) {
            when (item.type) {
                MediaCanvasType.STROKE -> {
                    val path = Path().apply {
                        moveTo(item.points.first().x * width, item.points.first().y * height)
                        for (point in item.points.drop(1)) {
                            lineTo(point.x * width, point.y * height)
                        }
                    }
                    canvas.drawPath(path, strokePaint(item, minimumDimension))
                }

                MediaCanvasType.RECTANGLE -> {
                    val rect = RectF(
                        item.x * width,
                        item.y * height,
                        (item.x + item.width) * width,
                        (item.y + item.height) * height,
                    )
                    canvas.drawRect(rect, strokePaint(item, minimumDimension))
                }

                MediaCanvasType.ELLIPSE -> {
                    val rect = RectF(
                        item.x * width,
                        item.y * height,
                        (item.x + item.width) * width,
                        (item.y + item.height) * height,
                    )
                    canvas.drawOval(rect, strokePaint(item, minimumDimension))
                }

                MediaCanvasType.TEXT -> drawText(canvas, item, width, height, minimumDimension)
            }
        }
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

    private fun drawText(
        canvas: Canvas,
        item: MediaCanvasItem,
        width: Int,
        height: Int,
        minimumDimension: Float,
    ) {
        val lineCount = (item.text.count { it == '\n' } + 1).coerceAtLeast(1)
        val textSizePx = (item.height * height / lineCount * 0.8f).coerceAtLeast(1f)
        val layoutWidth = (item.width * width).toInt().coerceAtLeast(1)

        val outlinePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = textSizePx
            style = Paint.Style.STROKE
            strokeWidth = (item.strokeWidth * minimumDimension).coerceAtLeast(1f)
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.color
            textSize = textSizePx
            style = Paint.Style.FILL
        }
        val outlineLayout = StaticLayout.Builder.obtain(
            item.text,
            0,
            item.text.length,
            outlinePaint,
            layoutWidth,
        )
            .setIncludePad(false)
            .build()
        val fillLayout = StaticLayout.Builder.obtain(
            item.text,
            0,
            item.text.length,
            fillPaint,
            layoutWidth,
        )
            .setIncludePad(false)
            .build()

        canvas.save()
        canvas.clipRect(
            RectF(
                item.x * width,
                item.y * height,
                (item.x + item.width) * width,
                (item.y + item.height) * height,
            ),
        )
        canvas.translate(item.x * width, item.y * height)
        outlineLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()
    }
}
