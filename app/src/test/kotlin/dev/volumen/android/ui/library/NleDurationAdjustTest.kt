package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NleDurationAdjustTest {
    @Test
    fun trimMovesStartAndEndIntoTheSourceRange() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(videoClip("a", start = 0L, end = 5_000L)),
        )

        val startTrim = nlePlanDurationAdjust(
            project = project,
            clipId = "a",
            startMs = 1_000L,
            endMs = 5_000L,
            mode = NleDurationAdjustMode.TRIM,
            isGif = false,
        )
        assertTrue(startTrim.error, startTrim.valid)
        assertTrue(startTrim.changed)
        val startClip = startTrim.resultProject!!.clip("a")!!
        assertEquals(1_000L, startClip.timelineStartMs)
        assertEquals(5_000L, startClip.timelineEndMs)
        assertEquals(1_000L, startClip.sourceStartMs)
        assertEquals(5_000L, startClip.sourceEndMs)
        assertEquals(1f, startClip.speed, 0f)
        assertEquals(4_000L, startTrim.resultDurationMs)
        assertEquals(1f, startTrim.resultSpeed, 0f)

        val bothTrim = nlePlanDurationAdjust(
            project = project,
            clipId = "a",
            startMs = 1_000L,
            endMs = 4_000L,
            mode = NleDurationAdjustMode.TRIM,
            isGif = false,
        )
        assertTrue(bothTrim.error, bothTrim.valid)
        val bothClip = bothTrim.resultProject!!.clip("a")!!
        assertEquals(1_000L, bothClip.timelineStartMs)
        assertEquals(4_000L, bothClip.timelineEndMs)
        assertEquals(1_000L, bothClip.sourceStartMs)
        assertEquals(4_000L, bothClip.sourceEndMs)
        assertEquals(3_000L, bothTrim.resultDurationMs)
    }

    @Test
    fun trimAtNonUnitSpeedConvertsTimelineDeltaToSourceDelta() {
        // 4 s of source at 2× occupies 2 s on the timeline.
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(
                videoClip("a", start = 0L, end = 2_000L, sourceStart = 0L, sourceEnd = 4_000L, speed = 2f),
            ),
        )

        val plan = nlePlanDurationAdjust(
            project = project,
            clipId = "a",
            startMs = 500L,
            endMs = 1_500L,
            mode = NleDurationAdjustMode.TRIM,
            isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        val clip = plan.resultProject!!.clip("a")!!
        assertEquals(500L, clip.timelineStartMs)
        assertEquals(1_500L, clip.timelineEndMs)
        assertEquals(1_000L, clip.sourceStartMs)
        assertEquals(3_000L, clip.sourceEndMs)
        assertEquals(2f, clip.speed, 0f)
        assertEquals(1_000L, clip.outputDurationMs)
    }

    @Test
    fun trimCanExtendIntoUnusedSourceWhenItFits() {
        // Clip currently shows source 2–5 s at timeline 0–3 s, with 10 s of source available.
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(
                videoClip("a", start = 0L, end = 3_000L, sourceStart = 2_000L, sourceEnd = 5_000L),
            ),
        )

        val plan = nlePlanDurationAdjust(
            project = project,
            clipId = "a",
            startMs = 0L,
            endMs = 4_000L,
            mode = NleDurationAdjustMode.TRIM,
            isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        val clip = plan.resultProject!!.clip("a")!!
        assertEquals(2_000L, clip.sourceStartMs)
        assertEquals(6_000L, clip.sourceEndMs)
        assertEquals(4_000L, clip.outputDurationMs)
    }

    @Test
    fun trimRejectsInvalidRangesAndSourceBounds() {
        val project = videoProject(
            sourceDurationMs = 5_000L,
            clips = listOf(videoClip("a", start = 0L, end = 5_000L)),
        )

        val tooShort = nlePlanDurationAdjust(
            project, "a", 0L, 50L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertFalse(tooShort.valid)
        assertTrue(tooShort.error.orEmpty().contains("至少需要"))

        val negativeStart = nlePlanDurationAdjust(
            project, "a", -100L, 2_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertFalse(negativeStart.valid)
        assertTrue(negativeStart.error.orEmpty().contains("时间轴起点"))

        val pastSourceEnd = nlePlanDurationAdjust(
            project, "a", 0L, 6_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertFalse(pastSourceEnd.valid)
        assertTrue(pastSourceEnd.error.orEmpty().contains("终点超出源媒体范围"))

        // Timeline starts at 2 s but the source starts at 0, so there is no source before 0 to
        // extend into.
        val atSourceStart = videoProject(
            sourceDurationMs = 5_000L,
            clips = listOf(videoClip("a", start = 2_000L, end = 7_000L, sourceStart = 0L, sourceEnd = 5_000L)),
        )
        val beforeSourceStart = nlePlanDurationAdjust(
            atSourceStart, "a", 1_000L, 7_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertFalse(beforeSourceStart.valid)
        assertTrue(beforeSourceStart.error.orEmpty().contains("起点超出源媒体开头"))
    }

    @Test
    fun trimRejectsOverlapWithAnotherClipOnTheSameTrack() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(
                videoClip("a", start = 0L, end = 2_000L),
                videoClip("b", start = 3_000L, end = 5_000L),
            ),
        )

        val overlappingEnd = nlePlanDurationAdjust(
            project, "a", 0L, 3_500L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertFalse(overlappingEnd.valid)
        assertTrue(overlappingEnd.error.orEmpty().contains("重叠"))

        // Extending into the gap is fine; only real overlaps are rejected.
        val intoGap = nlePlanDurationAdjust(
            project, "a", 0L, 2_500L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(intoGap.error, intoGap.valid)
        assertEquals(2_500L, intoGap.resultProject!!.clip("a")!!.timelineEndMs)
    }

    @Test
    fun trimKeepsLinkedVideoAndAudioGroupInSync() {
        val source = source(durationMs = 10_000L)
        val project = nleProjectForSourceWithAudio(source)
        val video = project.clips.single { it.videoEnabled }
        val audio = project.clips.single { it.audioEnabled }

        val plan = nlePlanDurationAdjust(
            project, video.id, 1_000L, 4_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        val updated = plan.resultProject!!
        for (memberId in listOf(video.id, audio.id)) {
            val member = updated.clip(memberId)!!
            assertEquals(memberId, 1_000L, member.timelineStartMs)
            assertEquals(memberId, 4_000L, member.timelineEndMs)
            assertEquals(memberId, 1_000L, member.sourceStartMs)
            assertEquals(memberId, 4_000L, member.sourceEndMs)
        }
    }

    @Test
    fun trimRejectsLinkedGroupWithDifferentSourceRanges() {
        val source = source(durationMs = 10_000L)
        val base = nleProjectForSourceWithAudio(source)
        val video = base.clips.single { it.videoEnabled }
        val audio = base.clips.single { it.audioEnabled }
        val mismatched = base.copy(
            clips = base.clips.map {
                if (it.id == audio.id) it.copy(sourceEndMs = 4_000L) else it
            },
        )

        val plan = nlePlanDurationAdjust(
            mismatched, video.id, 0L, 4_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertFalse(plan.valid)
        assertTrue(plan.error.orEmpty().contains("未共享源区间"))
    }

    @Test
    fun speedModeKeepsSourceRangeAndComputesSpeedFromTargetDuration() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(videoClip("a", start = 0L, end = 5_000L)),
        )

        val faster = nlePlanDurationAdjust(
            project, "a", 0L, 2_500L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertTrue(faster.error, faster.valid)
        assertTrue(faster.changed)
        val fastClip = faster.resultProject!!.clip("a")!!
        assertEquals(0L, fastClip.timelineStartMs)
        assertEquals(2_500L, fastClip.timelineEndMs)
        assertEquals(0L, fastClip.sourceStartMs)
        assertEquals(5_000L, fastClip.sourceEndMs)
        assertEquals(2f, fastClip.speed, 0.0001f)
        assertEquals(2_500L, faster.resultDurationMs)
        assertEquals(2f, faster.resultSpeed, 0.0001f)

        val slower = nlePlanDurationAdjust(
            project, "a", 0L, 10_000L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertTrue(slower.error, slower.valid)
        val slowClip = slower.resultProject!!.clip("a")!!
        assertEquals(0L, slowClip.timelineStartMs)
        assertEquals(10_000L, slowClip.timelineEndMs)
        assertEquals(0L, slowClip.sourceStartMs)
        assertEquals(5_000L, slowClip.sourceEndMs)
        assertEquals(0.5f, slowClip.speed, 0.0001f)
    }

    @Test
    fun speedModeMovesTimelineStartAndScalesKeyframes() {
        val clip = videoClip(
            "a",
            start = 1_000L,
            end = 6_000L,
            sourceStart = 0L,
            sourceEnd = 5_000L,
        ).copy(
            keyframes = listOf(
                NleClipKeyframe(0L, NleTransform(0f, 0f, 0.5f, 0.5f)),
                NleClipKeyframe(2_000L, NleTransform(0.2f, 0.2f, 0.5f, 0.5f)),
            ),
        )
        val project = videoProject(sourceDurationMs = 10_000L, clips = listOf(clip))

        val plan = nlePlanDurationAdjust(
            project, "a", 2_000L, 4_000L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        val updated = plan.resultProject!!.clip("a")!!
        assertEquals(2_000L, updated.timelineStartMs)
        assertEquals(4_000L, updated.timelineEndMs)
        assertEquals(0L, updated.sourceStartMs)
        assertEquals(5_000L, updated.sourceEndMs)
        assertEquals(2.5f, updated.speed, 0.0001f)
        assertEquals(listOf(0L, 800L), updated.keyframes.map { it.timeMs })
    }

    @Test
    fun speedModeRejectsSpeedsOutsideTheSupportedRange() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(videoClip("a", start = 0L, end = 5_000L)),
        )

        // 5 s of source in 1 s needs 5×.
        val tooFast = nlePlanDurationAdjust(
            project, "a", 0L, 1_000L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertFalse(tooFast.valid)
        assertTrue(tooFast.error.orEmpty().contains("超出 0.25× – 4×"))

        // 5 s of source in 21 s needs ~0.24×.
        val tooSlow = nlePlanDurationAdjust(
            project, "a", 0L, 21_000L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertFalse(tooSlow.valid)
        assertTrue(tooSlow.error.orEmpty().contains("超出 0.25× – 4×"))

        // Exactly 0.25× and 4× are accepted.
        assertTrue(
            nlePlanDurationAdjust(
                project, "a", 0L, 20_000L, NleDurationAdjustMode.SPEED, isGif = false,
            ).valid,
        )
        assertTrue(
            nlePlanDurationAdjust(
                project, "a", 0L, 1_250L, NleDurationAdjustMode.SPEED, isGif = false,
            ).valid,
        )
    }

    @Test
    fun speedModeRejectsOverlapAndNegativeStart() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(
                videoClip("a", start = 0L, end = 2_000L),
                videoClip("b", start = 3_000L, end = 5_000L),
            ),
        )

        // Slowing clip A to fill 0–3.5 s runs into clip B at 3 s.
        val overlap = nlePlanDurationAdjust(
            project, "a", 0L, 3_500L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertFalse(overlap.valid)
        assertTrue(overlap.error.orEmpty().contains("重叠"))

        val negativeStart = nlePlanDurationAdjust(
            project, "a", -500L, 1_500L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertFalse(negativeStart.valid)
        assertTrue(negativeStart.error.orEmpty().contains("时间轴起点"))
    }

    @Test
    fun speedModeKeepsLinkedVideoAndAudioInSync() {
        val source = source(durationMs = 10_000L)
        val project = nleProjectForSourceWithAudio(source)
        val video = project.clips.single { it.videoEnabled }
        val audio = project.clips.single { it.audioEnabled }

        val plan = nlePlanDurationAdjust(
            project, video.id, 1_000L, 3_500L, NleDurationAdjustMode.SPEED, isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        val updated = plan.resultProject!!
        for (memberId in listOf(video.id, audio.id)) {
            val member = updated.clip(memberId)!!
            assertEquals(memberId, 1_000L, member.timelineStartMs)
            assertEquals(memberId, 3_500L, member.timelineEndMs)
            assertEquals(memberId, 0L, member.sourceStartMs)
            assertEquals(memberId, 10_000L, member.sourceEndMs)
            assertEquals(memberId, 4f, member.speed, 0.0001f)
        }
    }

    @Test
    fun unchangedTargetIsAValidNoOpForBothModes() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(videoClip("a", start = 1_000L, end = 4_000L, sourceStart = 1_000L, sourceEnd = 4_000L)),
        )

        for (mode in NleDurationAdjustMode.entries) {
            val plan = nlePlanDurationAdjust(
                project, "a", 1_000L, 4_000L, mode, isGif = false,
            )
            assertTrue("$mode: ${plan.error}", plan.valid)
            assertFalse("$mode should be unchanged", plan.changed)
            assertNull(plan.resultProject)
            assertEquals(
                NleDurationAdjustResult.Unchanged,
                nleApplyDurationAdjust(project, "a", 1_000L, 4_000L, mode, isGif = false),
            )
        }
    }

    @Test
    fun applyReturnsUpdatedProjectOrRejectionMessage() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(videoClip("a", start = 0L, end = 5_000L)),
        )

        val updated = nleApplyDurationAdjust(
            project, "a", 1_000L, 3_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(updated is NleDurationAdjustResult.Updated)
        val updatedProject = (updated as NleDurationAdjustResult.Updated).project
        assertEquals(1_000L, updatedProject.clip("a")!!.timelineStartMs)
        assertEquals(3_000L, updatedProject.clip("a")!!.timelineEndMs)

        val rejected = nleApplyDurationAdjust(
            project, "a", 0L, 10L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(rejected is NleDurationAdjustResult.Rejected)
        assertNotNull((rejected as NleDurationAdjustResult.Rejected).message)

        val missing = nleApplyDurationAdjust(
            project, "missing", 0L, 1_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(missing is NleDurationAdjustResult.Rejected)
    }

    @Test
    fun gifSupportsTrimOnlyAndCompactsTimeline() {
        val source = source(durationMs = 5_000L)
        val gifProject = NleProject(
            sources = listOf(source),
            tracks = listOf(NleTrack("track-video", NleTrackType.VIDEO, "Video")),
            clips = listOf(
                videoClip(
                    "gif-clip",
                    start = 0L,
                    end = 2_000L,
                    sourceStart = 1_000L,
                    sourceEnd = 3_000L,
                ),
            ),
        )

        val trimmed = nlePlanDurationAdjust(
            gifProject, "gif-clip", 500L, 2_500L, NleDurationAdjustMode.TRIM, isGif = true,
        )
        assertTrue(trimmed.error, trimmed.valid)
        val trimmedClip = trimmed.resultProject!!.clip("gif-clip")!!
        assertEquals(500L, trimmedClip.sourceStartMs)
        assertEquals(2_500L, trimmedClip.sourceEndMs)
        assertEquals(0L, trimmedClip.timelineStartMs)
        assertEquals(2_000L, trimmedClip.timelineEndMs)
        assertEquals(2_000L, trimmed.resultDurationMs)

        val speedMode = nlePlanDurationAdjust(
            gifProject, "gif-clip", 0L, 1_000L, NleDurationAdjustMode.SPEED, isGif = true,
        )
        assertFalse(speedMode.valid)
        assertTrue(speedMode.error.orEmpty().contains("GIF 仅支持裁切"))

        val pastSource = nlePlanDurationAdjust(
            gifProject, "gif-clip", 0L, 6_000L, NleDurationAdjustMode.TRIM, isGif = true,
        )
        assertFalse(pastSource.valid)
        assertTrue(pastSource.error.orEmpty().contains("源区间"))

        val tooShort = nlePlanDurationAdjust(
            gifProject, "gif-clip", 1_000L, 1_050L, NleDurationAdjustMode.TRIM, isGif = true,
        )
        assertFalse(tooShort.valid)
        assertTrue(tooShort.error.orEmpty().contains("至少需要"))

        val unchanged = nlePlanDurationAdjust(
            gifProject, "gif-clip", 1_000L, 3_000L, NleDurationAdjustMode.TRIM, isGif = true,
        )
        assertTrue(unchanged.valid)
        assertFalse(unchanged.changed)
    }

    @Test
    fun gifTrimUsesSourceSpeedForMinimumDuration() {
        val source = source(durationMs = 5_000L)
        val gifProject = NleProject(
            sources = listOf(source),
            tracks = listOf(NleTrack("track-video", NleTrackType.VIDEO, "Video")),
            clips = listOf(
                videoClip(
                    "gif-clip",
                    start = 0L,
                    end = 2_000L,
                    sourceStart = 0L,
                    sourceEnd = 4_000L,
                    speed = 2f,
                ),
            ),
        )

        // 150 ms of source at 2× is only 75 ms on the timeline.
        val tooShort = nlePlanDurationAdjust(
            gifProject, "gif-clip", 0L, 150L, NleDurationAdjustMode.TRIM, isGif = true,
        )
        assertFalse(tooShort.valid)
        assertTrue(tooShort.error.orEmpty().contains("至少需要"))

        val valid = nlePlanDurationAdjust(
            gifProject, "gif-clip", 0L, 500L, NleDurationAdjustMode.TRIM, isGif = true,
        )
        assertTrue(valid.error, valid.valid)
        assertEquals(250L, valid.resultDurationMs)
    }

    @Test
    fun trimFromPlayheadInsideClipIsValid() {
        val source = source(durationMs = 10_000L)
        val track = NleTrack("track-video", NleTrackType.VIDEO, "Video")
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = listOf(
                videoClip("clip-a", start = 0L, end = 2_000L),
                videoClip("clip-b", start = 3_000L, end = 6_000L, sourceStart = 3_000L, sourceEnd = 6_000L),
                videoClip("clip-c", start = 7_000L, end = 9_000L),
            ),
        )
        val plan = nlePlanDurationAdjust(
            project, "clip-b", 4_500L, 6_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        assertTrue(plan.changed)
        assertEquals(1_500L, plan.resultDurationMs)
        val updated = plan.resultProject!!.clip("clip-b")!!
        assertEquals(4_500L, updated.timelineStartMs)
        assertEquals(6_000L, updated.timelineEndMs)
        assertEquals(4_500L, updated.sourceStartMs)
        assertEquals(6_000L, updated.sourceEndMs)
    }

    @Test
    fun trimCanMoveAWholeClipEarlierThanItsOldStart() {
        // Clip placed at 5–8 s showing source 5–8 s; moving it to 0–4 s shows source 0–4 s.
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(
                videoClip("a", start = 5_000L, end = 8_000L, sourceStart = 5_000L, sourceEnd = 8_000L),
            ),
        )

        val plan = nlePlanDurationAdjust(
            project, "a", 0L, 4_000L, NleDurationAdjustMode.TRIM, isGif = false,
        )
        assertTrue(plan.error, plan.valid)
        val updated = plan.resultProject!!.clip("a")!!
        assertEquals(0L, updated.timelineStartMs)
        assertEquals(4_000L, updated.timelineEndMs)
        assertEquals(0L, updated.sourceStartMs)
        assertEquals(4_000L, updated.sourceEndMs)
        assertEquals(4_000L, plan.resultDurationMs)
    }

    @Test
    fun alignTargetsUseNearestSameTrackClipsAndPlayhead() {
        val project = videoProject(
            sourceDurationMs = 10_000L,
            clips = listOf(
                videoClip("a", start = 0L, end = 1_000L),
                videoClip("b", start = 2_000L, end = 4_000L),
                videoClip("c", start = 5_000L, end = 7_000L),
            ),
        )

        val targets = nleDurationAlignTargets(project, "b", playheadMs = 2_500L)
        assertEquals(2_500L, targets.playheadMs)
        assertEquals(0L, targets.timelineStartMs)
        assertEquals(1_000L, targets.previousClipEndMs)
        assertEquals(5_000L, targets.nextClipStartMs)

        val first = nleDurationAlignTargets(project, "a", playheadMs = 200L)
        assertNull(first.previousClipEndMs)
        assertEquals(2_000L, first.nextClipStartMs)

        val last = nleDurationAlignTargets(project, "c", playheadMs = 6_000L)
        assertEquals(4_000L, last.previousClipEndMs)
        assertNull(last.nextClipStartMs)

        // Clips on other tracks are not alignment anchors.
        val audioTrackProject = project.copy(
            tracks = project.tracks + NleTrack("track-audio", NleTrackType.AUDIO, "Audio"),
            clips = project.clips + NleClip(
                id = "audio",
                sourceId = "source",
                trackId = "track-audio",
                timelineStartMs = 1_200L,
                sourceStartMs = 0L,
                sourceEndMs = 1_000L,
                videoEnabled = false,
                audioEnabled = true,
            ),
        )
        val isolated = nleDurationAlignTargets(audioTrackProject, "b", playheadMs = 2_500L)
        assertEquals(1_000L, isolated.previousClipEndMs)
        assertEquals(5_000L, isolated.nextClipStartMs)
    }

    private fun source(
        id: String = "source",
        durationMs: Long = 10_000L,
        hasVideo: Boolean = true,
        hasAudio: Boolean = true,
    ): NleMediaSource = NleMediaSource(
        id = id,
        name = "$id.mp4",
        uri = "content://volumen/$id",
        mime = "video/mp4",
        durationMs = durationMs,
        width = 640,
        height = 360,
        hasVideo = hasVideo,
        hasAudio = hasAudio,
    )

    private fun videoProject(
        sourceDurationMs: Long,
        clips: List<NleClip>,
    ): NleProject = NleProject(
        sources = listOf(source(durationMs = sourceDurationMs)),
        tracks = listOf(NleTrack("track-video", NleTrackType.VIDEO, "Video")),
        clips = clips,
    )

    private fun videoClip(
        id: String,
        start: Long,
        end: Long,
        sourceStart: Long = 0L,
        sourceEnd: Long = end - start,
        speed: Float = 1f,
        trackId: String = "track-video",
    ): NleClip = NleClip(
        id = id,
        sourceId = "source",
        trackId = trackId,
        timelineStartMs = start,
        sourceStartMs = sourceStart,
        sourceEndMs = sourceEnd,
        speed = speed,
        videoEnabled = true,
        audioEnabled = false,
    )
}
