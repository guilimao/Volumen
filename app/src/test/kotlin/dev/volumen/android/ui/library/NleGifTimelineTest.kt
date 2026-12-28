package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NleGifTimelineTest {
    @Test
    fun gifProjectBridgesToContiguousSegmentsAndValidatesInvariants() {
        val project = gifProject()
        assertNull(project.gifTimelineIssue())
        val segments = project.toGifSegments()
        assertEquals(1, segments.size)
        assertEquals(1_000L, segments.single().sourceEndMs)

        val added = project.addGifClip("gif", 200L, 500L)
        assertEquals(2, added.clips.size)
        assertEquals(listOf(0L, 1_000L), added.clips.map { it.timelineStartMs })
        assertEquals(listOf(200L, 500L), added.toGifSegments().last().let {
            listOf(it.sourceStartMs, it.sourceEndMs)
        })
        assertNull(added.gifTimelineIssue())

        assertNotNull(added.addTrack(NleTrackType.AUDIO).gifTimelineIssue())
        assertNotNull(
            added.copy(clips = added.clips.map { it.copy(timelineStartMs = 100L) })
                .gifTimelineIssue(),
        )
        val canvas = MediaCanvasItem(
            id = "layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 5_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        assertNotNull(added.copy(canvasItems = listOf(canvas)).gifTimelineIssue())
    }

    @Test
    fun normalizeCompactsOutOfOrderClipsAndClampsCanvas() {
        val base = gifProject()
        val source = base.sources.single()
        val broken = base.copy(
            clips = listOf(
                NleClip("late", source.id, "track-video", 500L, 300L, 500L),
                NleClip("early", source.id, "track-video", 0L, 0L, 200L),
            ),
            canvasItems = listOf(
                MediaCanvasItem(
                    id = "layer",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 50L,
                    endMs = 900L,
                    x = 0.1f,
                    y = 0.1f,
                    width = 0.2f,
                    height = 0.2f,
                ),
            ),
        )
        val normalized = broken.normalizeGifProject()
        assertEquals(listOf("early", "late"), normalized.clips.map { it.id })
        assertEquals(0L, normalized.clips[0].timelineStartMs)
        assertEquals(200L, normalized.clips[1].timelineStartMs)
        assertEquals(400L, normalized.canvasItems.single().endMs)
        assertNull(normalized.gifTimelineIssue())
        assertEquals(normalized, normalized.normalizeGifProject())
    }

    @Test
    fun reorderTrimSpeedAndDragKeepGifOrderCompact() {
        val two = gifProject().addGifClip("gif", 200L, 500L)
        val first = two.clips.first()
        val second = two.clips.last()

        val reordered = two.reorderGifClip(first.id, 1)
        assertEquals(listOf(second.id, first.id), reordered.clips.map { it.id })
        assertEquals(0L, reordered.clips.first().timelineStartMs)

        val trimmed = two.trimGifClipStart(second.id, 250L)
        assertEquals(250L, trimmed.clip(second.id)?.sourceStartMs)
        assertEquals(1_000L, trimmed.clip(second.id)?.timelineStartMs)

        val spedUp = two.setGifClipsSpeed(setOf(second.id), 2f)
        assertEquals(2f, spedUp.clip(second.id)?.speed)
        assertEquals(1_000L, spedUp.clip(second.id)?.timelineStartMs)

        val shifted = two.shiftGifClips(setOf(second.id), -1_100L)
        assertEquals(listOf(second.id, first.id), shifted.clips.map { it.id })
        assertEquals(0L, shifted.clips.first().timelineStartMs)
        assertSame(two, two.reorderGifClip("missing", 1))
    }

    @Test
    fun clipExportCanvasShiftUsesClipLocalTimeline() {
        val items = listOf(
            MediaCanvasItem(
                id = "outside",
                type = MediaCanvasType.RECTANGLE,
                startMs = 0L,
                endMs = 100L,
                x = 0.1f,
                y = 0.1f,
                width = 0.2f,
                height = 0.2f,
            ),
            MediaCanvasItem(
                id = "inside",
                type = MediaCanvasType.RECTANGLE,
                startMs = 300L,
                endMs = 900L,
                x = 0.1f,
                y = 0.1f,
                width = 0.2f,
                height = 0.2f,
            ),
        )
        val shifted = shiftCanvasItemsForClip(items, 200L, 1_000L, 800L)
        assertEquals(listOf("inside"), shifted.map { it.id })
        assertEquals(100L, shifted.single().startMs)
        assertEquals(700L, shifted.single().endMs)
        assertTrue(shifted.single().endMs <= 800L)
    }

    private fun gifProject(): NleProject = nleProjectForSource(
        NleMediaSource(
            id = "gif",
            name = "anim.gif",
            uri = "file:///anim.gif",
            mime = "image/gif",
            durationMs = 1_000L,
            width = 320,
            height = 240,
            hasVideo = true,
            hasAudio = false,
        ),
    )
}
