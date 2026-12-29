package dev.volumen.android.ui.library

import kotlin.math.abs

/** Which edge of a dragged clip or canvas item a drag is moving. */
internal enum class NleClipDragMode { MOVE, TRIM_START, TRIM_END }

/** The edge that produced a snap. */
internal enum class NleSnapEdge { START, END }

/**
 * One sticky snap target. [targetMs] is always a timeline position of the snapped edge, so the
 * guide line can be drawn at the exact edge the clip is aligned to.
 */
internal data class NleSnapResolution(
    val edge: NleSnapEdge,
    val targetMs: Long,
)

/** Distance the pointer must leave a snapped edge before the snap releases again. */
internal const val NLE_SNAP_RELEASE_FACTOR = 1.3f

/**
 * Snap targets for a clip drag: timeline start, the playhead and other clips' edges. The moving
 * clips are excluded so a drag never snaps back to its own original position or to a linked clip
 * that moves with it. Canvas item edges are intentionally not targets here.
 */
internal fun nleClipSnapCandidates(
    clips: List<NleClip>,
    excludedClipIds: Set<String>,
    playheadMs: Long,
): List<Long> = buildList {
    // Timeline start is always a legal snap target, even when no clip currently starts at 0.
    add(0L)
    add(playheadMs)
    clips.forEach { clip ->
        if (clip.id !in excludedClipIds) {
            add(clip.timelineStartMs)
            add(clip.timelineEndMs)
        }
    }
}.distinct().sorted()

/**
 * Snap targets for the playhead handle: timeline start 0 and every media clip endpoint. Canvas
 * items are not playhead targets; only clip boundaries define edit points.
 */
internal fun nlePlayheadSnapCandidates(clips: List<NleClip>): List<Long> = buildList {
    add(0L)
    clips.forEach { clip ->
        add(clip.timelineStartMs)
        add(clip.timelineEndMs)
    }
}.distinct().sorted()

/**
 * Resolves a snap target for a playhead drag. The playhead is a single point, so the resolution
 * always uses [NleSnapEdge.START] while sharing the same sticky hysteresis as a clip edge snap.
 */
internal fun resolveNlePlayheadSnap(
    rawPlayheadMs: Long,
    candidates: List<Long>,
    thresholdMs: Float,
    allowedRange: LongRange,
    previous: NleSnapResolution? = null,
): NleSnapResolution? = resolveNleEdgeSnap(
    edge = NleSnapEdge.START,
    rawEdgeMs = rawPlayheadMs,
    candidates = candidates,
    thresholdMs = thresholdMs,
    allowedEdgeRange = allowedRange,
    previous = previous,
)

internal fun nleSnappedPlayheadMs(
    rawPlayheadMs: Long,
    resolution: NleSnapResolution?,
): Long = resolution?.targetMs ?: rawPlayheadMs

/**
 * Snap targets for a canvas item drag: other canvas item edges, every clip edge and the playhead.
 * The dragged item is excluded so it cannot snap to its own original edges.
 */
internal fun nleCanvasSnapCandidates(
    canvasItems: List<MediaCanvasItem>,
    excludedItemId: String?,
    clips: List<NleClip>,
    playheadMs: Long,
): List<Long> = buildList {
    add(playheadMs)
    clips.forEach { clip ->
        add(clip.timelineStartMs)
        add(clip.timelineEndMs)
    }
    canvasItems.forEach { item ->
        if (item.id != excludedItemId) {
            add(item.startMs)
            add(item.endMs)
        }
    }
}.distinct().sorted()

internal fun nleClipMoveAllowedStartRange(contentDurationMs: Long): LongRange =
    0L..contentDurationMs.coerceAtLeast(0L)

internal fun nleCanvasMoveAllowedStartRange(contentDurationMs: Long, durationMs: Long): LongRange =
    0L..(contentDurationMs - durationMs).coerceAtLeast(0L)

internal fun nleClipTrimStartAllowedRange(clip: NleClip): LongRange =
    0L..(clip.timelineEndMs - NLE_MIN_CLIP_DURATION_MS).coerceAtLeast(0L)

internal fun nleClipMaximumEndMs(
    clip: NleClip,
    sourceDurationMs: Long?,
    contentDurationMs: Long,
): Long {
    if (sourceDurationMs == null) return contentDurationMs
    val availableSourceMs = (sourceDurationMs - clip.sourceStartMs).coerceAtLeast(0L)
    val maximumOutputMs = (availableSourceMs.toDouble() / clip.speed).toLong()
    return minOf(contentDurationMs, clip.timelineStartMs + maximumOutputMs)
}

internal fun nleClipTrimEndAllowedRange(
    clip: NleClip,
    sourceDurationMs: Long?,
    contentDurationMs: Long,
): LongRange {
    val minimumEndMs = clip.timelineStartMs + NLE_MIN_CLIP_DURATION_MS
    val maximumEndMs = nleClipMaximumEndMs(clip, sourceDurationMs, contentDurationMs)
    return minimumEndMs..maxOf(minimumEndMs, maximumEndMs)
}

