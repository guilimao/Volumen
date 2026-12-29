package dev.volumen.android.ui.library

import kotlin.math.ceil
import kotlin.math.roundToLong

internal const val NLE_MIN_CLIP_DURATION_MS = 100L
internal const val NLE_MAX_TRACKS_PER_TYPE = 4

/** Expands selected clip ids to every member of the link groups they belong to. */
internal fun NleProject.expandClipSelection(selectedClipIds: Set<String>): Set<String> {
    if (selectedClipIds.isEmpty()) return emptySet()
    val linkGroups = clips
        .filter { it.id in selectedClipIds }
        .mapNotNull(NleClip::linkGroupId)
        .toSet()
    return clips
        .filter { clip ->
            clip.id in selectedClipIds ||
                (clip.linkGroupId != null && clip.linkGroupId in linkGroups)
        }
        .mapTo(mutableSetOf(), NleClip::id)
}

/** Returns selected link groups, each as one list. Unlinked clips form single-item groups. */
internal fun NleProject.selectedClipGroups(selectedClipIds: Set<String>): List<List<NleClip>> {
    val expanded = expandClipSelection(selectedClipIds)
    return clips
        .filter { it.id in expanded }
        .groupBy { it.linkGroupId ?: it.id }
        .values
        .toList()
}

/** A video track may only carry video clips and an audio track only audio clips. */
internal fun NleProject.strictTrackIssue(): String? {
    clips.forEach { clip ->
        val track = track(clip.trackId) ?: return "Unknown track ${clip.trackId}"
        val source = source(clip.sourceId) ?: return "Unknown source ${clip.sourceId}"
        when (track.type) {
            NleTrackType.VIDEO -> if (!clip.videoEnabled || clip.audioEnabled || !source.hasVideo) {
                return "Video track ${track.id} contains a non-video clip"
            }
            NleTrackType.AUDIO -> if (clip.videoEnabled || !clip.audioEnabled || !source.hasAudio) {
                return "Audio track ${track.id} contains a non-audio clip"
            }
            NleTrackType.CANVAS -> return "Canvas track ${track.id} cannot carry media clips"
        }
    }
    return null
}

/** Adds media to a compatible track, moving the new clip to the track tail when it overlaps. */
fun NleProject.addSourceClip(
    source: NleMediaSource,
    trackId: String,
    timelineStartMs: Long,
): NleProject {
    if (timelineStartMs < 0L || source.durationMs <= 0L) return this
    val track = track(trackId) ?: return this
    val videoEnabled = track.type == NleTrackType.VIDEO && source.hasVideo
    val audioEnabled = track.type == NleTrackType.AUDIO && source.hasAudio
    if (!videoEnabled && !audioEnabled) return this
    if (track.type == NleTrackType.VIDEO && !source.hasVideo) return this
    if (track.type == NleTrackType.AUDIO && !source.hasAudio) return this

    val outputDurationMs = source.durationMs.coerceAtLeast(1L)
    if (timelineStartMs > Long.MAX_VALUE - outputDurationMs) return this
    val requestedEndMs = timelineStartMs + outputDurationMs
    val startMs = if (hasOverlap(trackId, timelineStartMs, requestedEndMs)) {
        trackEndMs(trackId)
    } else {
        timelineStartMs
    }
    if (startMs > Long.MAX_VALUE - outputDurationMs) return this
    val clip = NleClip(
        id = nextId("clip-${source.id}"),
        sourceId = source.id,
        trackId = trackId,
        timelineStartMs = startMs,
        sourceStartMs = 0L,
        sourceEndMs = source.durationMs,
        videoEnabled = videoEnabled,
        audioEnabled = audioEnabled,
    )
    val sources = if (source(source.id) == null) this.sources + source else this.sources
    return copy(sources = sources, clips = clips + clip)
}

/**
 * Creates the initial project for a media source. Video with audio is split into a linked
 * video-only clip and audio-only clip so tracks never mix media components.
 */
fun nleProjectForSourceWithAudio(source: NleMediaSource): NleProject {
    require(source.hasVideo || source.hasAudio) { "A source needs at least one media component" }
    val base = NleProject(
        sources = listOf(source),
        tracks = emptyList(),
        clips = emptyList(),
        width = source.width,
        height = source.height,
    )
    return base.addSourceMedia(source, preferredTrackId = null, timelineStartMs = 0L)
}

