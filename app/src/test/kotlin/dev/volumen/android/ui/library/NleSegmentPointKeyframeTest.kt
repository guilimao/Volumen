package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Keyframes must remain editable when the playhead is snapped onto a segment boundary. */
class NleSegmentPointKeyframeTest {
    private val source = NleMediaSource(
        id = "src",
        name = "a.mp4",
        uri = "content://a",
        mime = "video/mp4",
        durationMs = 4_000L,
        width = 320,
        height = 180,
        hasVideo = true,
        hasAudio = true,
        channelCount = 2,
    )

    private fun projectWithVideoClips(): NleProject {
        val track = NleTrack("video", NleTrackType.VIDEO, "Video")
        return NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = listOf(
                NleClip("first", source.id, track.id, 0L, 0L, 2_000L),
                NleClip("second", source.id, track.id, 2_000L, 2_000L, 4_000L),
            ),
            width = 320,
            height = 180,
        )
    }

    @Test
    fun selectedVideoClipIsAvailableAtItsEndBoundary() {
        val project = projectWithVideoClips()
        val firstOnly = MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf("first"),
            playheadTimelineMs = 2_000L,
        )
        assertEquals("first", firstOnly.selectedVideoClip?.id)

        // A millisecond past the end is no longer the clip.
        assertEquals(
            null,
            firstOnly.copy(playheadTimelineMs = 2_001L).selectedVideoClip,
        )

        // When both clips are selected at the shared boundary, the start-inclusive clip wins so
        // the keyframe lands at the beginning of the clip that is actually active there.
        val bothSelected = firstOnly.copy(selectedClipIds = setOf("first", "second"))
        assertEquals("second", bothSelected.selectedVideoClip?.id)
    }

    @Test
    fun selectedCanvasItemIsAvailableAtItsEndBoundary() {
        val layer = MediaCanvasItem(
            id = "layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 2_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.3f,
            height = 0.3f,
        )
        val state = MediaTrimEditorState(
            ready = true,
            project = projectWithVideoClips(),
            canvasItems = listOf(layer),
            selectedCanvasItemId = layer.id,
            playheadTimelineMs = 2_000L,
        )
        assertNotNull(state.resolvedSelectedCanvasItem)
        assertNull(state.copy(playheadTimelineMs = 2_001L).resolvedSelectedCanvasItem)
    }

    @Test
    fun keyframesCanBeAddedAtClipAndCanvasEndBoundaries() {
        val target = NleTransform(0.2f, 0.2f, 0.5f, 0.5f)
        val clip = projectWithVideoClips().clip("first")!!
            .upsertVideoKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
            .upsertVideoKeyframe(2_000L, target)
        assertNotNull(clip.videoKeyframeAt(2_000L))
        assertEquals(target, clip.resolvedVideoTransform(320, 180, 320, 180, 2_000L))
        assertEquals(listOf(0L, 2_000L), clip.clampedKeyframes(2_000L).map { it.timeMs })

        val layer = MediaCanvasItem(
            id = "layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 2_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.3f,
            height = 0.3f,
        ).upsertCanvasKeyframe(0L, NleTransform(0.1f, 0.1f, 0.3f, 0.3f))
            .upsertCanvasKeyframe(2_000L, NleTransform(0.4f, 0.4f, 0.5f, 0.5f))
        assertNotNull(layer.canvasKeyframeAt(2_000L))
        val resolved = layer.resolvedAt(2_000L)
        assertEquals(0.4f, resolved.x, 0.0001f)
        assertEquals(0.4f, resolved.y, 0.0001f)
        assertEquals(0.5f, resolved.width, 0.0001f)
        assertEquals(0.5f, resolved.height, 0.0001f)
        assertEquals(listOf(0L, 2_000L), layer.clampedKeyframes(2_000L).map { it.timeMs })
    }
}
