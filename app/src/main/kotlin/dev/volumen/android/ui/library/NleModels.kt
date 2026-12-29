package dev.volumen.android.ui.library

import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

internal const val NLE_MIN_CLIP_SPEED = 0.25f
internal const val NLE_MAX_CLIP_SPEED = 4f
internal const val NLE_MAX_ZOOM_DP_PER_MS = 0.24f
internal const val NLE_MAX_CONTENT_WIDTH_PX = 100_000_000f

internal data class NleZoomRange(val min: Float, val max: Float)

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
enum class NleTrackType { VIDEO, AUDIO }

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
) {
    init {
        require(timelineStartMs >= 0L) { "A clip cannot start before the timeline origin" }
        require(sourceStartMs >= 0L && sourceEndMs > sourceStartMs) {
            "Invalid source range for clip $id"
        }
        require(speed.isFinite() && speed in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED) {
            "Clip speed must be between $NLE_MIN_CLIP_SPEED and $NLE_MAX_CLIP_SPEED"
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
            canvasItems.maxOfOrNull(MediaCanvasItem::endMs) ?: 0L,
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
}