/**
 * Imports one source, splitting video and audio into linked clips on typed tracks. Both parts
 * start at the same timeline position; if either target track is occupied, the pair moves to the
 * tail of the later track so the link stays aligned.
 */
fun NleProject.addSourceMedia(
    source: NleMediaSource,
    preferredTrackId: String? = null,
    timelineStartMs: Long,
): NleProject {
    if (timelineStartMs < 0L || source.durationMs <= 0L) return this
    if (!source.hasVideo && !source.hasAudio) return this
    var result = this
    val preferred = preferredTrackId?.let { result.track(it) }
    var videoTrack: NleTrack? = null
    var audioTrack: NleTrack? = null
    if (source.hasVideo) {
        videoTrack = preferred?.takeIf { it.type == NleTrackType.VIDEO }
            ?: result.tracks.firstOrNull { it.type == NleTrackType.VIDEO }
        if (videoTrack == null) {
            result = result.addTrack(NleTrackType.VIDEO)
            videoTrack = result.tracks.last()
        }
    }
    if (source.hasAudio) {
        audioTrack = preferred?.takeIf { it.type == NleTrackType.AUDIO }
            ?: result.tracks.firstOrNull { it.type == NleTrackType.AUDIO }
        if (audioTrack == null) {
            result = result.addTrack(NleTrackType.AUDIO)
            audioTrack = result.tracks.last()
        }
    }
    val targetTracks = listOfNotNull(videoTrack, audioTrack)
    if (targetTracks.isEmpty()) return this
    val outputDurationMs = source.durationMs.coerceAtLeast(1L)
    if (timelineStartMs > Long.MAX_VALUE - outputDurationMs) return this
    val requestedEndMs = timelineStartMs + outputDurationMs
    val startMs = if (targetTracks.any { result.hasOverlap(it.id, timelineStartMs, requestedEndMs) }) {
        targetTracks.maxOf { result.trackEndMs(it.id) }
    } else {
        timelineStartMs
    }
    if (startMs > Long.MAX_VALUE - outputDurationMs) return this
    val usedIds = result.allIds().toMutableSet()
    val linkGroupId = if (videoTrack != null && audioTrack != null) {
        freshId("link-${source.id}", usedIds).also { usedIds += it }
    } else {
        null
    }
    val sources = if (result.source(source.id) == null) result.sources + source else result.sources
    val newClips = buildList {
        if (videoTrack != null) {
            val id = freshId("clip-${source.id}", usedIds).also { usedIds += it }
            add(
                NleClip(
                    id = id,
                    sourceId = source.id,
                    trackId = videoTrack.id,
                    timelineStartMs = startMs,
                    sourceStartMs = 0L,
                    sourceEndMs = source.durationMs,
                    videoEnabled = true,
                    audioEnabled = false,
                    linkGroupId = linkGroupId,
                ),
            )
        }
        if (audioTrack != null) {
            val id = freshId("clip-${source.id}-audio", usedIds).also { usedIds += it }
            add(
                NleClip(
                    id = id,
                    sourceId = source.id,
                    trackId = audioTrack.id,
                    timelineStartMs = startMs,
                    sourceStartMs = 0L,
                    sourceEndMs = source.durationMs,
                    videoEnabled = false,
                    audioEnabled = true,
                    linkGroupId = linkGroupId,
                ),
            )
        }
    }
    return result.copy(sources = sources, clips = result.clips + newClips)
}

