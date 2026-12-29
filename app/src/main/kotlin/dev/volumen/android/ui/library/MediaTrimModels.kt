package dev.volumen.android.ui.library

import kotlin.math.roundToLong

internal const val MEDIA_TRIM_MIN_SEGMENT_MS = 100L
internal const val MEDIA_TRIM_MIN_SPEED = 0.25f
internal const val MEDIA_TRIM_MAX_SPEED = 4f

/** One source interval in the non-linear edit. All times are source-media milliseconds. */
data class TrimSegment(
    val id: String,
    val sourceStartMs: Long,
    val sourceEndMs: Long,
    val speed: Float = 1f,
) {
    init {
        require(id.isNotBlank()) { "A trim segment needs an id" }
        require(sourceStartMs >= 0L && sourceEndMs > sourceStartMs) {
            "Invalid source range for trim segment $id"
        }
        require(speed.isFinite() && speed in MEDIA_TRIM_MIN_SPEED..MEDIA_TRIM_MAX_SPEED) {
            "Trim speed must be between $MEDIA_TRIM_MIN_SPEED and $MEDIA_TRIM_MAX_SPEED"
        }
    }

    val sourceDurationMs: Long
        get() = sourceEndMs - sourceStartMs

    /** Presentation duration after the per-segment speed change. */
    val outputDurationMs: Long
        get() = (sourceDurationMs.toDouble() / speed).roundToLong().coerceAtLeast(1L)
}

enum class MediaTrimExportKind {
    /** Export exactly one selected segment as original_clip_01. */
    CLIP,

    /** Export the ordered edit as original_edit_01, even when it currently has one segment. */
    EDIT,
}

data class MediaTrimRequest(
    val segments: List<TrimSegment>,
    val exportKind: MediaTrimExportKind = MediaTrimExportKind.EDIT,
    val canvasItems: List<MediaCanvasItem> = emptyList(),
    val project: NleProject? = null,
    val projectName: String? = null,
    val exportOptions: NleExportOptions = NleExportOptions(),
) {
    init {
        require(segments.isNotEmpty()) { "A trim export needs at least one segment" }
        require(segments.map(TrimSegment::id).distinct().size == segments.size) {
            "Trim segment ids must be unique"
        }
        require(exportKind != MediaTrimExportKind.CLIP || segments.size == 1) {
            "A clip export contains exactly one segment"
        }
        require(canvasItems.map(MediaCanvasItem::id).distinct().size == canvasItems.size) {
            "Canvas item ids must be unique"
        }
        require(canvasItems.all { it.endMs <= outputDurationMs }) {
            "Canvas items must fit inside the output timeline"
        }
        if (project != null) {
            require(project.clips.any { clip ->
                clip.videoEnabled &&
                    project.track(clip.trackId)?.type == NleTrackType.VIDEO &&
                    project.track(clip.trackId)?.hidden == false &&
                    project.source(clip.sourceId)?.hasVideo == true
            }) {
                "A multi-track export needs at least one video clip"
            }
            require(project.clips.all { clip ->
                val source = project.source(clip.sourceId)
                source != null && clip.sourceEndMs <= source.durationMs
            }) {
                "Timeline clips must fit inside their source media"
            }
        }
    }

    val outputDurationMs: Long
        get() = project?.durationMs ?: segments.totalOutputDurationMs()
}

data class TrimTimelinePosition(
    val segment: TrimSegment,
    val segmentIndex: Int,
    val timelinePositionMs: Long,
    val sourcePositionMs: Long,
)

fun List<TrimSegment>.totalOutputDurationMs(): Long = sumOf(TrimSegment::outputDurationMs)

fun List<TrimSegment>.outputStartMs(segmentId: String): Long? {
    var startMs = 0L
    for (segment in this) {
        if (segment.id == segmentId) return startMs
        startMs += segment.outputDurationMs
    }
    return null
}

/** Maps a CompositionPlayer timeline position back to the source interval that supplies it. */
fun trimTimelinePositionAt(
    segments: List<TrimSegment>,
    timelinePositionMs: Long,
): TrimTimelinePosition? {
    if (segments.isEmpty()) return null
    val durationMs = segments.totalOutputDurationMs()
    if (durationMs <= 0L) return null
    val positionMs = timelinePositionMs.coerceIn(0L, durationMs - 1L)
    var outputStartMs = 0L
    for ((index, segment) in segments.withIndex()) {
        val outputEndMs = outputStartMs + segment.outputDurationMs
        if (positionMs < outputEndMs) {
            val localOutputMs = positionMs - outputStartMs
            val sourcePositionMs = segment.sourceStartMs +
                (localOutputMs.toDouble() * segment.speed).roundToLong()
            return TrimTimelinePosition(
                segment = segment,
                segmentIndex = index,
                timelinePositionMs = positionMs,
                sourcePositionMs = sourcePositionMs.coerceIn(
                    segment.sourceStartMs,
                    segment.sourceEndMs - 1L,
                ),
            )
        }
        outputStartMs = outputEndMs
    }
    return null
}

