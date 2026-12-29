@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.volumen.android.ui.library

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import androidx.media3.effect.CanvasOverlay

/**
 * Media3 overlay that redraws the active canvas layers for each presentation timestamp.
 * [MediaCanvasRenderer.drawActive] resolves keyframed geometry at the timestamp, so exported
 * frames interpolate between canvas keyframes exactly like the Compose preview.
 */
internal class MediaCanvasOverlay(
    private val items: List<MediaCanvasItem>,
) : CanvasOverlay(/* useInputFrameSize= */ true) {
    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        // CanvasOverlay reuses its backing bitmap between frames and does not clear it for us.
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val positionMs = presentationTimeUs / 1_000L
        MediaCanvasRenderer.drawActive(
            canvas = canvas,
            items = items,
            width = canvas.width,
            height = canvas.height,
            timelinePositionMs = positionMs,
        )
    }
}
