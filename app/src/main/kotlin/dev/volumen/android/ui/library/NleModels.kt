package dev.volumen.android.ui.library

import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

internal const val NLE_MIN_CLIP_SPEED = 0.25f
internal const val NLE_MAX_CLIP_SPEED = 4f
// SonicAudioProcessor.setPitch accepts any positive pitch. 0.25×–4× matches the clip speed range
// and stays usable: JVM frequency measurements confirm Sonic still shifts a 440 Hz tone to 110 Hz
// and 1760 Hz at the extremes (see NleAudioProcessorsTest).
internal const val NLE_MIN_AUDIO_PITCH = 0.25f
internal const val NLE_MAX_AUDIO_PITCH = 4f
internal const val NLE_MAX_ZOOM_DP_PER_MS = 0.24f
internal const val NLE_MAX_CONTENT_WIDTH_PX = 100_000_000f

internal data class NleZoomRange(val min: Float, val max: Float)

/**
 * A normalized rectangle inside the project frame. Video clips and canvas layers use this both as
 * their static geometry and as keyframe values, so interpolation is shared by preview and export.
 */
@Serializable
data class NleTransform(
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 1f,
    val height: Float = 1f,
) {
    init {
        require(x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite()) {
            "Transform values must be finite"
        }
        require(width > 0f && height > 0f) { "Transform size must be positive" }
        require(x in 0f..1f && y in 0f..1f) { "Transform origin must be normalized" }
    }

    /** Clamps the rectangle so it stays inside the project frame. */
    fun clampedToFrame(): NleTransform {
        val safeWidth = width.coerceIn(MIN_TRANSFORM_SIZE, 1f)
        val safeHeight = height.coerceIn(MIN_TRANSFORM_SIZE, 1f)
        return NleTransform(
            x = x.coerceIn(0f, 1f - safeWidth),
            y = y.coerceIn(0f, 1f - safeHeight),
            width = safeWidth,
            height = safeHeight,
        )
    }

    companion object {
        const val MIN_TRANSFORM_SIZE = 0.02f
    }
}

/** A video transform keyframe. [timeMs] is local to the clip's output timeline. */
@Serializable
data class NleClipKeyframe(
    val timeMs: Long,
    val transform: NleTransform,
) {
    init {
        require(timeMs >= 0L) { "A keyframe cannot be placed before the clip start" }
    }
}