/** Moves a clip and its linked group together, preserving every member's relative offset. */
fun NleProject.moveClip(
    clipId: String,
    newStartMs: Long,
    newTrackId: String? = null,
): NleProject {
    val clip = clip(clipId) ?: return this
    if (newStartMs < 0L) return this
    val destinationTrackId = newTrackId ?: clip.trackId
    val destinationTrack = track(destinationTrackId) ?: return this
    if (!canPlaceOnTrack(clip, destinationTrack)) return this
    if (clip.timelineStartMs == newStartMs && clip.trackId == destinationTrackId) return this
    val group = linkedClips(clip)
    val groupIds = group.mapTo(mutableSetOf(), NleClip::id)
    val deltaMs = newStartMs - clip.timelineStartMs
    val moves = group.map { member ->
        val memberStartMs = if (member.id == clip.id) {
            newStartMs
        } else {
            shiftTime(member.timelineStartMs, deltaMs) ?: return this
        }
        if (memberStartMs < 0L || memberStartMs > Long.MAX_VALUE - member.outputDurationMs) return this
        val memberTrackId = if (member.id == clip.id) destinationTrackId else member.trackId
        val memberTrack = track(memberTrackId) ?: return this
        if (!canPlaceOnTrack(member, memberTrack)) return this
        if (hasOverlap(memberTrackId, memberStartMs, memberStartMs + member.outputDurationMs, groupIds)) {
            return this
        }
        member.id to member.copy(timelineStartMs = memberStartMs, trackId = memberTrackId)
    }.toMap()
    if (group.map { moves.getValue(it.id) }.hasInternalOverlap()) return this
    return copy(clips = clips.map { moves[it.id] ?: it })
}

/**
 * Moves every selected link group by [deltaMs]. Only the primary clip may change track; its linked
 * partners keep their tracks so separated video/audio stays on compatible rows.
 */
fun NleProject.moveClips(
    selectedClipIds: Set<String>,
    primaryClipId: String,
    deltaMs: Long,
    newTrackId: String? = null,
): NleProject {
    val primary = clip(primaryClipId) ?: return this
    val movingIds = expandClipSelection(selectedClipIds)
    if (primary.id !in movingIds) return this
    if (deltaMs == 0L && (newTrackId == null || newTrackId == primary.trackId)) return this
    val destinationTrackId = newTrackId ?: primary.trackId
    val destinationTrack = track(destinationTrackId) ?: return this
    if (!canPlaceOnTrack(primary, destinationTrack)) return this
    val moving = clips.filter { it.id in movingIds }
    val moves = moving.map { member ->
        val memberStartMs = shiftTime(member.timelineStartMs, deltaMs) ?: return this
        if (memberStartMs < 0L || memberStartMs > Long.MAX_VALUE - member.outputDurationMs) return this
        val memberTrackId = if (member.id == primary.id) destinationTrackId else member.trackId
        val memberTrack = track(memberTrackId) ?: return this
        if (!canPlaceOnTrack(member, memberTrack)) return this
        if (hasOverlap(
                memberTrackId,
                memberStartMs,
                memberStartMs + member.outputDurationMs,
                movingIds,
            )
        ) {
            return this
        }
        member.id to member.copy(timelineStartMs = memberStartMs, trackId = memberTrackId)
    }.toMap()
    if (moving.map { moves.getValue(it.id) }.hasInternalOverlap()) return this
    return copy(clips = clips.map { moves[it.id] ?: it })
}

/** Trims the left edge of a linked group while preserving every member's timeline end. */
fun NleProject.trimClipStart(clipId: String, newTimelineStartMs: Long): NleProject {
    val clip = clip(clipId) ?: return this
    val group = linkedClips(clip)
    if (!group.sharesSourceEdit(clip)) return this
    val timelineEndMs = clip.timelineEndMs
    if (newTimelineStartMs < 0L || newTimelineStartMs > timelineEndMs - NLE_MIN_CLIP_DURATION_MS) {
        return this
    }
    if (newTimelineStartMs == clip.timelineStartMs) return this
    val source = source(clip.sourceId) ?: return this
    if (clip.sourceEndMs > source.durationMs) return this
    val outputDurationMs = timelineEndMs - newTimelineStartMs
    val durationRange = sourceDurationRange(outputDurationMs, clip.speed) ?: return this
    val firstSourceStart = (clip.sourceEndMs - durationRange.last).coerceAtLeast(0L)
    val lastSourceStart = clip.sourceEndMs - durationRange.first
    if (firstSourceStart > lastSourceStart) return this
    val preferredSourceStart = clip.sourceStartMs +
        ((newTimelineStartMs - clip.timelineStartMs).toDouble() * clip.speed).roundToLong()
    val sourceStartMs = matchingSourcePosition(
        preferred = preferredSourceStart,
        range = firstSourceStart..lastSourceStart,
        sourceEndMs = clip.sourceEndMs,
        speed = clip.speed,
        outputDurationMs = outputDurationMs,
    ) ?: return this
    val groupIds = group.mapTo(mutableSetOf(), NleClip::id)
    val deltaMs = newTimelineStartMs - clip.timelineStartMs
    val trims = group.map { member ->
        val memberStartMs = shiftTime(member.timelineStartMs, deltaMs) ?: return this
        // Trimming the start preserves the timeline end; only the start moves. Using a shifted
        // end here both rejected legal trims when a later clip sat before oldEnd + delta and made
        // the minimum-duration check compare the wrong range.
        val memberEndMs = member.timelineEndMs
        if (memberStartMs < 0L || memberEndMs - memberStartMs < NLE_MIN_CLIP_DURATION_MS) return this
        if (hasOverlap(member.trackId, memberStartMs, memberEndMs, groupIds)) return this
        member.id to member.copy(
            timelineStartMs = memberStartMs,
            sourceStartMs = sourceStartMs,
            keyframes = member.shiftedKeyframesForStartTrim(
                deltaMs = deltaMs,
                newDurationMs = memberEndMs - memberStartMs,
            ),
        )
    }.toMap()
    return copy(
        clips = clips.map {
            trims[it.id] ?: it
        },
    )
}

