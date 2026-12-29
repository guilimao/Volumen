package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NleCanvasTracksTest {
    @Test
    fun ensureCanvasTracksMigratesOverlappingLegacyItemsIntoLanes() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 5_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val project = nleProjectForSource(source).copy(
            canvasItems = listOf(
                MediaCanvasItem(
                    id = "first",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 0L,
                    endMs = 2_000L,
                    x = 0.1f,
                    y = 0.1f,
                    width = 0.2f,
                    height = 0.2f,
                ),
                MediaCanvasItem(
                    id = "overlap",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 1_000L,
                    endMs = 3_000L,
                    x = 0.2f,
                    y = 0.2f,
                    width = 0.2f,
                    height = 0.2f,
                ),
                MediaCanvasItem(
                    id = "later",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 3_000L,
                    endMs = 4_000L,
                    x = 0.3f,
                    y = 0.3f,
                    width = 0.2f,
                    height = 0.2f,
                ),
            ),
        )
        val ensured = project.ensureCanvasTracks()
        assertEquals(2, ensured.canvasTracks().size)
        assertEquals(setOf("first", "later"), ensured.canvasItemsForTrack(ensured.canvasTracks()[0].id).map { it.id }.toSet())
        assertEquals(listOf("overlap"), ensured.canvasItemsForTrack(ensured.canvasTracks()[1].id).map { it.id })
        assertTrue(ensured.canvasItems.all { it.trackId != null })
        assertEquals(ensured, ensured.ensureCanvasTracks())
    }

    @Test
    fun emptyProjectGetsOnePersistentCanvasTrackAndEmptyTracksSurvive() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val project = nleProjectForSource(source).ensureCanvasTracks()
        assertEquals(1, project.canvasTracks().size)
        assertEquals("画布", project.canvasTracks().single().name)
        val added = project.addTrack(NleTrackType.CANVAS)
        assertEquals(2, added.canvasTracks().size)
        assertEquals("画布 2", added.canvasTracks().last().name)
        // Deleting an empty canvas track is explicit; other empty tracks are never auto-removed.
        val deleted = added.deleteTrack(added.canvasTracks().last().id)
        assertEquals(1, deleted.canvasTracks().size)
        assertEquals(project.canvasTracks().single().id, deleted.canvasTracks().single().id)
    }

    @Test
    fun deletingCanvasTrackRemovesItsLayersAndAllowsDeletingTheLastTrack() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val layer = MediaCanvasItem(
            id = "layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 1_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        val project = nleProjectForSource(source).ensureCanvasTracks().let { base ->
            val trackId = base.canvasTracks().single().id
            base.copy(canvasItems = listOf(layer.copy(trackId = trackId)))
        }
        val trackId = project.canvasTracks().single().id
        val deleted = project.deleteTrack(trackId)
        assertTrue(deleted.canvasTracks().isEmpty())
        assertTrue(deleted.canvasItems.isEmpty())
        assertEquals(1, deleted.clips.size)
    }

    @Test
    fun editsKeepZeroCanvasTracksAfterDeletingTheLastOne() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val base = nleProjectForSource(source).ensureCanvasTracks()
        val deleted = base.deleteTrack(base.canvasTracks().single().id)
        assertTrue(deleted.canvasTracks().isEmpty())
        // Initial load may create a default track, but ordinary edits must not resurrect a deleted
        // canvas track just because the project has none.
        assertTrue(deleted.ensureCanvasTracks(createIfMissing = false).canvasTracks().isEmpty())
        assertEquals(deleted, deleted.ensureCanvasTracks(createIfMissing = false))
        // A legacy layer without a track still migrates even when createIfMissing is false.
        val legacy = deleted.copy(
            canvasItems = listOf(
                MediaCanvasItem(
                    id = "layer",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 0L,
                    endMs = 1_000L,
                    x = 0.1f,
                    y = 0.1f,
                    width = 0.2f,
                    height = 0.2f,
                ),
            ),
        )
        val migrated = legacy.ensureCanvasTracks(createIfMissing = false)
        assertEquals(1, migrated.canvasTracks().size)
        assertEquals(migrated.canvasTracks().single().id, migrated.canvasItems.single().trackId)
    }

    @Test
    fun gifNormalizationKeepsZeroCanvasTracksWhenNoLayersRemain() {
        val source = NleMediaSource(
            id = "gif",
            name = "anim.gif",
            uri = "file:///anim.gif",
            mime = "image/gif",
            durationMs = 1_000L,
            width = 320,
            height = 240,
            hasVideo = true,
            hasAudio = false,
        )
        val base = nleProjectForSource(source).ensureCanvasTracks()
        val deleted = base.deleteTrack(base.canvasTracks().single().id)
        val normalized = deleted.normalizeGifProject()
        assertTrue(normalized.canvasTracks().isEmpty())
        assertTrue(normalized.canvasItems.isEmpty())
        assertEquals(normalized, normalized.normalizeGifProject())
    }

    @Test
    fun mutedAndHiddenCanvasTracksAreExcludedFromRendering() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val layer = MediaCanvasItem(
            id = "layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 1_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        val base = nleProjectForSource(source).ensureCanvasTracks()
        val trackId = base.canvasTracks().single().id
        val project = base.copy(canvasItems = listOf(layer.copy(trackId = trackId)))
        assertEquals(1, project.visibleCanvasItems().size)
        assertEquals(0, project.toggleTrackMuted(trackId).visibleCanvasItems().size)
        assertEquals(0, project.toggleTrackHidden(trackId).visibleCanvasItems().size)
        // Legacy/test projects without canvas tracks keep rendering their layers.
        val legacy = base.copy(tracks = base.tracks.filterNot { it.type == NleTrackType.CANVAS }, canvasItems = listOf(layer))
        assertEquals(1, legacy.visibleCanvasItems().size)
    }

    @Test
    fun mutedOrHiddenCanvasTracksDoNotExtendProjectDuration() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val base = nleProjectForSource(source).ensureCanvasTracks()
        val trackId = base.canvasTracks().single().id
        val layer = MediaCanvasItem(
            id = "long-layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 5_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
            trackId = trackId,
        )
        val project = base.copy(canvasItems = listOf(layer))
        assertEquals(5_000L, project.durationMs)
        assertEquals(1_000L, project.toggleTrackMuted(trackId).durationMs)
        assertEquals(1_000L, project.toggleTrackHidden(trackId).durationMs)
    }

    @Test
    fun strictTrackIssueRejectsClipsOnCanvasTracks() {
        val source = NleMediaSource(
            id = "src",
            name = "a.mp4",
            uri = "content://a",
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val project = nleProjectForSource(source).ensureCanvasTracks()
        val canvasTrack = project.canvasTracks().single()
        val broken = project.copy(
            clips = project.clips + NleClip(
                id = "bad",
                sourceId = "src",
                trackId = canvasTrack.id,
                timelineStartMs = 0L,
                sourceStartMs = 0L,
                sourceEndMs = 1_000L,
            ),
        )
        assertNotNull(broken.strictTrackIssue())
    }

    @Test
    fun gifNormalizationPreservesCanvasTracksAndAllowsCanvasItems() {
        val source = NleMediaSource(
            id = "gif",
            name = "anim.gif",
            uri = "file:///anim.gif",
            mime = "image/gif",
            durationMs = 1_000L,
            width = 320,
            height = 240,
            hasVideo = true,
            hasAudio = false,
        )
        val base = nleProjectForSource(source).ensureCanvasTracks()
        val trackId = base.canvasTracks().single().id
        val layer = MediaCanvasItem(
            id = "layer",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 900L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
            trackId = trackId,
        )
        val project = base.copy(canvasItems = listOf(layer))
        assertNull(project.gifTimelineIssue())
        val normalized = project.normalizeGifProject()
        assertEquals(1, normalized.canvasTracks().size)
        assertEquals(trackId, normalized.canvasTracks().single().id)
        assertEquals(trackId, normalized.canvasItems.single().trackId)
        assertNull(normalized.gifTimelineIssue())
        assertEquals(normalized, normalized.normalizeGifProject())
    }
}
