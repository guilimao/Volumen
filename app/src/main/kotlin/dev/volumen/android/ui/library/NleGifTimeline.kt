package dev.volumen.android.ui.library

/**
 * GIF editing keeps one video track, one source and a gap-free clip order. The exporter still
 * consumes the legacy segment list, so [toGifSegments] is the single bridge between the NLE
 * project and the existing GIF/FFmpeg pipeline.
 */
internal fun NleProject.videoContentEndMs(): Long =
    clips
        .filter {
            val track = track(it.trackId)
            track?.type == NleTrackType.VIDEO && !track.hidden
        }
        .maxOfOrNull(NleClip::timelineEndMs) ?: 0L

internal fun NleProject.gifTimelineIssue(): String? {
    val videoTracks = tracks.filter { it.type == NleTrackType.VIDEO }
    if (videoTracks.size != 1) return "GIF 时间轴需要且只能有一条视频轨"
    if (tracks.any { it.type == NleTrackType.AUDIO }) return "GIF 时间轴不能包含音频轨"
    if (tracks.any { track -> track.type == NleTrackType.CANVAS && clips.any { it.trackId == track.id } }) {
        return "画布轨道不能包含媒体片段"
    }
    if (clips.isEmpty()) return "GIF 时间轴至少需要一个片段"
    val usedSourceIds = clips.map { it.sourceId }.distinct()
    if (usedSourceIds.size != 1) return "GIF 时间轴只能使用一个源文件"
    val source = source(usedSourceIds.single()) ?: return "GIF 源文件不存在"
    val track = videoTracks.single()
    var cursorMs = 0L
    clips.sortedBy { it.timelineStartMs }.forEach { clip ->
        if (clip.trackId != track.id) return "GIF 片段必须位于视频轨"
        if (!clip.videoEnabled || clip.audioEnabled) return "GIF 片段不能包含音频"
        if (clip.timelineStartMs != cursorMs) return "GIF 片段必须首尾相接"
        if (clip.sourceStartMs < 0L ||
            clip.sourceEndMs > source.durationMs ||
            clip.sourceEndMs <= clip.sourceStartMs
        ) {
            return "GIF 片段超出源时长"
        }
        cursorMs = clip.timelineEndMs
    }
    if (canvasItems.any { it.endMs > cursorMs }) return "画布图层超出 GIF 时间轴"
    return null
}

internal fun NleProject.toGifSegments(): List<TrimSegment> =
    clips
        .sortedBy { it.timelineStartMs }
        .map { clip ->
            TrimSegment(
                id = clip.id,
                sourceStartMs = clip.sourceStartMs,
                sourceEndMs = clip.sourceEndMs,
                speed = clip.speed,
            )
        }

/**
 * Compacts GIF clips in timeline order and clamps canvas layers to the resulting content end.
 * This is idempotent and is also applied after every project edit.
 */
internal fun NleProject.normalizeGifProject(): NleProject {
    val videoTracks = tracks.filter { it.type == NleTrackType.VIDEO }.take(1)
    if (videoTracks.isEmpty()) return this
    val track = videoTracks.single()
    val sourcesById = sources.associateBy(NleMediaSource::id)
    val sorted = clips
        .filter { it.trackId == track.id && sourcesById[it.sourceId] != null }
        .sortedWith(
            compareBy<NleClip> { it.timelineStartMs }
                .thenBy { it.sourceStartMs }
                .thenBy { it.id },
        )
    var cursorMs = 0L
    val normalizedClips = sorted.map { clip ->
        val source = sourcesById.getValue(clip.sourceId)
        val normalized = clip.copy(
            timelineStartMs = cursorMs,
            videoEnabled = source.hasVideo,
            audioEnabled = false,
            linkGroupId = null,
        )
        cursorMs += normalized.outputDurationMs
        normalized
    }
    val contentEndMs = cursorMs
    val normalizedCanvas = canvasItems.mapNotNull { item ->
        if (item.startMs >= contentEndMs) {
            null
        } else {
            item.copy(endMs = item.endMs.coerceAtMost(contentEndMs))
        }
    }
    return copy(
        tracks = videoTracks + canvasTracks(),
        clips = normalizedClips,
        canvasItems = normalizedCanvas,
    ).ensureCanvasTracks(createIfMissing = false)
}

/** Free-form drag intent: shift selected clips, then compact into the GIF order. */
internal fun NleProject.shiftGifClips(selectedClipIds: Set<String>, deltaMs: Long): NleProject {
    val expanded = expandClipSelection(selectedClipIds)
    if (expanded.isEmpty()) return this
    val ordered = clips
        .map { clip ->
            val desiredStartMs = if (clip.id in expanded) {
                clip.timelineStartMs + deltaMs
            } else {
                clip.timelineStartMs
            }
            clip to desiredStartMs
        }
        .sortedWith(
            compareBy<Pair<NleClip, Long>> { it.second }
                .thenBy { it.first.timelineStartMs }
                .thenBy { it.first.sourceStartMs }
                .thenBy { it.first.id },
        )
    var cursorMs = 0L
    val shifted = ordered.map { (clip, _) ->
        val normalized = clip.copy(
            timelineStartMs = cursorMs,
            videoEnabled = source(clip.sourceId)?.hasVideo ?: clip.videoEnabled,
            audioEnabled = false,
            linkGroupId = null,
        )
        cursorMs += normalized.outputDurationMs
        normalized
    }
    val contentEndMs = cursorMs
    val clampedCanvas = canvasItems.mapNotNull { item ->
        if (item.startMs >= contentEndMs) {
            null
        } else {
            item.copy(endMs = item.endMs.coerceAtMost(contentEndMs))
        }
    }
    return copy(clips = shifted, canvasItems = clampedCanvas).normalizeGifProject()
}