/** Trims the right edge of a linked group while preserving every member's timeline start. */
fun NleProject.trimClipEnd(clipId: String, newTimelineEndMs: Long): NleProject {
    val clip = clip(clipId) ?: return this
    val group = linkedClips(clip)
    if (!group.sharesSourceEdit(clip)) return this
    if (newTimelineEndMs < clip.timelineStartMs ||
        newTimelineEndMs - clip.timelineStartMs < NLE_MIN_CLIP_DURATION_MS
    ) {
        return this
    }
    if (newTimelineEndMs == clip.timelineEndMs) return this
    val source = source(clip.sourceId) ?: return this
    if (clip.sourceEndMs > source.durationMs) return this
    val outputDurationMs = newTimelineEndMs - clip.timelineStartMs
    val durationRange = sourceDurationRange(outputDurationMs, clip.speed) ?: return this
    if (clip.sourceStartMs > Long.MAX_VALUE - durationRange.first) return this
    val firstSourceEnd = clip.sourceStartMs + durationRange.first
    if (clip.sourceStartMs > Long.MAX_VALUE - durationRange.last) return this
    val lastSourceEnd = minOf(source.durationMs, clip.sourceStartMs + durationRange.last)
    if (firstSourceEnd > lastSourceEnd) return this
    val preferredSourceEnd = clip.sourceStartMs + (outputDurationMs.toDouble() * clip.speed).roundToLong()
    val sourceEndMs = matchingSourcePosition(
        preferred = preferredSourceEnd,
        range = firstSourceEnd..lastSourceEnd,
        sourceStartMs = clip.sourceStartMs,
        speed = clip.speed,
        outputDurationMs = outputDurationMs,
    ) ?: return this
    val groupIds = group.mapTo(mutableSetOf(), NleClip::id)
    val deltaMs = newTimelineEndMs - clip.timelineEndMs
    val trims = group.map { member ->
        val memberEndMs = shiftTime(member.timelineEndMs, deltaMs) ?: return this
        if (memberEndMs < member.timelineStartMs ||
            memberEndMs - member.timelineStartMs < NLE_MIN_CLIP_DURATION_MS
        ) {
            return this
        }
        if (hasOverlap(member.trackId, member.timelineStartMs, memberEndMs, groupIds)) return this
        member.id to member.copy(
            sourceEndMs = sourceEndMs,
            keyframes = member.clampedKeyframes(memberEndMs - member.timelineStartMs),
        )
    }.toMap()
    return copy(
        clips = clips.map {
            trims[it.id] ?: it
        },
    )
}