/** Returns the reordered list, or the original list when the move is a no-op. */
fun List<TrimSegment>.moved(segmentId: String, targetIndex: Int): List<TrimSegment> {
    val fromIndex = indexOfFirst { it.id == segmentId }
    if (fromIndex < 0) return this
    val toIndex = targetIndex.coerceIn(0, lastIndex)
    if (fromIndex == toIndex) return this
    return toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}

/** True when splitting at [sourcePositionMs] leaves both pieces at least the output minimum. */
fun TrimSegment.canSplitAtSourcePosition(sourcePositionMs: Long): Boolean {
    if (sourcePositionMs <= sourceStartMs || sourcePositionMs >= sourceEndMs) return false
    val first = copy(sourceEndMs = sourcePositionMs)
    val second = copy(sourceStartMs = sourcePositionMs)
    return first.outputDurationMs >= MEDIA_TRIM_MIN_SEGMENT_MS &&
        second.outputDurationMs >= MEDIA_TRIM_MIN_SEGMENT_MS
}

/** Splits only when both resulting pieces satisfy the editor's minimum output duration. */
fun List<TrimSegment>.splitAtSourcePosition(
    segmentId: String,
    sourcePositionMs: Long,
): List<TrimSegment>? {
    val index = indexOfFirst { it.id == segmentId }
    if (index < 0) return null
    val segment = this[index]
    if (!segment.canSplitAtSourcePosition(sourcePositionMs)) return null
    val first = segment.copy(id = "${segment.id}-a", sourceEndMs = sourcePositionMs)
    val second = segment.copy(id = "${segment.id}-b", sourceStartMs = sourcePositionMs)
    return toMutableList().apply {
        removeAt(index)
        add(index, first)
        add(index + 1, second)
    }
}

/** Finds the first source interval not covered by the current edit, in source-time order. */
fun List<TrimSegment>.firstUncoveredTrimRange(durationMs: Long): Pair<Long, Long>? {
    var cursorMs = 0L
    for (segment in sortedBy { it.sourceStartMs }) {
        if (segment.sourceStartMs - cursorMs >= MEDIA_TRIM_MIN_SEGMENT_MS) {
            return cursorMs to segment.sourceStartMs
        }
        cursorMs = maxOf(cursorMs, segment.sourceEndMs)
    }
    if (durationMs - cursorMs >= MEDIA_TRIM_MIN_SEGMENT_MS) {
        return cursorMs to durationMs
    }
    return null
}

/**
 * Builds a collision-resistant file name without querying Android. The repository supplies the
 * current MediaStore display names and passes the chosen name through to both exporters.
 */
internal fun mediaTrimOutputFileName(
    originalName: String,
    extension: String,
    exportKind: MediaTrimExportKind,
    existingNames: Set<String>,
): String {
    val safeExtension = extension.lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
        ?: "mp4"
    val originalBase = originalName.substringBeforeLast('.', originalName)
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
        .trim()
        .takeUtf8Bytes(180)
        .ifBlank { "media" }
    val suffix = if (exportKind == MediaTrimExportKind.CLIP) "clip" else "edit"
    var index = 1
    while (true) {
        val candidate = "${originalBase}_${suffix}_${index.toString().padStart(2, '0')}.$safeExtension"
        if (existingNames.none { it.equals(candidate, ignoreCase = true) }) return candidate
        index++
    }
}

/** Truncates on a Unicode code-point boundary so the file name also fits NAME_MAX in UTF-8. */
private fun String.takeUtf8Bytes(maximumBytes: Int): String {
    if (toByteArray(Charsets.UTF_8).size <= maximumBytes) return this
    var endIndex = 0
    var usedBytes = 0
    while (endIndex < length) {
        val codePoint = codePointAt(endIndex)
        val nextIndex = endIndex + Character.charCount(codePoint)
        val pointBytes = substring(endIndex, nextIndex).toByteArray(Charsets.UTF_8).size
        if (usedBytes + pointBytes > maximumBytes) break
        usedBytes += pointBytes
        endIndex = nextIndex
    }
    return substring(0, endIndex)
}