private fun nleCanvasMinimumDurationMs(item: MediaCanvasItem): Long {
    val durationMs = (item.endMs - item.startMs).coerceAtLeast(1L)
    return NLE_MIN_CLIP_DURATION_MS.coerceAtMost(durationMs).coerceAtLeast(1L)
}

internal fun nleCanvasTrimStartAllowedRange(item: MediaCanvasItem): LongRange =
    0L..(item.endMs - nleCanvasMinimumDurationMs(item)).coerceAtLeast(0L)

internal fun nleCanvasTrimEndAllowedRange(
    item: MediaCanvasItem,
    contentDurationMs: Long,
): LongRange {
    val minimumEndMs = item.startMs + nleCanvasMinimumDurationMs(item)
    return minimumEndMs..maxOf(minimumEndMs, contentDurationMs)
}

/**
 * Resolves the snap target for a clip drag. When [previous] is still valid and the raw edge has
 * not moved beyond the release distance it is kept, which prevents pointer jitter from flipping
 * between close candidates. Otherwise the nearest valid edge/candidate within [thresholdMs] wins.
 */
internal fun resolveNleClipDragSnap(
    clip: NleClip,
    mode: NleClipDragMode,
    deltaMs: Long,
    sourceDurationMs: Long?,
    contentDurationMs: Long,
    candidates: List<Long>,
    thresholdMs: Float,
    previous: NleSnapResolution? = null,
): NleSnapResolution? {
    if (candidates.isEmpty() || thresholdMs <= 0f || !thresholdMs.isFinite()) return null
    return when (mode) {
        NleClipDragMode.MOVE -> {
            val durationMs = clip.outputDurationMs.coerceAtLeast(1L)
            val rawStartMs = clip.timelineStartMs + deltaMs
            resolveNleMoveSnap(
                rawStartMs = rawStartMs,
                rawEndMs = rawStartMs + durationMs,
                durationMs = durationMs,
                candidates = candidates,
                thresholdMs = thresholdMs,
                allowedStartRange = nleClipMoveAllowedStartRange(contentDurationMs),
                previous = previous,
                preferredEdge = preferredSnapEdge(deltaMs),
            )
        }
        NleClipDragMode.TRIM_START -> resolveNleEdgeSnap(
            edge = NleSnapEdge.START,
            rawEdgeMs = clip.timelineStartMs + deltaMs,
            candidates = candidates,
            thresholdMs = thresholdMs,
            allowedEdgeRange = nleClipTrimStartAllowedRange(clip),
            previous = previous,
        )
        NleClipDragMode.TRIM_END -> resolveNleEdgeSnap(
            edge = NleSnapEdge.END,
            rawEdgeMs = clip.timelineEndMs + deltaMs,
            candidates = candidates,
            thresholdMs = thresholdMs,
            allowedEdgeRange = nleClipTrimEndAllowedRange(clip, sourceDurationMs, contentDurationMs),
            previous = previous,
        )
    }
}

/** Snap resolution for a canvas item drag using the same edge rules as clip drags. */
internal fun resolveNleCanvasDragSnap(
    item: MediaCanvasItem,
    mode: NleClipDragMode,
    deltaMs: Long,
    contentDurationMs: Long,
    candidates: List<Long>,
    thresholdMs: Float,
    previous: NleSnapResolution? = null,
): NleSnapResolution? {
    if (candidates.isEmpty() || thresholdMs <= 0f || !thresholdMs.isFinite()) return null
    val durationMs = (item.endMs - item.startMs).coerceAtLeast(1L)
    return when (mode) {
        NleClipDragMode.MOVE -> {
            val rawStartMs = item.startMs + deltaMs
            resolveNleMoveSnap(
                rawStartMs = rawStartMs,
                rawEndMs = rawStartMs + durationMs,
                durationMs = durationMs,
                candidates = candidates,
                thresholdMs = thresholdMs,
                allowedStartRange = nleCanvasMoveAllowedStartRange(contentDurationMs, durationMs),
                previous = previous,
                preferredEdge = preferredSnapEdge(deltaMs),
            )
        }
        NleClipDragMode.TRIM_START -> resolveNleEdgeSnap(
            edge = NleSnapEdge.START,
            rawEdgeMs = item.startMs + deltaMs,
            candidates = candidates,
            thresholdMs = thresholdMs,
            allowedEdgeRange = nleCanvasTrimStartAllowedRange(item),
            previous = previous,
        )
        NleClipDragMode.TRIM_END -> resolveNleEdgeSnap(
            edge = NleSnapEdge.END,
            rawEdgeMs = item.endMs + deltaMs,
            candidates = candidates,
            thresholdMs = thresholdMs,
            allowedEdgeRange = nleCanvasTrimEndAllowedRange(item, contentDurationMs),
            previous = previous,
        )
    }
}

/**
 * A move can snap either its start or its end edge. Ties prefer the leading edge in the drag
 * direction, then the earlier timeline position, so butt-joining two clips is deterministic.
 */