/** Splits a clip and every member of its non-null link group at the same relative edit point. */
fun NleProject.splitClipAt(clipId: String, timelinePositionMs: Long): NleProject {
    val target = clip(clipId) ?: return this
    val linkGroupId = target.linkGroupId
    val linkedClips = if (linkGroupId == null) {
        listOf(target)
    } else {
        clips.filter { it.linkGroupId == linkGroupId }
    }
    val splits = linkedClips.map { clip ->
        val relativeOffsetMs = clip.timelineStartMs - target.timelineStartMs
        if (relativeOffsetMs > 0L && timelinePositionMs > Long.MAX_VALUE - relativeOffsetMs) {
            return this
        }
        if (relativeOffsetMs < 0L && timelinePositionMs < Long.MIN_VALUE - relativeOffsetMs) {
            return this
        }
        val positionMs = timelinePositionMs + relativeOffsetMs
        clip to (splitSourcePosition(clip, positionMs) ?: return this)
    }
    val usedIds = allIds().toMutableSet()
    val nextLinkGroupId = linkGroupId?.let { freshId("link-$it-split", usedIds) }
    val replacements = splits.associate { (clip, sourcePositionMs) ->
        val firstId = freshId("${clip.id}-a", usedIds)
        val secondId = freshId("${clip.id}-b", usedIds)
        val firstOutputMs = timelinePositionMs - target.timelineStartMs
        val boundaryTransform = if (clip.keyframes.isEmpty()) {
            null
        } else {
            nleResolveTransformKeyframes(
                keyframes = clip.keyframes,
                localMs = firstOutputMs,
                fallback = clip.videoTransform ?: NleTransform(),
            )
        }
        val firstKeyframes = boundaryTransform?.let { boundary ->
            (clip.keyframes.filter { it.timeMs < firstOutputMs } +
                NleClipKeyframe(firstOutputMs, boundary))
                .distinctBy { it.timeMs }
                .sortedBy(NleClipKeyframe::timeMs)
        }.orEmpty()
        val secondKeyframes = boundaryTransform?.let { boundary ->
            (listOf(NleClipKeyframe(0L, boundary)) +
                clip.keyframes
                    .filter { it.timeMs > firstOutputMs }
                    .map { it.copy(timeMs = it.timeMs - firstOutputMs) })
                .distinctBy { it.timeMs }
                .sortedBy(NleClipKeyframe::timeMs)
        }.orEmpty()
        clip.id to listOf(
            clip.copy(
                id = firstId,
                sourceEndMs = sourcePositionMs,
                keyframes = firstKeyframes,
            ),
            clip.copy(
                id = secondId,
                timelineStartMs = clip.timelineStartMs +
                    ((sourcePositionMs - clip.sourceStartMs).toDouble() / clip.speed).roundToLong(),
                sourceStartMs = sourcePositionMs,
                linkGroupId = nextLinkGroupId,
                keyframes = secondKeyframes,
            ),
        )
    }
    return copy(clips = clips.flatMap { replacements[it.id] ?: listOf(it) })
}

/** Returns whether [splitClipAt] would split [clipId] at this timeline position. */
fun NleProject.canSplitClipAt(clipId: String, timelinePositionMs: Long): Boolean {
    val target = clip(clipId) ?: return false
    val linkGroupId = target.linkGroupId
    val linkedClips = if (linkGroupId == null) {
        listOf(target)
    } else {
        clips.filter { it.linkGroupId == linkGroupId }
    }
    return linkedClips.all { clip ->
        val relativeOffsetMs = clip.timelineStartMs - target.timelineStartMs
        if (relativeOffsetMs > 0L && timelinePositionMs > Long.MAX_VALUE - relativeOffsetMs) {
            return@all false
        }
        if (relativeOffsetMs < 0L && timelinePositionMs < Long.MIN_VALUE - relativeOffsetMs) {
            return@all false
        }
        splitSourcePosition(clip, timelinePositionMs + relativeOffsetMs) != null
    }
}

fun NleProject.deleteClip(clipId: String): NleProject {
    if (clip(clipId) == null) return this
    return copy(clips = clips.filterNot { it.id == clipId })
}

/** Deletes every selected clip and its linked partners in one atomic edit. */
fun NleProject.deleteClips(selectedClipIds: Set<String>): NleProject {
    val expanded = expandClipSelection(selectedClipIds)
    if (expanded.isEmpty()) return this
    return copy(clips = clips.filterNot { it.id in expanded })
}

