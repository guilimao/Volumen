package dev.volumen.android.ui.library

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

/** How a duration adjustment reaches the requested target range. */
enum class NleDurationAdjustMode {
    /** Trim the source/timeline range; duration changes while speed stays the same. */
    TRIM,

    /** Keep the source range; move the timeline start and change speed to fill the target. */
    SPEED,
}

/**
 * Result of planning a duration adjustment. A plan is pure: it never mutates the project and the
 * panel uses the same computation to preview the outcome and decide whether Apply is allowed.
 */
internal data class NleDurationAdjustPlan(
    val valid: Boolean,
    val changed: Boolean,
    val error: String?,
    val resultDurationMs: Long,
    val resultSpeed: Float,
    val resultProject: NleProject?,
)

/** Same-track alignment anchors offered by the duration panel. */
internal data class NleDurationAlignTargets(
    val playheadMs: Long,
    val timelineStartMs: Long = 0L,
    val previousClipEndMs: Long? = null,
    val nextClipStartMs: Long? = null,
)

/** Outcome of applying a duration adjustment through the ViewModel. */
internal sealed interface NleDurationAdjustResult {
    data class Updated(val project: NleProject) : NleDurationAdjustResult
    data object Unchanged : NleDurationAdjustResult
    data class Rejected(val message: String) : NleDurationAdjustResult
}

/**
 * Plans changing the selected clip to [startMs]..[endMs] using [mode].
 *
 * For GIF projects the fields are source-media times (GIF clips are compacted head-to-tail, so a
 * timeline range has no independent meaning) and only [NleDurationAdjustMode.TRIM] is supported.
 * For regular projects the fields are timeline times:
 *
 * - TRIM keeps the clip speed and trims the source range to match the new timeline range. Both
 *   edges map linearly from the old timeline to the old source range, so moving the start changes
 *   the source start and moving the end changes the source end; linked video/audio groups stay in
 *   sync because every member shares the same source edit.
 * - SPEED keeps the source range, moves the timeline start and sets
 *   `speed = sourceDuration / (endMs - startMs)` so the clip fills the target range.
 *
 * The plan validates the minimum clip duration, source bounds, linked-group source sharing, the
 * 0.25×–4× speed range and overlaps with other clips on the same track.
 */
internal fun nlePlanDurationAdjust(
    project: NleProject,
    clipId: String,
    startMs: Long,
    endMs: Long,
    mode: NleDurationAdjustMode,
    isGif: Boolean,
): NleDurationAdjustPlan {
    val clip = project.clip(clipId)
        ?: return invalidPlan(mode, startMs, endMs, "请选择一个片段")
    val source = project.source(clip.sourceId)
        ?: return invalidPlan(mode, startMs, endMs, "源媒体不存在")
    val group = project.linkedGroupFor(clip)
    val groupIds = group.mapTo(mutableSetOf(), NleClip::id)

    if (isGif) {
        return planGifDurationAdjust(project, clip, source, startMs, endMs, mode)
    }

    val targetDurationMs = endMs - startMs
    if (startMs < 0L) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "起点不能早于时间轴起点（0 秒）",
            resultDurationMs = targetDurationMs.coerceAtLeast(1L),
            resultSpeed = clip.speed,
        )
    }
    if (targetDurationMs < NLE_MIN_CLIP_DURATION_MS) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "片段时长至少需要 ${NLE_MIN_CLIP_DURATION_MS} ms",
            resultDurationMs = targetDurationMs.coerceAtLeast(1L),
            resultSpeed = clip.speed,
        )
    }
    if (!group.sharesSourceEdit(clip)) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "链接片段未共享源区间，请先取消链接或单独调整",
            resultDurationMs = targetDurationMs,
            resultSpeed = clip.speed,
        )
    }

    return when (mode) {
        NleDurationAdjustMode.TRIM -> planTrim(
            project = project,
            clip = clip,
            source = source,
            group = group,
            groupIds = groupIds,
            startMs = startMs,
            endMs = endMs,
        )
        NleDurationAdjustMode.SPEED -> planSpeed(
            project = project,
            clip = clip,
            group = group,
            groupIds = groupIds,
            startMs = startMs,
            endMs = endMs,
        )
    }
}

/** Applies [nlePlanDurationAdjust] as a ready-to-commit result for the ViewModel. */
internal fun nleApplyDurationAdjust(
    project: NleProject,
    clipId: String,
    startMs: Long,
    endMs: Long,
    mode: NleDurationAdjustMode,
    isGif: Boolean,
): NleDurationAdjustResult {
    val plan = nlePlanDurationAdjust(project, clipId, startMs, endMs, mode, isGif)
    return when {
        !plan.valid -> NleDurationAdjustResult.Rejected(plan.error ?: "无法调整时长")
        !plan.changed || plan.resultProject == null -> NleDurationAdjustResult.Unchanged
        else -> NleDurationAdjustResult.Updated(plan.resultProject)
    }
}

