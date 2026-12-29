@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.graphics.Matrix
import android.util.Pair
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.Size
import androidx.media3.effect.MatrixTransformation

/** Supplies the live project so preview transforms can update without rebuilding the composition. */
internal fun interface NleVideoTransformProvider {
    fun currentProject(): NleProject?
}

/**
 * Maps the default fit rectangle produced by [androidx.media3.effect.Presentation] onto the
 * keyframed target rectangle. The matrix works in normalized device coordinates, so translation is
 * twice the normalized center delta and the Y axis is flipped relative to the project frame.
 */
internal fun nleRelativeTransformMatrix(
    default: NleTransform,
    target: NleTransform,
): Matrix {
    val scaleX = target.width / default.width
    val scaleY = target.height / default.height
    val defaultCenterX = default.x + default.width / 2f
    val defaultCenterY = default.y + default.height / 2f
    val targetCenterX = target.x + target.width / 2f
    val targetCenterY = target.y + target.height / 2f
    return Matrix().apply {
        setScale(scaleX, scaleY)
        postTranslate(
            2f * (targetCenterX - defaultCenterX),
            -2f * (targetCenterY - defaultCenterY),
        )
    }
}

/**
 * Applies per-clip video size/position and keyframe animation to a single-video-track
 * composition. The preceding [androidx.media3.effect.Presentation] already fits the source into
 * the project frame; this effect moves/scales that fitted image.
 */
internal class NleVideoTransformEffect(
    private val projectWidth: Int,
    private val projectHeight: Int,
    private val clips: List<NleClip>,
    private val sources: Map<String, NleMediaSource>,
    private val provider: NleVideoTransformProvider?,
) : MatrixTransformation {
    private var configuredWidth: Int = projectWidth
    private var configuredHeight: Int = projectHeight

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        configuredWidth = if (projectWidth > 0) projectWidth else inputWidth
        configuredHeight = if (projectHeight > 0) projectHeight else inputHeight
        return Size(configuredWidth, configuredHeight)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val timelineMs = presentationTimeUs / 1_000L
        val buildClip = clips.firstOrNull { clip ->
            timelineMs >= clip.timelineStartMs && timelineMs < clip.timelineEndMs
        } ?: return Matrix()
        val currentProject = provider?.currentProject()
        val clip = currentProject?.clip(buildClip.id) ?: buildClip
        val source = currentProject?.source(clip.sourceId) ?: sources[clip.sourceId]
        val default = clip.defaultVideoTransform(
            projectWidth = configuredWidth,
            projectHeight = configuredHeight,
            sourceWidth = source?.width ?: 0,
            sourceHeight = source?.height ?: 0,
        )
        val target = clip.resolvedVideoTransform(
            projectWidth = configuredWidth,
            projectHeight = configuredHeight,
            sourceWidth = source?.width ?: 0,
            sourceHeight = source?.height ?: 0,
            localMs = timelineMs - clip.timelineStartMs,
        )
        return nleRelativeTransformMatrix(default, target)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false
}

/**
 * Compositor overlay settings for an animated video layer. Media3 anchors the overlay frame's
 * center at the background anchor, so scale + center anchor is enough to express any normalized
 * rectangle.
 */
internal class NleAnimatedOverlaySettings(
    private val scaleX: Float,
    private val scaleY: Float,
    private val backgroundCenterX: Float,
    private val backgroundCenterY: Float,
) : OverlaySettings {
    override fun getScale(): Pair<Float, Float> = Pair(scaleX, scaleY)

    // Both anchors use Media3's Normalised Device Coordinates (-1..1), where (0, 0) is the
    // center of the frame. Keeping the overlay anchor at the center makes the background anchor
    // the target rectangle's center.
    override fun getOverlayFrameAnchor(): Pair<Float, Float> = Pair(0f, 0f)

    override fun getBackgroundFrameAnchor(): Pair<Float, Float> =
        Pair(backgroundCenterX, backgroundCenterY)
}

/** Resolves an animated overlay settings object for a clip at a presentation timestamp. */
internal fun nleOverlaySettingsFor(
    project: NleProject,
    clip: NleClip,
    source: NleMediaSource?,
    projectWidth: Int,
    projectHeight: Int,
    presentationTimeUs: Long,
): OverlaySettings {
    val localMs = (presentationTimeUs / 1_000L - clip.timelineStartMs).coerceAtLeast(0L)
    val transform = clip.resolvedVideoTransform(
        projectWidth = projectWidth,
        projectHeight = projectHeight,
        sourceWidth = source?.width ?: 0,
        sourceHeight = source?.height ?: 0,
        localMs = localMs,
    )
    val sourceWidth = source?.width?.takeIf { it > 0 } ?: projectWidth.coerceAtLeast(1)
    val sourceHeight = source?.height?.takeIf { it > 0 } ?: projectHeight.coerceAtLeast(1)
    val outputWidth = projectWidth.coerceAtLeast(1)
    val outputHeight = projectHeight.coerceAtLeast(1)
    return NleAnimatedOverlaySettings(
        scaleX = transform.width * outputWidth / sourceWidth,
        scaleY = transform.height * outputHeight / sourceHeight,
        backgroundCenterX = 2f * (transform.x + transform.width / 2f) - 1f,
        backgroundCenterY = 1f - 2f * (transform.y + transform.height / 2f),
    )
}