/** Duplicates a complete link group after the original when possible, otherwise appends the group. */
fun NleProject.duplicateClip(clipId: String): NleProject {
    val clip = clip(clipId) ?: return this
    val group = linkedClips(clip)
    val groupIds = group.mapTo(mutableSetOf(), NleClip::id)
    val preferredStartMs = clip.timelineEndMs
    fun placementsAt(targetStartMs: Long): List<Pair<NleClip, Long>>? {
        val deltaMs = targetStartMs - clip.timelineStartMs
        return group.map { member ->
            val startMs = shiftTime(member.timelineStartMs, deltaMs) ?: return null
            if (startMs < 0L || startMs > Long.MAX_VALUE - member.outputDurationMs) return null
            member to startMs
        }
    }
    fun collides(placements: List<Pair<NleClip, Long>>): Boolean = placements.any { (member, startMs) ->
        hasOverlap(member.trackId, startMs, startMs + member.outputDurationMs, groupIds)
    }

    val preferredPlacements = placementsAt(preferredStartMs) ?: return this
    val placements = if (collides(preferredPlacements)) {
        val groupTailStartMs = group.maxOf { member ->
            val relativeOffsetMs = member.timelineStartMs - clip.timelineStartMs
            val trackEndMs = trackEndMs(member.trackId)
            if (relativeOffsetMs < 0L && trackEndMs > Long.MAX_VALUE + relativeOffsetMs) return this
            trackEndMs - relativeOffsetMs
        }
        placementsAt(groupTailStartMs) ?: return this
    } else {
        preferredPlacements
    }
    if (collides(placements)) return this

    val usedIds = allIds().toMutableSet()
    val newLinkGroupId = clip.linkGroupId?.let { freshId("link-$it-copy", usedIds) }
    val duplicates = placements.map { (member, startMs) ->
        member.copy(
            id = freshId("${member.id}-copy", usedIds),
            timelineStartMs = startMs,
            linkGroupId = newLinkGroupId,
        )
    }
    return copy(clips = clips + duplicates)
}

/** Duplicates each selected link group once, keeping copies clear of every existing clip. */
fun NleProject.duplicateClips(selectedClipIds: Set<String>): NleProject {
    val groups = selectedClipGroups(selectedClipIds)
    if (groups.isEmpty()) return this
    var result = this
    groups.forEach { group ->
        val representative = group.firstOrNull() ?: return@forEach
        val current = result.clip(representative.id) ?: return@forEach
        result = result.duplicateClip(current.id)
    }
    return result
}

/** Applies one speed to every selected link group, rejecting the edit when any overlap appears. */
fun NleProject.setClipsSpeed(selectedClipIds: Set<String>, speed: Float): NleProject {
    val expanded = expandClipSelection(selectedClipIds)
    if (expanded.isEmpty()) return this
    if (!speed.isFinite() || speed !in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED) return this
    val updated = clips.map { clip ->
        if (clip.id in expanded) {
            val newDurationMs = ((clip.sourceEndMs - clip.sourceStartMs).toDouble() / speed)
                .roundToLong()
                .coerceAtLeast(1L)
            clip.copy(
                speed = speed,
                keyframes = clip.scaledKeyframes(clip.outputDurationMs, newDurationMs),
            )
        } else {
            clip
        }
    }
    val changed = updated.filter { it.id in expanded }
    val overlaps = changed.any { changedClip ->
        updated.any { other ->
            other.id != changedClip.id &&
                other.trackId == changedClip.trackId &&
                other.timelineStartMs < changedClip.timelineEndMs &&
                changedClip.timelineStartMs < other.timelineEndMs
        }
    }
    if (overlaps) return this
    return copy(clips = updated)
}

/** Breaks link groups for all selected clips, leaving their timing and tracks untouched. */
fun NleProject.unlinkClips(selectedClipIds: Set<String>): NleProject {
    val expanded = expandClipSelection(selectedClipIds)
    if (expanded.isEmpty()) return this
    if (clips.none { it.id in expanded && it.linkGroupId != null }) return this
    return copy(
        clips = clips.map { clip ->
            if (clip.id in expanded) clip.copy(linkGroupId = null) else clip
        },
    )
}