/** Finds the same-track clips that can anchor the start/end fields for [clipId]. */
internal fun nleDurationAlignTargets(
    project: NleProject,
    clipId: String,
    playheadMs: Long,
): NleDurationAlignTargets {
    val clip = project.clip(clipId)
        ?: return NleDurationAlignTargets(playheadMs = playheadMs.coerceAtLeast(0L))
    val groupIds = project.linkedGroupFor(clip).mapTo(mutableSetOf(), NleClip::id)
    val sameTrack = project.clips.filter { it.trackId == clip.trackId && it.id !in groupIds }
    return NleDurationAlignTargets(
        playheadMs = playheadMs.coerceAtLeast(0L),
        timelineStartMs = 0L,
        previousClipEndMs = sameTrack
            .filter { it.timelineEndMs <= clip.timelineStartMs }
            .maxOfOrNull(NleClip::timelineEndMs),
        nextClipStartMs = sameTrack
            .filter { it.timelineStartMs >= clip.timelineEndMs }
            .minOfOrNull(NleClip::timelineStartMs),
    )
}

private fun planGifDurationAdjust(
    project: NleProject,
    clip: NleClip,
    source: NleMediaSource,
    startMs: Long,
    endMs: Long,
    mode: NleDurationAdjustMode,
): NleDurationAdjustPlan {
    if (mode == NleDurationAdjustMode.SPEED) {
        val targetDurationMs = ((endMs - startMs).toDouble() / clip.speed)
            .roundToLong()
            .coerceAtLeast(1L)
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "GIF 仅支持裁切模式（按源区间裁剪，自动首尾相接）",
            resultDurationMs = targetDurationMs,
            resultSpeed = clip.speed,
        )
    }
    val resultDurationMs = ((endMs - startMs).toDouble() / clip.speed)
        .roundToLong()
        .coerceAtLeast(1L)
    if (startMs < 0L || endMs > source.durationMs || endMs <= startMs) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "源区间需位于 0 – ${source.durationMs} ms 内",
            resultDurationMs = resultDurationMs,
            resultSpeed = clip.speed,
        )
    }
    if (resultDurationMs < NLE_MIN_CLIP_DURATION_MS) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "片段时长至少需要 ${NLE_MIN_CLIP_DURATION_MS} ms",
            resultDurationMs = resultDurationMs,
            resultSpeed = clip.speed,
        )
    }
    if (startMs == clip.sourceStartMs && endMs == clip.sourceEndMs) {
        return NleDurationAdjustPlan(
            valid = true,
            changed = false,
            error = null,
            resultDurationMs = clip.outputDurationMs,
            resultSpeed = clip.speed,
            resultProject = null,
        )
    }
    val updated = project.setGifClipSourceRange(clip.id, startMs, endMs)
    if (updated == project) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "无法调整源区间：请检查源时长和最小片段限制",
            resultDurationMs = resultDurationMs,
            resultSpeed = clip.speed,
        )
    }
    val adjusted = updated.clip(clip.id)
    return NleDurationAdjustPlan(
        valid = true,
        changed = true,
        error = null,
        resultDurationMs = adjusted?.outputDurationMs ?: resultDurationMs,
        resultSpeed = adjusted?.speed ?: clip.speed,
        resultProject = updated,
    )
}

