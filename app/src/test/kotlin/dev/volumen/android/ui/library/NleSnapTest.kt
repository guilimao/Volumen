package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NleSnapTest {
    @Test
    fun clipCandidatesExcludeMovingClipsAndKeepPlayhead() {
        val a = clip("a", 0L, 4_000L)
        val b = clip("b", 7_000L, 3_000L)
        val c = clip("c", 4_020L, 1_000L)

        val candidates = nleClipSnapCandidates(
            clips = listOf(a, b, c),
            excludedClipIds = setOf("b"),
            playheadMs = 1_500L,
        )

        // b's own 7000/10000 edges and its linked partner are absent; canvas items are never
        // clip-drag candidates.
        assertEquals(listOf(0L, 1_500L, 4_000L, 4_020L, 5_020L), candidates)
    }

    @Test
    fun canvasCandidatesExcludeDraggedItemAndIncludeClipsAndPlayhead() {
        val clip = clip("a", 0L, 4_000L)
        val dragged = canvasItem("m1", 1_000L, 4_000L)
        val other = canvasItem("m2", 2_000L, 5_000L)

        val candidates = nleCanvasSnapCandidates(
            canvasItems = listOf(dragged, other),
            excludedItemId = dragged.id,
            clips = listOf(clip),
            playheadMs = 500L,
        )

        assertEquals(listOf(0L, 500L, 2_000L, 4_000L, 5_000L), candidates)
    }

    @Test
    fun clipDragDoesNotSnapBackToItsOwnEdges() {
        val b = clip("b", 0L, 10_000L)
        val candidates = nleClipSnapCandidates(
            clips = listOf(b),
            excludedClipIds = setOf("b"),
            playheadMs = 9_000L,
        )
        assertEquals(listOf(9_000L), candidates)

        val resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 325L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = candidates,
            thresholdMs = 400f,
        )
        assertNull(resolution)
        assertEquals(325L, nleSnappedMoveStartMs(325L, 10_000L, resolution))

        // Root cause guard: keeping the moving clip's own edges in the candidate list makes the
        // start and end distances tie at the drag offset, so the clip snaps back to 0 until the
        // pointer leaves the threshold.
        val ownEdgeResolution = resolveNleMoveSnap(
            rawStartMs = 325L,
            rawEndMs = 10_325L,
            durationMs = 10_000L,
            candidates = listOf(0L, 9_000L, 10_000L),
            thresholdMs = 400f,
            allowedStartRange = 0L..10_000L,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 0L), ownEdgeResolution)
    }

    @Test
    fun moveSnapButtsStartAgainstPreviousClipEnd() {
        val a = clip("a", 0L, 4_000L)
        val b = clip("b", 7_000L, 3_000L)
        val candidates = nleClipSnapCandidates(
            clips = listOf(a, b),
            excludedClipIds = setOf("b"),
            playheadMs = 12_000L,
        )

        // Raw start 4050 -> 50 ms from a's end (threshold 400 ms).
        val resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = -2_950L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 16_000L,
            candidates = candidates,
            thresholdMs = 400f,
        )

        assertEquals(NleSnapResolution(NleSnapEdge.START, 4_000L), resolution)
        assertEquals(4_000L, nleSnappedMoveStartMs(4_050L, 3_000L, resolution))
    }

    @Test
    fun moveSnapButtsEndAgainstNextClipStart() {
        val a = clip("a", 0L, 4_000L)
        val b = clip("b", 7_000L, 3_000L)
        val c = clip("c", 13_000L, 3_000L)
        val candidates = nleClipSnapCandidates(
            clips = listOf(a, b, c),
            excludedClipIds = setOf("b"),
            playheadMs = 12_000L,
        )

        // Raw end 12950 -> 50 ms from c's start (threshold 400 ms).
        val resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 2_950L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 16_000L,
            candidates = candidates,
            thresholdMs = 400f,
        )

        assertEquals(NleSnapResolution(NleSnapEdge.END, 13_000L), resolution)
        assertEquals(10_000L, nleSnappedMoveStartMs(9_950L, 3_000L, resolution))
    }

    @Test
    fun closeCandidatesKeepTheirLockAcrossPointerJitter() {
        val a = clip("a", 0L, 4_000L)
        val c = clip("c", 4_020L, 1_000L, trackId = "video-2")
        val b = clip("b", 7_000L, 3_000L)
        val candidates = nleClipSnapCandidates(
            clips = listOf(a, b, c),
            excludedClipIds = setOf("b"),
            playheadMs = 12_000L,
        )
        assertEquals(listOf(0L, 4_000L, 4_020L, 5_020L, 12_000L), candidates)

        // First contact at raw start 4180: c's start (160 ms away) is closer than a's end
        // (180 ms away), so the drag locks onto 4020.
        var resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 4_180L - 7_000L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 16_000L,
            candidates = candidates,
            thresholdMs = 400f,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 4_020L), resolution)

        // Pointer jitter around the midpoint between 4000 and 4020 must not flip the snap.
        val rawStarts = listOf(4_150L, 4_030L, 4_010L, 4_005L, 4_020L, 4_035L, 4_015L, 4_005L)
        rawStarts.forEach { rawStartMs ->
            val next = resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.MOVE,
                deltaMs = rawStartMs - 7_000L,
                sourceDurationMs = 10_000L,
                contentDurationMs = 16_000L,
                candidates = candidates,
                thresholdMs = 400f,
                previous = resolution,
            )
            assertEquals(NleSnapResolution(NleSnapEdge.START, 4_020L), next)
            assertEquals(4_020L, nleSnappedMoveStartMs(rawStartMs, 3_000L, next))
            resolution = next
        }

        // Without a lock the same raw start would pick 4000 (5 ms away vs 15 ms), proving that
        // hysteresis is what prevents the back-and-forth between close candidates.
        val fresh = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 4_005L - 7_000L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 16_000L,
            candidates = candidates,
            thresholdMs = 400f,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 4_000L), fresh)
    }

    @Test
    fun moveSnapReleasesAfterLeavingTheHysteresisBand() {
        val b = clip("b", 4_000L, 1_000L)
        val candidates = listOf(5_000L)
        var resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 990L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = candidates,
            thresholdMs = 100f,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 5_000L), resolution)

        // 100 ms away is exactly at the threshold and inside the 130 ms release band.
        resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 1_100L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = candidates,
            thresholdMs = 100f,
            previous = resolution,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 5_000L), resolution)

        // 131 ms away releases the lock and is outside the snap threshold, so the drag is free.
        resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 1_131L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = candidates,
            thresholdMs = 100f,
            previous = resolution,
        )
        assertNull(resolution)

        // Moving back into range locks again, this time from a fresh evaluation.
        resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 1_090L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = candidates,
            thresholdMs = 100f,
            previous = resolution,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 5_000L), resolution)
    }

    @Test
    fun endEdgeSnapAlsoUsesHysteresis() {
        val b = clip("b", 4_000L, 1_000L)
        val candidates = listOf(6_000L)
        var resolution = resolveNleMoveSnap(
            rawStartMs = 5_000L,
            rawEndMs = 6_000L,
            durationMs = 1_000L,
            candidates = candidates,
            thresholdMs = 100f,
            allowedStartRange = 0L..10_000L,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.END, 6_000L), resolution)

        resolution = resolveNleMoveSnap(
            rawStartMs = 5_100L,
            rawEndMs = 6_100L,
            durationMs = 1_000L,
            candidates = candidates,
            thresholdMs = 100f,
            allowedStartRange = 0L..10_000L,
            previous = resolution,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.END, 6_000L), resolution)

        resolution = resolveNleMoveSnap(
            rawStartMs = 5_131L,
            rawEndMs = 6_131L,
            durationMs = 1_000L,
            candidates = candidates,
            thresholdMs = 100f,
            allowedStartRange = 0L..10_000L,
            previous = resolution,
        )
        assertNull(resolution)
    }

    @Test
    fun staleCandidateDropsTheLock() {
        val b = clip("b", 4_000L, 1_000L)
        val previous = NleSnapResolution(NleSnapEdge.START, 4_020L)
        val resolution = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.MOVE,
            deltaMs = 5L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = listOf(0L, 4_000L),
            thresholdMs = 400f,
            previous = previous,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 4_000L), resolution)
    }

    @Test
    fun moveSnapRejectsCandidatesThatWouldProduceInvalidStarts() {
        val allowed = nleClipMoveAllowedStartRange(10_000L)
        assertEquals(0L..10_000L, allowed)

        // A start candidate at 0 is valid even when the raw start is negative.
        assertEquals(
            NleSnapResolution(NleSnapEdge.START, 0L),
            resolveNleMoveSnap(
                rawStartMs = -100L,
                rawEndMs = 4_900L,
                durationMs = 5_000L,
                candidates = listOf(0L),
                thresholdMs = 400f,
                allowedStartRange = allowed,
            ),
        )

        // An end candidate at 16000 would align the start to 11000, beyond the allowed range.
        assertNull(
            resolveNleMoveSnap(
                rawStartMs = 10_000L,
                rawEndMs = 16_000L,
                durationMs = 5_000L,
                candidates = listOf(16_000L),
                thresholdMs = 400f,
                allowedStartRange = allowed,
            ),
        )

        // An end candidate at 15000 aligns the start to exactly 10000 and is valid.
        val validEnd = resolveNleMoveSnap(
            rawStartMs = 10_000L,
            rawEndMs = 15_000L,
            durationMs = 5_000L,
            candidates = listOf(15_000L),
            thresholdMs = 400f,
            allowedStartRange = allowed,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.END, 15_000L), validEnd)
        assertEquals(10_000L, nleSnappedMoveStartMs(10_000L, 5_000L, validEnd))

        // A start candidate beyond the allowed start range is rejected too.
        assertNull(
            resolveNleMoveSnap(
                rawStartMs = 12_000L,
                rawEndMs = 17_000L,
                durationMs = 5_000L,
                candidates = listOf(12_000L),
                thresholdMs = 400f,
                allowedStartRange = allowed,
            ),
        )
    }

    @Test
    fun canvasMoveClampsToItsShorterAllowedStartRange() {
        val item = canvasItem("m", 1_000L, 4_000L)
        val durationMs = 3_000L
        val allowed = nleCanvasMoveAllowedStartRange(contentDurationMs = 10_000L, durationMs = durationMs)
        assertEquals(0L..7_000L, allowed)

        // End candidate 9000 aligns the start to 6000, which is valid.
        val endSnap = resolveNleCanvasDragSnap(
            item = item,
            mode = NleClipDragMode.MOVE,
            deltaMs = 5_000L,
            contentDurationMs = 10_000L,
            candidates = listOf(9_000L),
            thresholdMs = 400f,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.END, 9_000L), endSnap)
        assertEquals(6_000L, nleSnappedMoveStartMs(6_000L, durationMs, endSnap))

        // End candidate 11000 would align the start to 8000, beyond the canvas max start.
        assertNull(
            resolveNleCanvasDragSnap(
                item = item,
                mode = NleClipDragMode.MOVE,
                deltaMs = 7_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(11_000L),
                thresholdMs = 400f,
            ),
        )
    }

    @Test
    fun trimSnapUsesOnlyTheMovingEdgeAndRespectsClipBounds() {
        val b = clip("b", 1_000L, 4_000L)
        val startRange = nleClipTrimStartAllowedRange(b)
        assertEquals(0L..4_900L, startRange)

        val startSnap = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.TRIM_START,
            deltaMs = -400L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = listOf(0L, 500L, 6_000L),
            thresholdMs = 400f,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 500L), startSnap)
        assertEquals(500L, nleSnappedEdgeMs(600L, startSnap))

        // 6000 is a valid clip edge, but trimming the start there would cross the clip's end.
        assertNull(
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.TRIM_START,
                deltaMs = 4_950L,
                sourceDurationMs = 10_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(6_000L),
                thresholdMs = 400f,
            ),
        )

        val endRange = nleClipTrimEndAllowedRange(
            clip = b,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
        )
        assertEquals(1_100L..10_000L, endRange)

        val endSnap = resolveNleClipDragSnap(
            clip = b,
            mode = NleClipDragMode.TRIM_END,
            deltaMs = 4_900L,
            sourceDurationMs = 10_000L,
            contentDurationMs = 10_000L,
            candidates = listOf(10_000L, 10_500L),
            thresholdMs = 400f,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.END, 10_000L), endSnap)
        assertEquals(10_000L, nleSnappedEdgeMs(9_900L, endSnap))

        // 10500 is beyond the content duration and must not be used as a snap target.
        assertNull(
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.TRIM_END,
                deltaMs = 5_400L,
                sourceDurationMs = 10_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(10_500L),
                thresholdMs = 400f,
            ),
        )
    }

    @Test
    fun trimEndRespectsTheSourceDurationLimit() {
        // Source has only 1000 ms after sourceStart, so the clip can end at most at 6000.
        val b = NleClip(
            id = "b",
            sourceId = "source",
            trackId = "video",
            timelineStartMs = 1_000L,
            sourceStartMs = 5_000L,
            sourceEndMs = 6_000L,
        )
        assertEquals(1_000L, b.outputDurationMs)
        val endRange = nleClipTrimEndAllowedRange(
            clip = b,
            sourceDurationMs = 6_000L,
            contentDurationMs = 10_000L,
        )
        assertEquals(1_100L..2_000L, endRange)

        // 2000 is the farthest the remaining source can extend the clip.
        assertEquals(
            NleSnapResolution(NleSnapEdge.END, 2_000L),
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.TRIM_END,
                deltaMs = 0L,
                sourceDurationMs = 6_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(2_000L),
                thresholdMs = 400f,
            ),
        )

        assertNull(
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.TRIM_END,
                deltaMs = 4_900L,
                sourceDurationMs = 6_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(6_000L),
                thresholdMs = 400f,
            ),
        )
    }

    @Test
    fun tieBreaksPreferLeadingEdgeThenEarlierPosition() {
        // Both edges are exactly on a candidate; direction decides which one snaps.
        val endTie = resolveNleMoveSnap(
            rawStartMs = 5_000L,
            rawEndMs = 6_000L,
            durationMs = 1_000L,
            candidates = listOf(5_000L, 6_000L),
            thresholdMs = 100f,
            allowedStartRange = 0L..10_000L,
            preferredEdge = NleSnapEdge.END,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.END, 6_000L), endTie)

        val startTie = resolveNleMoveSnap(
            rawStartMs = 5_000L,
            rawEndMs = 6_000L,
            durationMs = 1_000L,
            candidates = listOf(5_000L, 6_000L),
            thresholdMs = 100f,
            allowedStartRange = 0L..10_000L,
            preferredEdge = NleSnapEdge.START,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 5_000L), startTie)

        // Equidistant candidates on one edge choose the earlier timeline position.
        val earlier = resolveNleEdgeSnap(
            edge = NleSnapEdge.START,
            rawEdgeMs = 5_000L,
            candidates = listOf(5_010L, 4_990L),
            thresholdMs = 100f,
            allowedEdgeRange = 0L..10_000L,
        )
        assertEquals(NleSnapResolution(NleSnapEdge.START, 4_990L), earlier)
    }

    @Test
    fun noSnapWithoutCandidatesOrThreshold() {
        val b = clip("b", 0L, 1_000L)
        assertNull(
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.MOVE,
                deltaMs = 0L,
                sourceDurationMs = 1_000L,
                contentDurationMs = 10_000L,
                candidates = emptyList(),
                thresholdMs = 400f,
            ),
        )
        assertNull(
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.MOVE,
                deltaMs = 0L,
                sourceDurationMs = 1_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(0L),
                thresholdMs = 0f,
            ),
        )
        assertNull(
            resolveNleClipDragSnap(
                clip = b,
                mode = NleClipDragMode.MOVE,
                deltaMs = 0L,
                sourceDurationMs = 1_000L,
                contentDurationMs = 10_000L,
                candidates = listOf(0L),
                thresholdMs = Float.NaN,
            ),
        )
    }

    private fun clip(
        id: String,
        startMs: Long,
        durationMs: Long,
        trackId: String = "video",
    ): NleClip = NleClip(
        id = id,
        sourceId = "source",
        trackId = trackId,
        timelineStartMs = startMs,
        sourceStartMs = 0L,
        sourceEndMs = durationMs,
    )

    private fun canvasItem(id: String, startMs: Long, endMs: Long): MediaCanvasItem =
        MediaCanvasItem(
            id = id,
            type = MediaCanvasType.RECTANGLE,
            startMs = startMs,
            endMs = endMs,
            x = 0.1f,
            y = 0.1f,
            width = 0.4f,
            height = 0.2f,
        )
}