fun NleProject.addTrack(type: NleTrackType): NleProject {
    val baseName = when (type) {
        NleTrackType.VIDEO -> "Video"
        NleTrackType.AUDIO -> "Audio"
        NleTrackType.CANVAS -> "画布"
    }
    val usedNames = tracks.mapTo(mutableSetOf(), NleTrack::name)
    val name = if (baseName !in usedNames) {
        baseName
    } else {
        var index = 2
        while ("$baseName $index" in usedNames) index++
        "$baseName $index"
    }
    return copy(
        tracks = tracks + NleTrack(
            id = nextId("track-${type.name.lowercase()}"),
            type = type,
            name = name,
        ),
    )
}

/** Removes a track and its clips; clips linked from other tracks are unlinked, not deleted. */
fun NleProject.deleteTrack(trackId: String): NleProject {
    val target = track(trackId) ?: return this
    if (target.type == NleTrackType.CANVAS) {
        return copy(
            tracks = tracks.filterNot { it.id == trackId },
            canvasItems = canvasItems.filterNot { it.trackId == trackId },
        )
    }
    val removed = clips.filter { it.trackId == trackId }
    val removedGroups = removed.mapNotNull(NleClip::linkGroupId).toSet()
    val remaining = clips
        .filterNot { it.trackId == trackId }
        .map { clip ->
            if (clip.linkGroupId != null && clip.linkGroupId in removedGroups) {
                clip.copy(linkGroupId = null)
            } else {
                clip
            }
        }
    return copy(
        tracks = tracks.filterNot { it.id == trackId },
        clips = remaining,
    )
}

/** Renames a track; blank names are ignored so the track header never becomes unreadable. */
fun NleProject.renameTrack(trackId: String, name: String): NleProject {
    val trimmed = name.trim()
    if (trimmed.isEmpty() || track(trackId)?.name == trimmed) return this
    return copy(tracks = tracks.map { if (it.id == trackId) it.copy(name = trimmed) else it })
}

fun NleProject.toggleTrackMuted(trackId: String): NleProject {
    if (track(trackId) == null) return this
    return copy(tracks = tracks.map { if (it.id == trackId) it.copy(muted = !it.muted) else it })
}

fun NleProject.toggleTrackHidden(trackId: String): NleProject {
    if (track(trackId) == null) return this
    return copy(tracks = tracks.map { if (it.id == trackId) it.copy(hidden = !it.hidden) else it })
}

private fun NleProject.canPlaceOnTrack(clip: NleClip, track: NleTrack): Boolean {
    val source = source(clip.sourceId) ?: return false
    return when (track.type) {
        NleTrackType.VIDEO -> clip.videoEnabled && source.hasVideo
        NleTrackType.AUDIO -> clip.audioEnabled && source.hasAudio
        NleTrackType.CANVAS -> false
    }
}

private fun NleProject.linkedClips(clip: NleClip): List<NleClip> {
    val linkGroupId = clip.linkGroupId ?: return listOf(clip)
    return clips.filter { it.linkGroupId == linkGroupId }
}

private fun List<NleClip>.sharesSourceEdit(target: NleClip): Boolean = all { clip ->
    clip.sourceId == target.sourceId && clip.sourceStartMs == target.sourceStartMs &&
        clip.sourceEndMs == target.sourceEndMs && clip.speed == target.speed
}

private fun List<NleClip>.hasInternalOverlap(): Boolean {
    for (firstIndex in indices) {
        val first = this[firstIndex]
        for (secondIndex in firstIndex + 1 until size) {
            val second = this[secondIndex]
            if (first.trackId == second.trackId &&
                first.timelineStartMs < second.timelineEndMs &&
                second.timelineStartMs < first.timelineEndMs
            ) {
                return true
            }
        }
    }
    return false
}

private fun shiftTime(timeMs: Long, deltaMs: Long): Long? {
    if (deltaMs > 0L && timeMs > Long.MAX_VALUE - deltaMs) return null
    if (deltaMs < 0L && timeMs < Long.MIN_VALUE - deltaMs) return null
    return timeMs + deltaMs
}

private fun NleProject.hasOverlap(
    trackId: String,
    startMs: Long,
    endMs: Long,
    excludingClipIds: Set<String> = emptySet(),
): Boolean = clips.any { clip ->
    clip.id !in excludingClipIds && clip.trackId == trackId &&
        startMs < clip.timelineEndMs && clip.timelineStartMs < endMs
}