private fun planTrim(
    project: NleProject,
    clip: NleClip,
    source: NleMediaSource,
    group: List<NleClip>,
    groupIds: Set<String>,
    startMs: Long,
    endMs: Long,
): NleDurationAdjustPlan {
    val mode = NleDurationAdjustMode.TRIM
    val targetDurationMs = endMs - startMs
    val deltaStart = startMs - clip.timelineStartMs
    val deltaEnd = endMs - clip.timelineEndMs

    // Overlap is checked against the target range before calling the trim helpers so the panel can
    // explain why a range is rejected. Linked members shift by the same start/end deltas.
    val memberStarts = group.associateWith { it.timelineStartMs + deltaStart }
    if (memberStarts.values.any { it < 0L }) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "起点不能早于时间轴起点（0 秒）",
            resultDurationMs = targetDurationMs,
            resultSpeed = clip.speed,
        )
    }
    val overlaps = group.any { member ->
        val memberStartMs = memberStarts.getValue(member)
        val memberEndMs = member.timelineEndMs + deltaEnd
        project.overlapsOtherClips(member.trackId, memberStartMs, memberEndMs, groupIds)
    }
    if (overlaps) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "目标区间与同轨其他片段重叠",
            resultDurationMs = targetDurationMs,
            resultSpeed = clip.speed,
        )
    }
    if (deltaStart == 0L && deltaEnd == 0L) {
        return NleDurationAdjustPlan(
            valid = true,
            changed = false,
            error = null,
            resultDurationMs = clip.outputDurationMs,
            resultSpeed = clip.speed,
            resultProject = null,
        )
    }
    val speed = clip.speed
    // Each edge maps linearly from the old timeline to the old source range. Rounding the two
    // edges independently can land 1–2 ms outside the source lengths that round back to the
    // requested output duration, so pick the closest valid length and split the tiny difference
    // between both edges (at most about 1 ms of timeline time).
    val preferredSourceStart = clip.sourceStartMs + (deltaStart.toDouble() * speed).roundToLong()
    val preferredSourceEnd = clip.sourceEndMs + (deltaEnd.toDouble() * speed).roundToLong()
    if (preferredSourceStart < 0L) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "起点超出源媒体开头（源起点不足）",
            resultDurationMs = targetDurationMs,
            resultSpeed = speed,
        )
    }
    if (preferredSourceEnd > source.durationMs) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "终点超出源媒体范围（剩余源时长不足）",
            resultDurationMs = targetDurationMs,
            resultSpeed = speed,
        )
    }
    val lengthRange = sourceDurationRangeFor(targetDurationMs, speed)
        ?: return invalidPlan(
            mode,
            startMs,
            endMs,
            "无法调整到目标区间：请检查源时长和同轨片段",
            resultDurationMs = targetDurationMs,
            resultSpeed = speed,
        )
    val preferredLength = preferredSourceEnd - preferredSourceStart
    val newSourceLength = lengthRange.minByOrNull { abs(it - preferredLength) }
        ?: return invalidPlan(
            mode,
            startMs,
            endMs,
            "无法调整到目标区间：请检查源时长和同轨片段",
            resultDurationMs = targetDurationMs,
            resultSpeed = speed,
        )
    val maxSourceStart = source.durationMs - newSourceLength
    if (maxSourceStart < 0L) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "终点超出源媒体范围（剩余源时长不足）",
            resultDurationMs = targetDurationMs,
            resultSpeed = speed,
        )
    }
    val edgeShift = ((preferredLength - newSourceLength) / 2.0).roundToLong()
    val newSourceStart = (preferredSourceStart + edgeShift).coerceIn(0L, maxSourceStart)
    val newSourceEnd = newSourceStart + newSourceLength
    val newDurationMs = ((newSourceEnd - newSourceStart).toDouble() / speed)
        .roundToLong()
        .coerceAtLeast(1L)
    if (newDurationMs != targetDurationMs) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "无法调整到目标区间：请检查源时长和同轨片段",
            resultDurationMs = newDurationMs,
            resultSpeed = speed,
        )
    }
    val updated = project.copy(
        clips = project.clips.map { member ->
            if (member.id in groupIds) {
                member.copy(
                    timelineStartMs = member.timelineStartMs + deltaStart,
                    sourceStartMs = newSourceStart,
                    sourceEndMs = newSourceEnd,
                    keyframes = member
                        .shiftedKeyframesForStartTrim(deltaStart, newDurationMs)
                        .filter { it.timeMs <= newDurationMs },
                )
            } else {
                member
            }
        },
    )
    if (updated == project) {
        return NleDurationAdjustPlan(
            valid = true,
            changed = false,
            error = null,
            resultDurationMs = clip.outputDurationMs,
            resultSpeed = clip.speed,
            resultProject = null,
        )
    }
    val adjusted = updated.clip(clip.id)
    return NleDurationAdjustPlan(
        valid = true,
        changed = true,
        error = null,
        resultDurationMs = adjusted?.outputDurationMs ?: targetDurationMs,
        resultSpeed = adjusted?.speed ?: clip.speed,
        resultProject = updated,
    )
}

