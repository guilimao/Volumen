package dev.volumen.android.ui.library

import kotlin.math.roundToLong

internal const val NLE_MIN_CLIP_SPEED = 0.25f
internal const val NLE_MAX_CLIP_SPEED = 4f

enum class NleTrackType { VIDEO, AUDIO }

enum class NleEditorMode { EDIT, CANVAS, AUDIO }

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

data class NleTrack(
    val id: String,
    val type: NleTrackType,
    val name: String,
    val muted: Boolean = false,
    val hidden: Boolean = false,
)

/** A source interval placed on the output timeline. Ranges are start-inclusive/end-exclusive. */
data class NleClip(
    val id: String,
    val sourceId: String,
    val trackId: String,
    val timelineStartMs: Long,
    val sourceStartMs: Long,
    val sourceEndMs: Long,
    val speed: Float = 1f,
    val videoEnabled: Boolean = true,
    val audioEnabled: Boolean = true,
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
    }

    val outputDurationMs: Long
        get() = ((sourceEndMs - sourceStartMs).toDouble() / speed).roundToLong().coerceAtLeast(1L)

    /** Effective Media3 speed that makes the rendered duration match the rounded millisecond edit. */
    val timelineSpeed: Float
        get() = ((sourceEndMs - sourceStartMs).toDouble() / outputDurationMs).toFloat()

    val timelineEndMs: Long
        get() = timelineStartMs + outputDurationMs
}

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
    val track = NleTrack(
        id = "track-video",
        type = NleTrackType.VIDEO,
        name = "Video",
    )
    val clip = NleClip(
        id = "clip-${source.id}",
        sourceId = source.id,
        trackId = track.id,
        timelineStartMs = 0L,
        sourceStartMs = 0L,
        sourceEndMs = source.durationMs,
        videoEnabled = source.hasVideo,
        audioEnabled = source.hasAudio,
    )
    return NleProject(
        sources = listOf(source),
        tracks = listOf(track),
        clips = listOf(clip),
        width = source.width,
        height = source.height,
    )
}