internal fun resolveNleMoveSnap(
    rawStartMs: Long,
    rawEndMs: Long,
    durationMs: Long,
    candidates: List<Long>,
    thresholdMs: Float,
    allowedStartRange: LongRange,
    previous: NleSnapResolution? = null,
    preferredEdge: NleSnapEdge = NleSnapEdge.START,
): NleSnapResolution? {
    if (candidates.isEmpty() || thresholdMs <= 0f || !thresholdMs.isFinite()) return null
    if (allowedStartRange.isEmpty()) return null
    val releaseThresholdMs = (thresholdMs * NLE_SNAP_RELEASE_FACTOR).toDouble()
    val previousResolution = previous
    if (previousResolution != null) {
        val rawEdgeMs = when (previousResolution.edge) {
            NleSnapEdge.START -> rawStartMs
            NleSnapEdge.END -> rawEndMs
        }
        val lockedStartMs = when (previousResolution.edge) {
            NleSnapEdge.START -> previousResolution.targetMs
            NleSnapEdge.END -> previousResolution.targetMs - durationMs
        }
        if (previousResolution.targetMs in candidates &&
            lockedStartMs in allowedStartRange &&
            abs(rawEdgeMs - previousResolution.targetMs).toDouble() <= releaseThresholdMs
        ) {
            return previousResolution
        }
    }

    val threshold = thresholdMs.toDouble()
    var bestResolution: NleSnapResolution? = null
    var bestDistance = Double.MAX_VALUE
    var bestPreferred = false
    fun consider(edge: NleSnapEdge, targetMs: Long, distance: Double) {
        if (distance > threshold) return
        val preferred = edge == preferredEdge
        val current = bestResolution
        val better = when {
            current == null -> true
            distance < bestDistance -> true
            distance > bestDistance -> false
            preferred && !bestPreferred -> true
            preferred != bestPreferred -> false
            targetMs < current.targetMs -> true
            targetMs > current.targetMs -> false
            else -> edge.ordinal < current.edge.ordinal
        }
        if (better) {
            bestResolution = NleSnapResolution(edge, targetMs)
            bestDistance = distance
            bestPreferred = preferred
        }
    }
    candidates.forEach { candidate ->
        if (candidate in allowedStartRange) {
            consider(
                edge = NleSnapEdge.START,
                targetMs = candidate,
                distance = abs(candidate - rawStartMs).toDouble(),
            )
        }
        val endAlignedStartMs = candidate - durationMs
        if (endAlignedStartMs in allowedStartRange) {
            consider(
                edge = NleSnapEdge.END,
                targetMs = candidate,
                distance = abs(candidate - rawEndMs).toDouble(),
            )
        }
    }
    return bestResolution
}

/** Resolves a snap for a drag that moves a single edge (trim start or trim end). */
internal fun resolveNleEdgeSnap(
    edge: NleSnapEdge,
    rawEdgeMs: Long,
    candidates: List<Long>,
    thresholdMs: Float,
    allowedEdgeRange: LongRange,
    previous: NleSnapResolution? = null,
): NleSnapResolution? {
    if (candidates.isEmpty() || thresholdMs <= 0f || !thresholdMs.isFinite()) return null
    if (allowedEdgeRange.isEmpty()) return null
    val releaseThresholdMs = (thresholdMs * NLE_SNAP_RELEASE_FACTOR).toDouble()
    val previousResolution = previous
    if (previousResolution != null &&
        previousResolution.edge == edge &&
        previousResolution.targetMs in candidates &&
        previousResolution.targetMs in allowedEdgeRange &&
        abs(rawEdgeMs - previousResolution.targetMs).toDouble() <= releaseThresholdMs
    ) {
        return previousResolution
    }

    val threshold = thresholdMs.toDouble()
    var bestTargetMs: Long? = null
    var bestDistance = Double.MAX_VALUE
    candidates.forEach { candidate ->
        if (candidate !in allowedEdgeRange) return@forEach
        val distance = abs(candidate - rawEdgeMs).toDouble()
        if (distance > threshold) return@forEach
        val current = bestTargetMs
        if (current == null || distance < bestDistance ||
            (distance == bestDistance && candidate < current)
        ) {
            bestTargetMs = candidate
            bestDistance = distance
        }
    }
    return bestTargetMs?.let { NleSnapResolution(edge, it) }
}

internal fun nleSnappedMoveStartMs(
    rawStartMs: Long,
    durationMs: Long,
    resolution: NleSnapResolution?,
): Long = when {
    resolution == null -> rawStartMs
    resolution.edge == NleSnapEdge.START -> resolution.targetMs
    else -> resolution.targetMs - durationMs
}

internal fun nleSnappedEdgeMs(rawEdgeMs: Long, resolution: NleSnapResolution?): Long =
    resolution?.targetMs ?: rawEdgeMs

private fun preferredSnapEdge(deltaMs: Long): NleSnapEdge =
    if (deltaMs > 0L) NleSnapEdge.END else NleSnapEdge.START