private fun NleProject.trackEndMs(trackId: String): Long =
    clips.filter { it.trackId == trackId }.maxOfOrNull(NleClip::timelineEndMs) ?: 0L

internal fun NleProject.allIds(): Set<String> = buildSet {
    addAll(sources.map(NleMediaSource::id))
    addAll(tracks.map(NleTrack::id))
    addAll(clips.map(NleClip::id))
    addAll(canvasItems.map(MediaCanvasItem::id))
    addAll(clips.mapNotNull(NleClip::linkGroupId))
}

internal fun NleProject.nextId(prefix: String): String = freshId(prefix, allIds())

private fun freshId(prefix: String, usedIds: Set<String>): String {
    if (prefix !in usedIds) return prefix
    var suffix = 2
    while ("$prefix-$suffix" in usedIds) suffix++
    return "$prefix-$suffix"
}

/**
 * Integer source durations that round to the requested output duration at [speed]. The upper
 * bound is exclusive before conversion because Kotlin rounds exact positive halves upward.
 */
private fun sourceDurationRange(outputDurationMs: Long, speed: Float): LongRange? {
    if (outputDurationMs <= 0L) return null
    val first = ceil((outputDurationMs - 0.5) * speed).toLong().coerceAtLeast(1L)
    val afterLast = ceil((outputDurationMs + 0.5) * speed).toLong()
    val last = (afterLast - 1L).coerceAtLeast(first)
    if (last < first) return null
    return first..last
}

private fun matchingSourcePosition(
    preferred: Long,
    range: LongRange,
    speed: Float,
    outputDurationMs: Long,
    sourceStartMs: Long = 0L,
    sourceEndMs: Long? = null,
): Long? {
    val clamped = preferred.coerceIn(range.first, range.last)
    val candidates = buildList {
        add(clamped)
        if (clamped > range.first) add(clamped - 1L)
        if (clamped < range.last) add(clamped + 1L)
        add(range.first)
        add(range.last)
    }
    return candidates.distinct().firstOrNull { candidate ->
        val duration = if (sourceEndMs != null) {
            sourceEndMs - candidate
        } else {
            candidate - sourceStartMs
        }
        duration > 0L && (duration.toDouble() / speed).roundToLong() == outputDurationMs
    }
}

private fun splitSourcePosition(clip: NleClip, timelinePositionMs: Long): Long? {
    val firstOutputDurationMs = timelinePositionMs - clip.timelineStartMs
    val secondOutputDurationMs = clip.timelineEndMs - timelinePositionMs
    if (firstOutputDurationMs < NLE_MIN_CLIP_DURATION_MS ||
        secondOutputDurationMs < NLE_MIN_CLIP_DURATION_MS
    ) {
        return null
    }
    val firstRange = sourceDurationRange(firstOutputDurationMs, clip.speed) ?: return null
    val secondRange = sourceDurationRange(secondOutputDurationMs, clip.speed) ?: return null
    if (clip.sourceStartMs > Long.MAX_VALUE - firstRange.first ||
        clip.sourceEndMs > Long.MAX_VALUE - secondRange.last
    ) {
        return null
    }
    val firstPosition = maxOf(clip.sourceStartMs + firstRange.first, clip.sourceEndMs - secondRange.last)
    val lastPosition = minOf(clip.sourceStartMs + firstRange.last, clip.sourceEndMs - secondRange.first)
    if (firstPosition > lastPosition) return null
    val preferred = clip.sourceStartMs + (firstOutputDurationMs.toDouble() * clip.speed).roundToLong()
    val clamped = preferred.coerceIn(firstPosition, lastPosition)
    val candidates = listOf(clamped, firstPosition, lastPosition)
    return candidates.distinct().firstOrNull { position ->
        val firstDuration = position - clip.sourceStartMs
        val secondDuration = clip.sourceEndMs - position
        firstDuration > 0L && secondDuration > 0L &&
            (firstDuration.toDouble() / clip.speed).roundToLong() == firstOutputDurationMs &&
            (secondDuration.toDouble() / clip.speed).roundToLong() == secondOutputDurationMs
    }
}