class NleWheelTickTest {
    @Test
    fun wheelTicksMoveWithTheFingerAndWrapAtTheGap() {
        // Dragging the wheel left advances the timeline by 1.6x the finger movement; the tick
        // texture divides that back out so it tracks the finger 1:1 and moves left.
        assertEquals(0f, nleWheelTickShiftPx(scrollOffsetPx = 0f, gapPx = 10f), 0.0001f)
        assertEquals(-5f, nleWheelTickShiftPx(scrollOffsetPx = 8f, gapPx = 10f), 0.0001f)
        assertEquals(-10f, nleWheelTickShiftPx(scrollOffsetPx = 16f, gapPx = 100f), 0.0001f)
        assertEquals(-20f, nleWheelTickShiftPx(scrollOffsetPx = 32f, gapPx = 100f), 0.0001f)
        // The pattern wraps seamlessly once the finger has travelled one gap.
        assertEquals(-5f, nleWheelTickShiftPx(scrollOffsetPx = 24f, gapPx = 10f), 0.0001f)
        assertEquals(0f, nleWheelTickShiftPx(scrollOffsetPx = 16f, gapPx = 10f), 0.0001f)
        assertEquals(0f, nleWheelTickShiftPx(scrollOffsetPx = 100f, gapPx = 0f), 0.0001f)
    }
}