internal fun NleProject.reorderGifClip(clipId: String, offset: Int): NleProject {
    val sorted = clips.sortedBy { it.timelineStartMs }.toMutableList()
    val fromIndex = sorted.indexOfFirst { it.id == clipId }
    if (fromIndex < 0) return this
    val toIndex = (fromIndex + offset).coerceIn(0, sorted.lastIndex)
    if (toIndex == fromIndex) return this
    val moving = sorted.removeAt(fromIndex)
    sorted.add(toIndex, moving)
    var cursorMs = 0L
    val reordered = sorted.map { clip ->
        val normalized = clip.copy(timelineStartMs = cursorMs)
        cursorMs += normalized.outputDurationMs
        normalized
    }
    return copy(clips = reordered).normalizeGifProject()
}

internal fun NleProject.addGifClip(
    sourceId: String,
    sourceStartMs: Long,
    sourceEndMs: Long,
): NleProject {
    val source = source(sourceId) ?: return this
    if (sourceStartMs < 0L || sourceEndMs > source.durationMs || sourceEndMs <= sourceStartMs) {
        return this
    }
    val track = tracks.firstOrNull { it.type == NleTrackType.VIDEO } ?: return this
    val clip = NleClip(
        id = nextId("clip-$sourceId"),
        sourceId = sourceId,
        trackId = track.id,
        timelineStartMs = videoContentEndMs(),
        sourceStartMs = sourceStartMs,
        sourceEndMs = sourceEndMs,
        videoEnabled = true,
        audioEnabled = false,
    )
    return copy(clips = clips + clip).normalizeGifProject()
}

internal fun NleProject.trimGifClipStart(clipId: String, newSourceStartMs: Long): NleProject {
    val clip = clip(clipId) ?: return this
    if (newSourceStartMs < 0L || newSourceStartMs >= clip.sourceEndMs) return this
    if ((clip.sourceEndMs - newSourceStartMs).toDouble() / clip.speed < NLE_MIN_CLIP_DURATION_MS) {
        return this
    }
    return copy(
        clips = clips.map { if (it.id == clipId) it.copy(sourceStartMs = newSourceStartMs) else it },
    ).normalizeGifProject()
}

internal fun NleProject.trimGifClipEnd(clipId: String, newSourceEndMs: Long): NleProject {
    val clip = clip(clipId) ?: return this
    val source = source(clip.sourceId) ?: return this
    if (newSourceEndMs > source.durationMs || newSourceEndMs <= clip.sourceStartMs) return this
    if ((newSourceEndMs - clip.sourceStartMs).toDouble() / clip.speed < NLE_MIN_CLIP_DURATION_MS) {
        return this
    }
    return copy(
        clips = clips.map { if (it.id == clipId) it.copy(sourceEndMs = newSourceEndMs) else it },
    ).normalizeGifProject()
}

internal fun NleProject.setGifClipSourceRange(
    clipId: String,
    sourceStartMs: Long,
    sourceEndMs: Long,
): NleProject {
    val clip = clip(clipId) ?: return this
    val source = source(clip.sourceId) ?: return this
    if (sourceStartMs < 0L || sourceEndMs > source.durationMs || sourceEndMs <= sourceStartMs) {
        return this
    }
    if ((sourceEndMs - sourceStartMs).toDouble() / clip.speed < NLE_MIN_CLIP_DURATION_MS) {
        return this
    }
    return copy(
        clips = clips.map {
            if (it.id == clipId) it.copy(sourceStartMs = sourceStartMs, sourceEndMs = sourceEndMs) else it
        },
    ).normalizeGifProject()
}

internal fun NleProject.setGifClipsSpeed(selectedClipIds: Set<String>, speed: Float): NleProject {
    val expanded = expandClipSelection(selectedClipIds)
    if (expanded.isEmpty()) return this
    if (!speed.isFinite() || speed !in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED) return this
    return copy(
        clips = clips.map { if (it.id in expanded) it.copy(speed = speed) else it },
    ).normalizeGifProject()
}

internal fun shiftCanvasItemsForClip(
    items: List<MediaCanvasItem>,
    clipStartMs: Long,
    clipEndMs: Long,
    outputDurationMs: Long,
): List<MediaCanvasItem> = items.mapNotNull { item ->
    if (item.endMs <= clipStartMs || item.startMs >= clipEndMs) {
        null
    } else {
        val start = (item.startMs - clipStartMs).coerceAtLeast(0L)
        val end = (item.endMs - clipStartMs).coerceAtMost(outputDurationMs)
        if (end <= start) null else item.copy(startMs = start, endMs = end)
    }
}