/** Eases between keyframes so position and size changes start and stop smoothly. */
internal fun nleSmoothStep(fraction: Float): Float {
    val t = fraction.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun interpolateNleTransform(
    from: NleTransform,
    to: NleTransform,
    fraction: Float,
): NleTransform {
    val t = nleSmoothStep(fraction)
    return NleTransform(
        x = from.x + (to.x - from.x) * t,
        y = from.y + (to.y - from.y) * t,
        width = from.width + (to.width - from.width) * t,
        height = from.height + (to.height - from.height) * t,
    ).clampedToFrame()
}

internal fun nleResolveTransformKeyframes(
    keyframes: List<NleClipKeyframe>,
    localMs: Long,
    fallback: NleTransform,
): NleTransform {
    if (keyframes.isEmpty()) return fallback.clampedToFrame()
    val sorted = keyframes.sortedBy(NleClipKeyframe::timeMs)
    val first = sorted.first()
    if (localMs <= first.timeMs) return first.transform.clampedToFrame()
    val last = sorted.last()
    if (localMs >= last.timeMs) return last.transform.clampedToFrame()
    for (index in 0 until sorted.lastIndex) {
        val from = sorted[index]
        val to = sorted[index + 1]
        if (localMs in from.timeMs..to.timeMs) {
            val span = (to.timeMs - from.timeMs).coerceAtLeast(1L)
            val fraction = (localMs - from.timeMs).toFloat() / span.toFloat()
            return interpolateNleTransform(from.transform, to.transform, fraction)
        }
    }
    return last.transform.clampedToFrame()
}

/**
 * Computes the horizontal scroll offset after a zoom change.
 *
 * When the playhead is visible it stays under the same viewport pixel, so zooming is centered on
 * the cursor. When the playhead is off-screen the viewport center is preserved instead, which
 * avoids jumping to a distant part of the timeline. The result is clamped to the new scroll range
 * so the viewport never exposes empty space before 0 or after the content end.
 */
internal fun nleScrollForZoom(
    oldPixelsPerMs: Float,
    newPixelsPerMs: Float,
    scrollOffsetPx: Float,
    viewportWidthPx: Int,
    playheadMs: Long,
    contentDurationMs: Long,
    density: Float,
): Float {
    if (oldPixelsPerMs <= 0f || newPixelsPerMs <= 0f || viewportWidthPx <= 0 || density <= 0f) {
        return scrollOffsetPx
    }
    val newMaxScroll = (
        contentDurationMs.coerceAtLeast(1L) * newPixelsPerMs * density - viewportWidthPx
        ).coerceAtLeast(0f)
    val playheadViewportX = playheadMs * oldPixelsPerMs * density - scrollOffsetPx
    val playheadVisible = playheadViewportX >= 0f && playheadViewportX <= viewportWidthPx
    val anchorMs: Float
    val anchorViewportX: Float
    if (playheadVisible) {
        anchorMs = playheadMs.toFloat()
        anchorViewportX = playheadViewportX
    } else {
        anchorMs = (scrollOffsetPx + viewportWidthPx / 2f) / (oldPixelsPerMs * density)
        anchorViewportX = viewportWidthPx / 2f
    }
    return (anchorMs * newPixelsPerMs * density - anchorViewportX)
        .coerceIn(0f, newMaxScroll)
}

/**
 * Keeps the content under the viewport center stable when the viewport changes width (rotation
 * or a preview-size drag) so the timeline does not jump to a different time.
 */
internal fun nleScrollForViewportResize(
    oldScrollOffsetPx: Float,
    oldViewportWidthPx: Int,
    newViewportWidthPx: Int,
    oldPixelsPerMs: Float,
    newPixelsPerMs: Float,
    contentDurationMs: Long,
    density: Float,
): Float {
    if (
        oldViewportWidthPx <= 0 || newViewportWidthPx <= 0 ||
        oldPixelsPerMs <= 0f || newPixelsPerMs <= 0f || density <= 0f
    ) {
        return oldScrollOffsetPx
    }
    val centerMs = (oldScrollOffsetPx + oldViewportWidthPx / 2f) / (oldPixelsPerMs * density)
    val newMaxScroll = (
        contentDurationMs.coerceAtLeast(1L) * newPixelsPerMs * density - newViewportWidthPx
        ).coerceAtLeast(0f)
    return (centerMs * newPixelsPerMs * density - newViewportWidthPx / 2f)
        .coerceIn(0f, newMaxScroll)
}

/**
 * Assigns canvas layers to non-overlapping lanes in time order. A layer goes to the first lane
 * whose last item ends at or before its start; when no lane fits a new lane is created. Lanes are
 * derived from the items, so overlapping layers automatically get their own timeline row.
 */
internal fun nleCanvasLanes(items: List<MediaCanvasItem>): List<List<MediaCanvasItem>> {
    if (items.isEmpty()) return emptyList()
    val sorted = items.sortedWith(
        compareBy<MediaCanvasItem> { it.startMs }
            .thenBy { it.endMs }
            .thenBy { it.id },
    )
    val lanes = mutableListOf<MutableList<MediaCanvasItem>>()
    val laneEnds = mutableListOf<Long>()
    for (item in sorted) {
        val laneIndex = laneEnds.indexOfFirst { it <= item.startMs }
        if (laneIndex >= 0) {
            lanes[laneIndex].add(item)
            laneEnds[laneIndex] = item.endMs
        } else {
            lanes.add(mutableListOf(item))
            laneEnds.add(item.endMs)
        }
    }
    return lanes
}

/**
 * Fits the whole timeline at [min]. The upper bound is only a scroll-range guard; the timeline
 * itself is virtualized, so this is not a Compose layout width.
 */
internal fun nleZoomRange(
    viewportWidthDp: Float,
    durationMs: Long,
    density: Float = 1f,
): NleZoomRange {
    val duration = maxOf(durationMs, 10_000L).toFloat()
    val viewport = viewportWidthDp.takeIf { it > 0f } ?: 360f
    val fit = (viewport / duration).coerceAtLeast(0.00001f)
    val max = maxOf(
        fit,
        minOf(
            NLE_MAX_ZOOM_DP_PER_MS,
            NLE_MAX_CONTENT_WIDTH_PX / (density.coerceAtLeast(0.5f) * duration),
        ),
    )
    return NleZoomRange(min = minOf(fit, max).coerceAtLeast(0.00001f), max = max)
}

@Serializable
enum class NleTrackType { VIDEO, AUDIO, CANVAS }

@Serializable
enum class NleEditorMode { EDIT, CANVAS }

@Serializable
data class NleMediaSource(
    val id: String,
    val name: String,
    val uri: String,
    val mime: String,
    val durationMs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val channelCount: Int = 0,
)

@Serializable
data class NleTrack(
    val id: String,
    val type: NleTrackType,
    val name: String,
    val muted: Boolean = false,
    val hidden: Boolean = false,
)

/** A source interval placed on the output timeline. Ranges are start-inclusive/end-exclusive. */
@Serializable
data class NleClip(
    val id: String,
    val sourceId: String,
    val trackId: String,
    val timelineStartMs: Long,
    val sourceStartMs: Long,
    val sourceEndMs: Long,
    val speed: Float = 1f,
    val videoEnabled: Boolean = true,
    val audioEnabled: Boolean = false,
    val linkGroupId: String? = null,
    val reversed: Boolean = false,
    val pitch: Float = 1f,
    val videoTransform: NleTransform? = null,
    val keyframes: List<NleClipKeyframe> = emptyList(),
) {
    init {
        require(timelineStartMs >= 0L) { "A clip cannot start before the timeline origin" }
        require(sourceStartMs >= 0L && sourceEndMs > sourceStartMs) {
            "Invalid source range for clip $id"
        }
        require(speed.isFinite() && speed in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED) {
            "Clip speed must be between $NLE_MIN_CLIP_SPEED and $NLE_MAX_CLIP_SPEED"
        }
        require(pitch.isFinite() && pitch in NLE_MIN_AUDIO_PITCH..NLE_MAX_AUDIO_PITCH) {
            "Audio pitch must be between $NLE_MIN_AUDIO_PITCH and $NLE_MAX_AUDIO_PITCH"
        }
        require(videoEnabled != audioEnabled) {
            "A clip must carry exactly one media component (video or audio)"
        }
    }

    val outputDurationMs: Long
        get() = ((sourceEndMs - sourceStartMs).toDouble() / speed).roundToLong().coerceAtLeast(1L)

    /** Effective Media3 speed that makes the rendered duration match the rounded millisecond edit. */
    val timelineSpeed: Float
        get() = ((sourceEndMs - sourceStartMs).toDouble() / outputDurationMs).toFloat()

    val timelineEndMs: Long
        get() = timelineStartMs + outputDurationMs

    /** Fits the source into the project frame while preserving its aspect ratio. */
    fun defaultVideoTransform(
        projectWidth: Int,
        projectHeight: Int,
        sourceWidth: Int,
        sourceHeight: Int,
    ): NleTransform {
        if (projectWidth <= 0 || projectHeight <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
            return NleTransform(0f, 0f, 1f, 1f)
        }
        val scale = minOf(
            projectWidth.toFloat() / sourceWidth.toFloat(),
            projectHeight.toFloat() / sourceHeight.toFloat(),
        )
        val width = (sourceWidth * scale / projectWidth).coerceIn(0.02f, 1f)
        val height = (sourceHeight * scale / projectHeight).coerceIn(0.02f, 1f)
        return NleTransform(
            x = (1f - width) / 2f,
            y = (1f - height) / 2f,
            width = width,
            height = height,
        )
    }

    /**
     * Resolves the clip's on-screen rectangle at a clip-local output time. Explicit keyframes
     * take precedence over the base transform; before the first / after the last keyframe the
     * nearest keyframe value is held.
     */
    fun resolvedVideoTransform(
        projectWidth: Int,
        projectHeight: Int,
        sourceWidth: Int,
        sourceHeight: Int,
        localMs: Long,
    ): NleTransform {
        val fallback = (videoTransform ?: defaultVideoTransform(
            projectWidth = projectWidth,
            projectHeight = projectHeight,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
        )).clampedToFrame()
        if (keyframes.isEmpty()) return fallback
        return nleResolveTransformKeyframes(keyframes, localMs.coerceAtLeast(0L), fallback)
    }

    fun videoKeyframeAt(localMs: Long, toleranceMs: Long = 1L): NleClipKeyframe? =
        keyframes.firstOrNull { kotlin.math.abs(it.timeMs - localMs) <= toleranceMs }

    fun upsertVideoKeyframe(localMs: Long, transform: NleTransform): NleClip {
        val safeTime = localMs.coerceAtLeast(0L)
        val updated = keyframes
            .filterNot { kotlin.math.abs(it.timeMs - safeTime) <= 1L }
            .plus(NleClipKeyframe(safeTime, transform.clampedToFrame()))
            .sortedBy(NleClipKeyframe::timeMs)
        return copy(keyframes = updated)
    }

    fun removeVideoKeyframe(localMs: Long): NleClip {
        val updated = keyframes.filterNot { kotlin.math.abs(it.timeMs - localMs) <= 1L }
        return if (updated.size == keyframes.size) this else copy(keyframes = updated)
    }

    /** Keeps keyframes attached to their content when the start is trimmed by [deltaMs]. */
    fun shiftedKeyframesForStartTrim(deltaMs: Long, newDurationMs: Long): List<NleClipKeyframe> {
        if (keyframes.isEmpty()) return keyframes
        return keyframes.mapNotNull { keyframe ->
            val shifted = keyframe.timeMs - deltaMs
            if (shifted < 0L || shifted > newDurationMs) null else keyframe.copy(timeMs = shifted)
        }.sortedBy(NleClipKeyframe::timeMs)
    }

    fun clampedKeyframes(maxDurationMs: Long): List<NleClipKeyframe> =
        if (keyframes.isEmpty()) {
            keyframes
        } else {
            keyframes.filter { it.timeMs <= maxDurationMs }
        }

    fun scaledKeyframes(oldDurationMs: Long, newDurationMs: Long): List<NleClipKeyframe> {
        if (keyframes.isEmpty() || oldDurationMs <= 0L || newDurationMs <= 0L) return keyframes
        val ratio = newDurationMs.toFloat() / oldDurationMs.toFloat()
        return keyframes
            .map { keyframe ->
                keyframe.copy(
                    timeMs = (keyframe.timeMs * ratio).roundToLong().coerceIn(0L, newDurationMs),
                )
            }
            .distinctBy { it.timeMs }
            .sortedBy(NleClipKeyframe::timeMs)
    }
}

@Serializable
data class NleProject(
    val sources: List<NleMediaSource>,
    val tracks: List<NleTrack>,
    val clips: List<NleClip>,
    val canvasItems: List<MediaCanvasItem> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
) {
    val durationMs: Long
        get() = maxOf(
            1L,
            clips.filter { track(it.trackId)?.hidden == false }.maxOfOrNull(NleClip::timelineEndMs) ?: 0L,
            // Muted/hidden canvas tracks are not rendered or exported, so they must not stretch
            // the project (and add a black tail) beyond the visible content.
            visibleCanvasItems().maxOfOrNull(MediaCanvasItem::endMs) ?: 0L,
        )

    fun source(id: String): NleMediaSource? = sources.firstOrNull { it.id == id }

    fun track(id: String): NleTrack? = tracks.firstOrNull { it.id == id }

    fun clip(id: String): NleClip? = clips.firstOrNull { it.id == id }
}

/** Creates the initial one-video-track project used when media is first added to the editor. */
fun nleProjectForSource(source: NleMediaSource): NleProject {
    require(source.hasVideo || source.hasAudio) { "A source needs at least one media component" }
    val trackType = if (source.hasVideo) NleTrackType.VIDEO else NleTrackType.AUDIO
    val track = NleTrack(
        id = if (trackType == NleTrackType.VIDEO) "track-video" else "track-audio",
        type = trackType,
        name = if (trackType == NleTrackType.VIDEO) "Video" else "Audio",
    )
    val clip = NleClip(
        id = "clip-${source.id}",
        sourceId = source.id,
        trackId = track.id,
        timelineStartMs = 0L,
        sourceStartMs = 0L,
        sourceEndMs = source.durationMs,
        videoEnabled = source.hasVideo,
        audioEnabled = !source.hasVideo && source.hasAudio,
    )
    return NleProject(
        sources = listOf(source),
        tracks = listOf(track),
        clips = listOf(clip),
        width = source.width,
        height = source.height,
    )
}

/**
 * Media3's constant-power stereo downmix matrix supports 1..6 input channels. Larger layouts are
 * left untouched instead of crashing the composition builder.
 */
internal const val NLE_MAX_MIXABLE_CHANNELS = 6

internal fun nleCanMixToStereo(channelCount: Int): Boolean =
    channelCount in 1..NLE_MAX_MIXABLE_CHANNELS

/** Which media tracks an item still contributes after clip flags and track state are applied. */
internal data class NleClipOutputFlags(
    val video: Boolean,
    val audio: Boolean,
) {
    val isEmpty: Boolean
        get() = !video && !audio
}

/**
 * Resolves the effective audio/video tracks for one clip. Hidden video tracks and muted audio
 * tracks never reach the composition builder; the remaining combinations never remove both tracks.
 */
internal fun nleClipOutputFlags(
    track: NleTrack,
    clip: NleClip,
    source: NleMediaSource,
): NleClipOutputFlags = NleClipOutputFlags(
    video = track.type == NleTrackType.VIDEO && !track.hidden && clip.videoEnabled && source.hasVideo,
    audio = track.type == NleTrackType.AUDIO && !track.muted && clip.audioEnabled && source.hasAudio,
)

/** Hidden video tracks and muted audio tracks are omitted from the Media3 composition. */
internal fun nleTrackIsExported(track: NleTrack): Boolean = when (track.type) {
    NleTrackType.VIDEO -> !track.hidden
    NleTrackType.AUDIO -> !track.muted
    NleTrackType.CANVAS -> !track.muted && !track.hidden
}
