package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NleKeyframesTest {
    @Test
    fun videoDefaultTransformFitsSourceInsideProjectFrame() {
        val wide = NleClip(
            id = "wide",
            sourceId = "src",
            trackId = "video",
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 1_000L,
        ).defaultVideoTransform(1920, 1080, 1920, 1080)
        assertEquals(0f, wide.x, 0.0001f)
        assertEquals(0f, wide.y, 0.0001f)
        assertEquals(1f, wide.width, 0.0001f)
        assertEquals(1f, wide.height, 0.0001f)

        // 4:3 source in a 16:9 frame keeps the full height and pillarboxes horizontally.
        val fourByThree = NleClip(
            id = "four-three",
            sourceId = "src",
            trackId = "video",
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 1_000L,
        ).defaultVideoTransform(1920, 1080, 1440, 1080)
        assertEquals(0.125f, fourByThree.x, 0.0001f)
        assertEquals(0f, fourByThree.y, 0.0001f)
        assertEquals(0.75f, fourByThree.width, 0.0001f)
        assertEquals(1f, fourByThree.height, 0.0001f)

        // 16:9 source in a 4:3 frame keeps the full width and letterboxes vertically.
        val wideInTall = NleClip(
            id = "wide-in-tall",
            sourceId = "src",
            trackId = "video",
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 1_000L,
        ).defaultVideoTransform(1080, 1920, 1920, 1080)
        assertEquals(0f, wideInTall.x, 0.0001f)
        assertEquals(0.3418f, wideInTall.y, 0.001f)
        assertEquals(1f, wideInTall.width, 0.0001f)
        assertEquals(0.3164f, wideInTall.height, 0.001f)
    }

    @Test
    fun videoKeyframesInterpolateSmoothlyAndHoldAtEnds() {
        val base = NleTransform(0f, 0f, 1f, 1f)
        val clip = NleClip(
            id = "clip",
            sourceId = "src",
            trackId = "video",
            timelineStartMs = 1_000L,
            sourceStartMs = 0L,
            sourceEndMs = 2_000L,
            videoTransform = base,
        )
        assertTrue(clip.keyframes.isEmpty())
        val resolvedBase = clip.resolvedVideoTransform(1920, 1080, 1920, 1080, 500L)
        assertEquals(base, resolvedBase)

        val first = clip.upsertVideoKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
        val second = first.upsertVideoKeyframe(1_000L, NleTransform(0.25f, 0.25f, 0.5f, 0.5f))
        assertEquals(2, second.keyframes.size)
        assertNotNull(second.videoKeyframeAt(1_000L))

        // Before the first and after the last keyframe the nearest value is held.
        assertEquals(NleTransform(0f, 0f, 1f, 1f), second.resolvedVideoTransform(1920, 1080, 1920, 1080, 0L))
        assertEquals(
            NleTransform(0.25f, 0.25f, 0.5f, 0.5f),
            second.resolvedVideoTransform(1920, 1080, 1920, 1080, 1_500L),
        )
        // Halfway through the segment smoothstep reaches 0.5, so values are exactly halfway.
        val middle = second.resolvedVideoTransform(1920, 1080, 1920, 1080, 500L)
        assertEquals(0.125f, middle.x, 0.001f)
        assertEquals(0.125f, middle.y, 0.001f)
        assertEquals(0.75f, middle.width, 0.001f)
        assertEquals(0.75f, middle.height, 0.001f)

        val removed = second.removeVideoKeyframe(500L)
        assertEquals(second, removed)
        val oneLeft = second.removeVideoKeyframe(0L)
        assertEquals(1, oneLeft.keyframes.size)
    }

    @Test
    fun canvasShapeKeyframesAnimateGeometryAndHitBounds() {
        val item = MediaCanvasItem(
            id = "shape",
            type = MediaCanvasType.RECTANGLE,
            startMs = 1_000L,
            endMs = 3_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        val withKeyframes = item
            .upsertCanvasKeyframe(1_000L, item.geometryTransform())
            .upsertCanvasKeyframe(3_000L, NleTransform(0.5f, 0.5f, 0.4f, 0.4f))
        assertEquals(2, withKeyframes.keyframes.size)

        // Local 0 (timeline 1_000) is the first keyframe; local 2_000 is the last.
        assertEquals(0.1f, withKeyframes.resolvedAt(1_000L).x, 0.001f)
        assertEquals(0.5f, withKeyframes.resolvedAt(3_000L).x, 0.001f)
        // Halfway (local 1_000 -> timeline 2_000) smoothstep reaches 0.5.
        val middle = withKeyframes.resolvedAt(2_000L)
        assertEquals(0.3f, middle.x, 0.001f)
        assertEquals(0.3f, middle.y, 0.001f)
        assertEquals(0.3f, middle.width, 0.001f)
        assertEquals(0.3f, middle.height, 0.001f)
        // Resolved snapshots drop keyframes so rendering/dragging never double-applies them.
        assertTrue(middle.keyframes.isEmpty())

        val removed = withKeyframes.removeCanvasKeyframe(2_000L)
        assertEquals(withKeyframes, removed)
        val oneLeft = withKeyframes.removeCanvasKeyframe(1_000L)
        assertEquals(1, oneLeft.keyframes.size)
    }

    @Test
    fun canvasStrokeKeyframesScaleAndTranslateAllStrokes() {
        val stroke = MediaCanvasItem(
            id = "stroke",
            type = MediaCanvasType.STROKE,
            startMs = 0L,
            endMs = 1_000L,
            points = listOf(CanvasPoint(0.1f, 0.1f), CanvasPoint(0.3f, 0.1f)),
            additionalStrokes = listOf(
                listOf(CanvasPoint(0.1f, 0.3f), CanvasPoint(0.3f, 0.3f)),
            ),
        )
        val keyed = stroke
            .upsertCanvasKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
            .upsertCanvasKeyframe(1_000L, NleTransform(0.5f, 0.5f, 0.5f, 0.5f))
        assertEquals(2, keyed.strokePaths.size)
        val end = keyed.resolvedAt(1_000L)
        assertEquals(0.5f, end.points[0].x, 0.001f)
        assertEquals(0.5f, end.points[0].y, 0.001f)
        assertEquals(1f, end.points[1].x, 0.001f)
        assertEquals(0.5f, end.points[1].y, 0.001f)
        assertEquals(1f, end.additionalStrokes.single()[0].y, 0.001f)
        assertEquals(1f, end.additionalStrokes.single()[1].x, 0.001f)
        assertEquals(2, end.strokePaths.size)
    }

    @Test
    fun trimSplitAndSpeedKeepKeyframesAligned() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 4_000L,
            width = 100,
            height = 100,
            hasVideo = true,
            hasAudio = false,
        )
        val baseClip = NleClip(
            id = "clip",
            sourceId = "src",
            trackId = "video",
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 4_000L,
            videoTransform = NleTransform(0f, 0f, 1f, 1f),
        ).upsertVideoKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
            .upsertVideoKeyframe(1_000L, NleTransform(0.1f, 0f, 0.9f, 1f))
            .upsertVideoKeyframe(2_000L, NleTransform(0.2f, 0f, 0.8f, 1f))
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(NleTrack("video", NleTrackType.VIDEO, "Video")),
            clips = listOf(baseClip),
            width = 100,
            height = 100,
        )

        // Trimming 500ms from the start shifts local keyframes 500ms earlier.
        val trimmedStart = project.trimClipStart("clip", 500L)
        val trimmedClip = requireNotNull(trimmedStart.clip("clip"))
        assertEquals(listOf(500L, 1_500L), trimmedClip.keyframes.map { it.timeMs })

        // Trimming the end drops keyframes beyond the new duration.
        val trimmedEnd = project.trimClipEnd("clip", 1_500L)
        val endClip = requireNotNull(trimmedEnd.clip("clip"))
        assertEquals(listOf(0L, 1_000L), endClip.keyframes.map { it.timeMs })

        // Splitting distributes keyframes and keeps a boundary keyframe in both halves.
        val split = project.splitClipAt("clip", 1_500L)
        val first = split.clips.single { it.id.startsWith("clip-a") }
        val second = split.clips.single { it.id.startsWith("clip-b") }
        assertEquals(listOf(0L, 1_000L, 1_500L), first.keyframes.map { it.timeMs })
        assertEquals(listOf(0L, 500L), second.keyframes.map { it.timeMs })

        // Doubling the speed halves the clip duration and scales keyframe times.
        val spedUp = project.setClipsSpeed(setOf("clip"), 2f)
        val spedClip = requireNotNull(spedUp.clip("clip"))
        assertEquals(2_000L, spedClip.outputDurationMs)
        assertEquals(listOf(0L, 500L, 1_000L), spedClip.keyframes.map { it.timeMs })
    }

    @Test
    fun reverseAndPitchFieldsValidateAndRoundTrip() {
        val clip = NleClip(
            id = "audio",
            sourceId = "src",
            trackId = "audio",
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 1_000L,
            videoEnabled = false,
            audioEnabled = true,
            reversed = true,
            pitch = 1.5f,
        )
        assertTrue(clip.reversed)
        assertEquals(1.5f, clip.pitch)
        var failed = false
        try {
            clip.copy(pitch = 5f)
        } catch (error: IllegalArgumentException) {
            failed = true
        }
        assertTrue("Pitch outside the supported range should be rejected", failed)
        assertNull(clip.videoTransform)
    }
}
