package dev.volumen.android.ui.library

/** Canvas tracks are first-class tracks so they can be added, renamed, muted and deleted. */
internal fun NleProject.canvasTracks(): List<NleTrack> =
    tracks.filter { it.type == NleTrackType.CANVAS }

/**
 * Makes sure a project has canvas tracks and that every canvas layer points at one of them.
 *
 * Older project files (and projects created before canvas tracks existed) store items without a
 * track id. They are migrated by turning each overlapping lane into its own canvas track, which
 * preserves the previous timeline layout. When [createIfMissing] is true an empty project gets one
 * empty canvas track (initial load/new project); edits pass false so deleting the last canvas
 * track stays deleted. Empty tracks are never removed automatically afterwards.
 */
internal fun NleProject.ensureCanvasTracks(createIfMissing: Boolean = true): NleProject {
    val existing = canvasTracks()
    if (existing.isEmpty()) {
        val lanes = nleCanvasLanes(canvasItems)
        if (lanes.isEmpty()) {
            if (!createIfMissing) return this
            val track = NleTrack(
                id = nextId("track-canvas"),
                type = NleTrackType.CANVAS,
                name = "画布",
            )
            return copy(tracks = tracks + track)
        }
        val usedNames = tracks.mapTo(mutableSetOf(), NleTrack::name)
        var result = this
        lanes.forEachIndexed { index, lane ->
            val base = if (index == 0) "画布" else "画布 ${index + 1}"
            var name = base
            var suffix = 2
            while (name in usedNames) {
                name = "$base ${suffix++}"
            }
            usedNames += name
            val track = NleTrack(
                id = result.nextId("track-canvas"),
                type = NleTrackType.CANVAS,
                name = name,
            )
            val laneIds = lane.mapTo(mutableSetOf(), MediaCanvasItem::id)
            result = result.copy(
                tracks = result.tracks + track,
                canvasItems = result.canvasItems.map { item ->
                    if (item.id in laneIds) item.copy(trackId = track.id) else item
                },
            )
        }
        return result
    }
    val validIds = existing.mapTo(mutableSetOf(), NleTrack::id)
    val defaultTrackId = existing.first().id
    val assigned = canvasItems.map { item ->
        if (item.trackId != null && item.trackId in validIds) {
            item
        } else {
            item.copy(trackId = defaultTrackId)
        }
    }
    return if (assigned == canvasItems) this else copy(canvasItems = assigned)
}

internal fun NleProject.canvasItemsForTrack(trackId: String): List<MediaCanvasItem> =
    canvasItems.filter { it.trackId == trackId }

/**
 * Canvas layers that should be rendered/exported. Items on a muted or hidden canvas track are
 * skipped; projects without canvas tracks (legacy/tests) keep rendering their layers.
 */
internal fun NleProject.visibleCanvasItems(
    items: List<MediaCanvasItem> = canvasItems,
): List<MediaCanvasItem> {
    if (items.isEmpty()) return emptyList()
    val tracks = canvasTracks()
    if (tracks.isEmpty()) return items
    val defaultTrack = tracks.first()
    return items.filter { item ->
        val track = item.trackId?.let(::track)?.takeIf { it.type == NleTrackType.CANVAS }
            ?: defaultTrack
        !track.muted && !track.hidden
    }
}