private fun planSpeed(
    project: NleProject,
    clip: NleClip,
    group: List<NleClip>,
    groupIds: Set<String>,
    startMs: Long,
    endMs: Long,
): NleDurationAdjustPlan {
    val mode = NleDurationAdjustMode.SPEED
    val targetDurationMs = endMs - startMs
    val sourceDurationMs = clip.sourceEndMs - clip.sourceStartMs
    val newSpeed = (sourceDurationMs.toDouble() / targetDurationMs.toDouble()).toFloat()
    if (!newSpeed.isFinite() || newSpeed !in NLE_MIN_CLIP_SPEED..NLE_MAX_CLIP_SPEED) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            String.format(
                Locale.US,
                "目标时长对应速度 %.2f×，超出 0.25× – 4× 范围",
                newSpeed,
            ),
            resultDurationMs = targetDurationMs,
            resultSpeed = newSpeed.coerceIn(NLE_MIN_CLIP_SPEED, NLE_MAX_CLIP_SPEED),
        )
    }
    if (startMs == clip.timelineStartMs && endMs == clip.timelineEndMs) {
        return NleDurationAdjustPlan(
            valid = true,
            changed = false,
            error = null,
            resultDurationMs = clip.outputDurationMs,
            resultSpeed = clip.speed,
            resultProject = null,
        )
    }
    val deltaStart = startMs - clip.timelineStartMs
    val newDurationMs = (sourceDurationMs.toDouble() / newSpeed)
        .roundToLong()
        .coerceAtLeast(1L)
    val memberStarts = group.associateWith { it.timelineStartMs + deltaStart }
    if (memberStarts.values.any { it < 0L }) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "起点不能早于时间轴起点（0 秒）",
            resultDurationMs = newDurationMs,
            resultSpeed = newSpeed,
        )
    }
    val updates = group.associate { member ->
        val memberStartMs = memberStarts.getValue(member)
        member.id to member.copy(
            timelineStartMs = memberStartMs,
            speed = newSpeed,
            keyframes = member.scaledKeyframes(member.outputDurationMs, newDurationMs),
        )
    }
    val overlaps = group.any { member ->
        val candidate = updates.getValue(member.id)
        project.overlapsOtherClips(
            trackId = member.trackId,
            startMs = candidate.timelineStartMs,
            endMs = candidate.timelineEndMs,
            excludingIds = groupIds,
        )
    }
    if (overlaps) {
        return invalidPlan(
            mode,
            startMs,
            endMs,
            "变速后会与同轨片段重叠，请先移动片段",
            resultDurationMs = newDurationMs,
            resultSpeed = newSpeed,
        )
    }
    val updated = project.copy(
        clips = project.clips.map { updates[it.id] ?: it },
    )
    if (updated == project) {
        return NleDurationAdjustPlan(
            valid = true,
            changed = false,
            error = null,
            resultDurationMs = clip.outputDurationMs,
            resultSpeed = clip.speed,
            resultProject = null,
        )
    }
    return NleDurationAdjustPlan(
        valid = true,
        changed = true,
        error = null,
        resultDurationMs = newDurationMs,
        resultSpeed = newSpeed,
        resultProject = updated,
    )
}

/**
 * Integer source durations that round to [outputDurationMs] at [speed]. Mirrors the private helper
 * in NleTimeline.kt so a trimmed range always lands on the exact requested output duration.
 */
private fun sourceDurationRangeFor(outputDurationMs: Long, speed: Float): LongRange? {
    if (outputDurationMs <= 0L || !speed.isFinite() || speed <= 0f) return null
    val first = ceil((outputDurationMs - 0.5) * speed).toLong().coerceAtLeast(1L)
    val afterLast = ceil((outputDurationMs + 0.5) * speed).toLong()
    val last = (afterLast - 1L).coerceAtLeast(first)
    if (last < first) return null
    return first..last
}

private fun NleProject.linkedGroupFor(clip: NleClip): List<NleClip> {
    val linkGroupId = clip.linkGroupId ?: return listOf(clip)
    return clips.filter { it.linkGroupId == linkGroupId }.ifEmpty { listOf(clip) }
}

private fun List<NleClip>.sharesSourceEdit(target: NleClip): Boolean = all { clip ->
    clip.sourceId == target.sourceId &&
        clip.sourceStartMs == target.sourceStartMs &&
        clip.sourceEndMs == target.sourceEndMs &&
        clip.speed == target.speed
}

private fun NleProject.overlapsOtherClips(
    trackId: String,
    startMs: Long,
    endMs: Long,
    excludingIds: Set<String>,
): Boolean = clips.any { other ->
    other.id !in excludingIds &&
        other.trackId == trackId &&
        startMs < other.timelineEndMs &&
        other.timelineStartMs < endMs
}

private fun invalidPlan(
    mode: NleDurationAdjustMode,
    startMs: Long,
    endMs: Long,
    message: String,
    resultDurationMs: Long = (endMs - startMs).coerceAtLeast(1L),
    resultSpeed: Float = 1f,
): NleDurationAdjustPlan = NleDurationAdjustPlan(
    valid = false,
    changed = false,
    error = message,
    resultDurationMs = resultDurationMs,
    resultSpeed = resultSpeed,
    resultProject = null,
)
