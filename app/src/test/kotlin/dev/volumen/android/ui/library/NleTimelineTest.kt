package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NleTimelineTest {
    @Test
    fun clipAndProjectDurationsUseRoundedOutputAndIncludeCanvasEnd() {
        val source = mediaSource()
        val clip = NleClip(
            id = "clip",
            sourceId = source.id,
            trackId = "video",
            timelineStartMs = 50L,
            sourceStartMs = 100L,
            sourceEndMs = 1_101L,
            speed = 3f,
        )
        assertEquals(334L, clip.outputDurationMs)
        assertEquals(1_001.0 / 334.0, clip.timelineSpeed.toDouble(), 0.000001)
        assertEquals(384L, clip.timelineEndMs)
        assertEquals(
            1L,
            NleClip("tiny", source.id, "video", 0L, 0L, 1L, speed = 4f).outputDurationMs,
        )

        val canvas = MediaCanvasItem(
            id = "canvas",
            type = MediaCanvasType.RECTANGLE,
            startMs = 100L,
            endMs = 900L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(NleTrack("video", NleTrackType.VIDEO, "Video")),
            clips = listOf(clip),
            canvasItems = listOf(canvas),
        )
        assertEquals(900L, project.durationMs)
        assertEquals(1L, NleProject(emptyList(), emptyList(), emptyList()).durationMs)
    }

    @Test
    fun sourceFactoryCreatesOneIntegratedVideoTrackClipAndLookups() {
        val source = mediaSource(width = 1920, height = 1080)
        val project = nleProjectForSource(source)

        assertEquals(1, project.tracks.size)
        assertEquals(NleTrackType.VIDEO, project.tracks.single().type)
        assertEquals(1, project.clips.size)
        with(project.clips.single()) {
            assertEquals(source.id, sourceId)
            assertEquals(0L, timelineStartMs)
            assertEquals(0L, sourceStartMs)
            assertEquals(source.durationMs, sourceEndMs)
            assertTrue(videoEnabled)
            assertTrue(audioEnabled)
            assertNull(linkGroupId)
        }
        assertEquals(1_920, project.width)
        assertEquals(1_080, project.height)
        assertEquals(source, project.source(source.id))
        assertEquals(project.tracks.single(), project.track(project.tracks.single().id))
        assertEquals(project.clips.single(), project.clip(project.clips.single().id))
        assertNull(project.source("missing"))
        assertNull(project.track("missing"))
        assertNull(project.clip("missing"))
    }

    @Test
    fun projectDurationIgnoresHiddenTracksButCountsMutedAudioAndCanvas() {
        val source = mediaSource(durationMs = 9_000L)
        val visibleVideo = NleTrack("video", NleTrackType.VIDEO, "Video")
        val mutedAudio = NleTrack("audio", NleTrackType.AUDIO, "Audio", muted = true)
        val hiddenVideo = NleTrack("hidden", NleTrackType.VIDEO, "Hidden", hidden = true)
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(visibleVideo, mutedAudio, hiddenVideo),
            clips = listOf(
                NleClip("video", source.id, visibleVideo.id, 0L, 0L, 1_000L, audioEnabled = false),
                NleClip("audio", source.id, mutedAudio.id, 0L, 0L, 2_000L, videoEnabled = false),
                NleClip("hidden", source.id, hiddenVideo.id, 0L, 0L, 9_000L),
            ),
        )
        assertEquals(2_000L, project.durationMs)
        val canvas = MediaCanvasItem(
            id = "canvas",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 3_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )
        assertEquals(3_000L, project.copy(canvasItems = listOf(canvas)).durationMs)
    }

    @Test
    fun addingSourceClipRejectsIncompatibleTracksAndAppendsOnCollision() {
        val project = nleProjectForSource(mediaSource())
        val second = mediaSource(id = "second", durationMs = 500L)
        val appended = project.addSourceClip(second, "track-video", timelineStartMs = 500L)

        assertEquals(2, appended.sources.size)
        assertEquals(2, appended.clips.size)
        assertEquals(1_000L, appended.clips.last().timelineStartMs)
        assertTrue(appended.clips.last().videoEnabled)
        assertTrue(appended.clips.last().audioEnabled)
        assertSame(project, project.addSourceClip(second, "missing", 0L))
        assertSame(project, project.addSourceClip(second, "track-video", -1L))

        val audioOnly = mediaSource(id = "audio", hasVideo = false, hasAudio = true)
        assertSame(project, project.addSourceClip(audioOnly, "track-video", 0L))
        val withAudioTrack = project.addTrack(NleTrackType.AUDIO)
        val audioTrackId = withAudioTrack.tracks.last().id
        val addedToAudio = withAudioTrack.addSourceClip(audioOnly, audioTrackId, 0L)
        assertFalse(addedToAudio.clips.last().videoEnabled)
        assertTrue(addedToAudio.clips.last().audioEnabled)
        val videoOnly = mediaSource(id = "video", hasVideo = true, hasAudio = false)
        assertSame(withAudioTrack, withAudioTrack.addSourceClip(videoOnly, audioTrackId, 0L))
    }

    @Test
    fun moveClipChecksDestinationOverlapAndTrackCompatibility() {
        val project = nleProjectForSource(mediaSource())
            .addSourceClip(mediaSource(id = "second", durationMs = 1_000L), "track-video", 1_000L)
        val first = project.clips.first()

        assertSame(project, project.moveClip(first.id, 1_500L))
        assertSame(project, project.moveClip(first.id, -1L))
        assertSame(project, project.moveClip(first.id, 0L, "missing"))
        val moved = project.moveClip(first.id, 2_000L)
        assertEquals(2_000L, moved.clip(first.id)?.timelineStartMs)

        val separated = nleProjectForSource(mediaSource()).separateClipAudioVideo("clip-source")
        val videoClip = separated.clips.single { it.videoEnabled }
        assertSame(separated, separated.moveClip(videoClip.id, 0L, separated.tracks.last().id))
        val movedOnSameTrack = separated.moveClip(videoClip.id, 500L)
        assertTrue(requireNotNull(movedOnSameTrack.clip(videoClip.id)).videoEnabled)
        assertFalse(requireNotNull(movedOnSameTrack.clip(videoClip.id)).audioEnabled)
    }

    @Test
    fun moveClipNormalizesEnabledFlagsForTheDestinationTrack() {
        val integrated = nleProjectForSource(mediaSource()).addTrack(NleTrackType.AUDIO)
        val audioTrackId = integrated.tracks.last().id
        val movedToAudio = integrated.moveClip("clip-source", 0L, audioTrackId)
        val audioClip = requireNotNull(movedToAudio.clip("clip-source"))
        assertEquals(audioTrackId, audioClip.trackId)
        assertFalse(audioClip.videoEnabled)
        assertTrue(audioClip.audioEnabled)

        val audioDisabled = nleProjectForSource(mediaSource()).let { project ->
            project.copy(clips = project.clips.map { it.copy(audioEnabled = false) })
        }
        val movedOnVideo = audioDisabled.moveClip("clip-source", 100L)
        assertTrue(requireNotNull(movedOnVideo.clip("clip-source")).videoEnabled)
        assertFalse(requireNotNull(movedOnVideo.clip("clip-source")).audioEnabled)

        val audioDisabledWithTrack = audioDisabled.addTrack(NleTrackType.AUDIO)
        val movedDisabledAudioToAudioTrack = audioDisabledWithTrack.moveClip(
            "clip-source",
            0L,
            audioDisabledWithTrack.tracks.last().id,
        )
        assertFalse(requireNotNull(movedDisabledAudioToAudioTrack.clip("clip-source")).videoEnabled)
        assertFalse(requireNotNull(movedDisabledAudioToAudioTrack.clip("clip-source")).audioEnabled)

        val movedBackToVideo = movedToAudio.moveClip("clip-source", 100L, "track-video")
        assertFalse(requireNotNull(movedBackToVideo.clip("clip-source")).videoEnabled)
        assertTrue(requireNotNull(movedBackToVideo.clip("clip-source")).audioEnabled)

        val videoOnly = nleProjectForSource(mediaSource(hasAudio = false)).addTrack(NleTrackType.AUDIO)
        assertSame(videoOnly, videoOnly.moveClip("clip-source", 0L, videoOnly.tracks.last().id))
        val audioOnly = nleProjectForSource(mediaSource(hasVideo = false))
        assertSame(audioOnly, audioOnly.moveClip("clip-source", 100L))
    }

    @Test
    fun linkedGroupMovesAndTrimsAtomicallyWhilePreservingRelativeOffset() {
        val separated = nleProjectForSource(mediaSource(durationMs = 2_000L))
            .separateClipAudioVideo("clip-source")
        val video = separated.clips.single { it.videoEnabled }
        val audio = separated.clips.single { it.audioEnabled }
        val audioTrackId = separated.tracks.last().id
        val offsetProject = separated.copy(
            clips = separated.clips.map {
                if (it.id == audio.id) it.copy(timelineStartMs = 100L) else it
            },
        )

        val moved = offsetProject.moveClip(video.id, 500L)
        assertEquals(500L, moved.clip(video.id)?.timelineStartMs)
        assertEquals(600L, moved.clip(audio.id)?.timelineStartMs)

        val startTrimmed = moved.trimClipStart(video.id, 700L)
        assertEquals(700L, startTrimmed.clip(video.id)?.timelineStartMs)
        assertEquals(800L, startTrimmed.clip(audio.id)?.timelineStartMs)
        assertEquals(200L, startTrimmed.clip(video.id)?.sourceStartMs)
        assertEquals(200L, startTrimmed.clip(audio.id)?.sourceStartMs)
        assertEquals(2_500L, startTrimmed.clip(video.id)?.timelineEndMs)
        assertEquals(2_600L, startTrimmed.clip(audio.id)?.timelineEndMs)

        val endTrimmed = startTrimmed.trimClipEnd(video.id, 2_400L)
        assertEquals(1_900L, endTrimmed.clip(video.id)?.sourceEndMs)
        assertEquals(1_900L, endTrimmed.clip(audio.id)?.sourceEndMs)
        assertEquals(2_400L, endTrimmed.clip(video.id)?.timelineEndMs)
        assertEquals(2_500L, endTrimmed.clip(audio.id)?.timelineEndMs)

        val audioObstacle = mediaSource(id = "audio-obstacle", durationMs = 500L, hasVideo = false)
        val occupiedAudio = endTrimmed.addSourceClip(audioObstacle, audioTrackId, 0L)
        assertSame(occupiedAudio, occupiedAudio.moveClip(video.id, 0L))
        assertSame(occupiedAudio, occupiedAudio.moveClip(video.id, 700L, audioTrackId))

        val videoObstacle = mediaSource(id = "video-obstacle", durationMs = 500L)
        val occupiedVideo = endTrimmed.addSourceClip(videoObstacle, "track-video", 2_400L)
        assertSame(occupiedVideo, occupiedVideo.trimClipEnd(video.id, 2_401L))
    }

    @Test
    fun clipSpeedRejectsValuesOutsideEditorRange() {
        assertThrows(IllegalArgumentException::class.java) {
            NleClip("slow", "source", "video", 0L, 0L, 1_000L, speed = 0.24f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NleClip("fast", "source", "video", 0L, 0L, 1_000L, speed = 4.01f)
        }
    }

    @Test
    fun trimsKeepOppositeTimelineEndpointAndEnforceOneHundredMilliseconds() {
        val source = mediaSource(durationMs = 2_000L)
        val project = nleProjectForSource(source).let {
            it.copy(clips = it.clips.map { clip -> clip.copy(speed = 2f) })
        }
        val clipId = project.clips.single().id

        val startTrimmed = project.trimClipStart(clipId, 200L)
        assertEquals(200L, startTrimmed.clip(clipId)?.timelineStartMs)
        assertEquals(400L, startTrimmed.clip(clipId)?.sourceStartMs)
        assertEquals(1_000L, startTrimmed.clip(clipId)?.timelineEndMs)

        val endTrimmed = project.trimClipEnd(clipId, 800L)
        assertEquals(0L, endTrimmed.clip(clipId)?.timelineStartMs)
        assertEquals(1_600L, endTrimmed.clip(clipId)?.sourceEndMs)
        assertEquals(800L, endTrimmed.clip(clipId)?.timelineEndMs)
        assertSame(project, project.trimClipStart(clipId, 901L))
        assertSame(project, project.trimClipEnd(clipId, 99L))

        val fractional = nleProjectForSource(mediaSource(durationMs = 1_000L)).let {
            it.copy(clips = it.clips.map { clip -> clip.copy(speed = 3f) })
        }
        val fractionalTrimmed = fractional.trimClipStart("clip-source", 101L)
        assertEquals(333L, fractionalTrimmed.clip("clip-source")?.timelineEndMs)
        assertEquals(232L, fractionalTrimmed.clip("clip-source")?.outputDurationMs)
        assertEquals(1_000f / 333f, requireNotNull(fractional.clip("clip-source")).timelineSpeed, 0f)
    }

    @Test
    fun trimCannotGrowIntoAnAdjacentClip() {
        val project = nleProjectForSource(mediaSource())
            .addSourceClip(mediaSource(id = "second"), "track-video", 1_000L)
        assertSame(project, project.trimClipEnd("clip-source", 1_001L))
    }

    @Test
    fun splitClipMapsThePlayheadToSourceTimeAndRejectsShortPieces() {
        val project = nleProjectForSource(mediaSource(durationMs = 2_000L)).let {
            it.copy(clips = it.clips.map { clip -> clip.copy(speed = 2f) })
        }
        val split = project.splitClipAt("clip-source", 400L)
        assertEquals(2, split.clips.size)
        val first = split.clips[0]
        val second = split.clips[1]
        assertEquals(0L, first.sourceStartMs)
        assertEquals(800L, first.sourceEndMs)
        assertEquals(400L, first.timelineEndMs)
        assertEquals(800L, second.sourceStartMs)
        assertEquals(2_000L, second.sourceEndMs)
        assertEquals(400L, second.timelineStartMs)
        assertNotEquals(first.id, second.id)
        assertSame(project, project.splitClipAt("clip-source", 50L))
        assertSame(project, project.splitClipAt("clip-source", 1_000L))
    }

    @Test
    fun splitClipSynchronizesLinkedAudioAndVideoAndPairsTheNewGroups() {
        val separated = nleProjectForSource(mediaSource(durationMs = 2_000L))
            .separateClipAudioVideo("clip-source")
        val originalGroupId = requireNotNull(separated.clips.first().linkGroupId)
        val split = separated.splitClipAt("clip-source", 500L)

        assertEquals(4, split.clips.size)
        for (trackId in listOf("track-video", split.tracks.last().id)) {
            val trackClips = split.clips.filter { it.trackId == trackId }.sortedBy { it.timelineStartMs }
            assertEquals(2, trackClips.size)
            assertEquals(500L, trackClips[0].timelineEndMs)
            assertEquals(500L, trackClips[1].timelineStartMs)
            assertEquals(500L, trackClips[0].sourceEndMs)
            assertEquals(500L, trackClips[1].sourceStartMs)
            assertEquals(originalGroupId, trackClips[0].linkGroupId)
            assertNotNull(trackClips[1].linkGroupId)
            assertNotEquals(originalGroupId, trackClips[1].linkGroupId)
        }
        assertEquals(2, split.clips.mapNotNull { it.linkGroupId }.distinct().size)
        val secondGroupId = requireNotNull(split.clips.first { it.timelineStartMs == 500L }.linkGroupId)
        assertEquals(2, split.clips.count { it.linkGroupId == secondGroupId })
    }

    @Test
    fun separateClipCreatesLinkedVideoOnlyAndAudioOnlyClips() {
        val project = nleProjectForSource(mediaSource())
        val separated = project.separateClipAudioVideo("clip-source")

        assertEquals(2, separated.tracks.size)
        assertEquals(NleTrackType.AUDIO, separated.tracks.last().type)
        assertEquals(2, separated.clips.size)
        val video = separated.clips.single { it.trackId == "track-video" }
        val audio = separated.clips.single { it.trackId == separated.tracks.last().id }
        assertTrue(video.videoEnabled)
        assertFalse(video.audioEnabled)
        assertFalse(audio.videoEnabled)
        assertTrue(audio.audioEnabled)
        assertEquals(video.timelineStartMs, audio.timelineStartMs)
        assertEquals(video.sourceStartMs, audio.sourceStartMs)
        assertEquals(video.sourceEndMs, audio.sourceEndMs)
        assertNotNull(video.linkGroupId)
        assertEquals(video.linkGroupId, audio.linkGroupId)
        assertSame(separated, separated.separateClipAudioVideo(video.id))
    }

    @Test
    fun duplicatePrefersOriginalEndButFallsBackToTrackTail() {
        val project = nleProjectForSource(mediaSource())
        val duplicated = project.duplicateClip("clip-source")
        assertEquals(1_000L, duplicated.clips.last().timelineStartMs)
        assertNotEquals("clip-source", duplicated.clips.last().id)

        val occupied = project.addSourceClip(mediaSource(id = "second"), "track-video", 1_000L)
        val appended = occupied.duplicateClip("clip-source")
        assertEquals(2_000L, appended.clips.last().timelineStartMs)
        assertEquals("source", appended.clips.last().sourceId)
    }

    @Test
    fun duplicateCopiesWholeLinkedGroupWithFreshGroupIdAndSafePlacement() {
        val separated = nleProjectForSource(mediaSource(durationMs = 2_000L))
            .separateClipAudioVideo("clip-source")
        val video = separated.clips.single { it.videoEnabled }
        val audio = separated.clips.single { it.audioEnabled }
        val audioTrackId = separated.tracks.last().id
        val originalGroupId = requireNotNull(video.linkGroupId)
        val offsetProject = separated.copy(
            clips = separated.clips.map {
                if (it.id == audio.id) it.copy(timelineStartMs = 100L) else it
            },
        )

        val duplicated = offsetProject.duplicateClip(video.id)
        assertEquals(4, duplicated.clips.size)
        assertEquals(2, duplicated.clips.count { it.linkGroupId == originalGroupId })
        val copiedGroupId = duplicated.clips.mapNotNull { it.linkGroupId }.distinct()
            .single { it != originalGroupId }
        val copies = duplicated.clips.filter { it.linkGroupId == copiedGroupId }
        assertEquals(2, copies.size)
        assertEquals(2_000L, copies.single { it.videoEnabled }.timelineStartMs)
        assertEquals(2_100L, copies.single { it.audioEnabled }.timelineStartMs)
        assertEquals("track-video", copies.single { it.videoEnabled }.trackId)
        assertEquals(audioTrackId, copies.single { it.audioEnabled }.trackId)

        val audioObstacle = mediaSource(id = "audio-obstacle", durationMs = 500L, hasVideo = false)
        val occupied = offsetProject.addSourceClip(audioObstacle, audioTrackId, 2_100L)
        val appended = occupied.duplicateClip(video.id)
        val appendedCopies = appended.clips.filter { it.linkGroupId != null && it.linkGroupId != originalGroupId }
        assertEquals(2, appendedCopies.size)
        assertEquals(2_500L, appendedCopies.single { it.videoEnabled }.timelineStartMs)
        assertEquals(2_600L, appendedCopies.single { it.audioEnabled }.timelineStartMs)
    }

    @Test
    fun deleteAndTrackControlsReturnOriginalProjectForMissingIds() {
        val project = nleProjectForSource(mediaSource())
        assertSame(project, project.deleteClip("missing"))
        assertTrue(project.deleteClip("clip-source").clips.isEmpty())

        val withAudio = project.addTrack(NleTrackType.AUDIO)
        val audioTrackId = withAudio.tracks.last().id
        assertNotEquals(project.tracks.single().id, audioTrackId)
        val muted = withAudio.toggleTrackMuted(audioTrackId)
        assertTrue(muted.track(audioTrackId)?.muted == true)
        assertFalse(muted.toggleTrackMuted(audioTrackId).track(audioTrackId)?.muted == true)
        val hidden = withAudio.toggleTrackHidden("track-video")
        assertTrue(hidden.track("track-video")?.hidden == true)
        assertFalse(hidden.toggleTrackHidden("track-video").track("track-video")?.hidden == true)
        assertSame(project, project.toggleTrackMuted("missing"))
        assertSame(project, project.toggleTrackHidden("missing"))
    }

    @Test
    fun splitEnablementUsesOutputDurationsForClipsAndLinkedGroups() {
        val project = nleProjectForSource(mediaSource(durationMs = 2_000L)).let {
            it.copy(clips = it.clips.map { clip -> clip.copy(speed = 2f) })
        }
        assertTrue(project.canSplitClipAt("clip-source", 400L))
        assertFalse(project.canSplitClipAt("clip-source", 50L))
        assertFalse(project.canSplitClipAt("clip-source", 1_000L))
        assertFalse(project.canSplitClipAt("missing", 400L))
        // A 4x clip lasts 250ms on the timeline; 25ms of output is below the 100ms minimum.
        val fast = nleProjectForSource(mediaSource(durationMs = 1_000L)).let {
            it.copy(clips = it.clips.map { clip -> clip.copy(speed = 4f) })
        }
        assertFalse(fast.canSplitClipAt("clip-source", 25L))
        assertTrue(fast.canSplitClipAt("clip-source", 100L))

        val separated = nleProjectForSource(mediaSource(durationMs = 2_000L))
            .separateClipAudioVideo("clip-source")
        val video = separated.clips.single { it.videoEnabled }
        val audio = separated.clips.single { it.audioEnabled }
        val offset = separated.copy(
            clips = separated.clips.map {
                if (it.id == audio.id) it.copy(timelineStartMs = 100L) else it
            },
        )
        assertTrue(offset.canSplitClipAt(video.id, 500L))
        assertFalse(offset.canSplitClipAt(video.id, 50L))
        // Every split candidate agrees with the actual split operation.
        assertEquals(
            offset != offset.splitClipAt(video.id, 500L),
            offset.canSplitClipAt(video.id, 500L),
        )
        assertEquals(
            offset != offset.splitClipAt(video.id, 50L),
            offset.canSplitClipAt(video.id, 50L),
        )
    }

    @Test
    fun selectedLinkGroupsMoveDeleteAndDuplicateAtomically() {
        val separated = nleProjectForSource(mediaSource(durationMs = 2_000L))
            .separateClipAudioVideo("clip-source")
        val video = separated.clips.single { it.videoEnabled }
        val audio = separated.clips.single { it.audioEnabled }

        assertEquals(setOf(video.id, audio.id), separated.expandClipSelection(setOf(video.id)))
        val moved = separated.moveClips(setOf(video.id), video.id, 500L)
        assertEquals(500L, moved.clip(video.id)?.timelineStartMs)
        assertEquals(500L, moved.clip(audio.id)?.timelineStartMs)

        val deleted = separated.deleteClips(setOf(video.id))
        assertTrue(deleted.clips.isEmpty())

        val duplicated = separated.duplicateClips(setOf(video.id))
        assertEquals(4, duplicated.clips.size)
        assertEquals(2, duplicated.clips.mapNotNull { it.linkGroupId }.distinct().size)
    }

    @Test
    fun batchSpeedRejectsAnyOverlapAndTrackDeletionUnlinksPartners() {
        val project = nleProjectForSource(mediaSource(durationMs = 1_000L))
            .addSourceClip(mediaSource(id = "second", durationMs = 1_000L), "track-video", 1_000L)
        assertEquals(500L, project.setClipsSpeed(setOf("clip-source"), 2f)
            .clip("clip-source")?.outputDurationMs)
        assertSame(project, project.setClipsSpeed(setOf("clip-source"), 0.5f))

        val separated = nleProjectForSource(mediaSource(durationMs = 2_000L))
            .separateClipAudioVideo("clip-source")
        val audioTrack = separated.tracks.single { it.type == NleTrackType.AUDIO }
        val removed = separated.deleteTrack(audioTrack.id)
        assertNull(removed.track(audioTrack.id))
        assertEquals(1, removed.clips.size)
        assertNull(removed.clips.single().linkGroupId)
        assertSame(separated, separated.renameTrack("track-video", "   "))
        assertEquals("Main", separated.renameTrack("track-video", "Main").track("track-video")?.name)
    }

    @Test
    fun batchSeparationReusesOneAudioTrackForNonOverlappingClips() {
        val project = nleProjectForSource(mediaSource(durationMs = 1_000L))
            .addSourceClip(mediaSource(id = "second", durationMs = 1_000L), "track-video", 1_000L)
        assertEquals("Video 2", project.addTrack(NleTrackType.VIDEO).tracks.last().name)
        val selected = project.clips.mapTo(mutableSetOf(), NleClip::id)
        val separated = project.separateClipsAudioVideo(selected)
        assertEquals(1, separated.tracks.count { it.type == NleTrackType.AUDIO })
        assertEquals(4, separated.clips.size)
        assertEquals(2, separated.clips.count { it.audioEnabled && !it.videoEnabled })
        assertEquals(2, separated.clips.count { it.videoEnabled && !it.audioEnabled })
    }

    @Test
    fun zoomRangeFitsWholeTimelineAndCapsTheWidestLayout() {
        val short = nleZoomRange(viewportWidthDp = 360f, durationMs = 10_000L)
        assertEquals(360f / 10_000f, short.min, 0.000001f)
        assertEquals(NLE_MAX_ZOOM_DP_PER_MS, short.max, 0.000001f)

        val long = nleZoomRange(viewportWidthDp = 360f, durationMs = 7_200_000L)
        assertEquals(360f / 7_200_000f, long.min, 0.0000001f)
        assertTrue(long.max * 7_200_000f <= NLE_MAX_CONTENT_WIDTH_DP + 1f)
        assertTrue(long.min < long.max)
    }

    private fun mediaSource(
        id: String = "source",
        durationMs: Long = 1_000L,
        width: Int = 640,
        height: Int = 360,
        hasVideo: Boolean = true,
        hasAudio: Boolean = true,
    ): NleMediaSource = NleMediaSource(
        id = id,
        name = "$id.mp4",
        uri = "content://volumen/$id",
        mime = "video/mp4",
        durationMs = durationMs,
        width = width,
        height = height,
        hasVideo = hasVideo,
        hasAudio = hasAudio,
    )
}
