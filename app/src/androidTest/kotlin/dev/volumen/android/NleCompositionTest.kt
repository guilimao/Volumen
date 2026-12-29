@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.Size
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NleCompositionTest {
    @Test
    fun buildsOrderedSequencesWithGapsClippingSpeedFlagsPresentationAndCanvasEffect() {
        val source = mediaSource()
        val audioTrack = NleTrack("audio", NleTrackType.AUDIO, "Audio")
        val videoTrack = NleTrack("video", NleTrackType.VIDEO, "Video")
        val hiddenTrack = NleTrack("hidden", NleTrackType.VIDEO, "Hidden", hidden = true)
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(audioTrack, videoTrack, hiddenTrack),
            clips = listOf(
                NleClip("late", source.id, videoTrack.id, 2_500L, 1_000L, 3_000L, speed = 2f, audioEnabled = false),
                NleClip(
                    "audio",
                    source.id,
                    audioTrack.id,
                    500L,
                    500L,
                    1_500L,
                    videoEnabled = false,
                    audioEnabled = true,
                ),
                NleClip("early", source.id, videoTrack.id, 0L, 0L, 1_000L),
                NleClip("hidden", source.id, hiddenTrack.id, 0L, 0L, 1_000L),
            ),
            width = 128,
            height = 72,
        )
        val canvas = MediaCanvasItem(
            id = "canvas",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 1_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.2f,
            height = 0.2f,
        )

        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
            canvasItems = listOf(canvas),
        )

        assertEquals(2, composition.sequences.size)
        assertEquals(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL, composition.hdrMode)
        val audioSequence = composition.sequences[0]
        val videoSequence = composition.sequences[1]
        assertEquals(setOf(C.TRACK_TYPE_AUDIO), audioSequence.trackTypes)
        assertEquals(setOf(C.TRACK_TYPE_VIDEO), videoSequence.trackTypes)
        assertEquals(2, audioSequence.editedMediaItems.size)
        assertGap(audioSequence.editedMediaItems[0], 500_000L)
        val audioItem = audioSequence.editedMediaItems[1]
        assertEquals(500L, audioItem.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(1_500L, audioItem.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(10_000_000L, audioItem.durationUs)
        assertTrue(audioItem.removeVideo)
        assertFalse(audioItem.removeAudio)
        assertTrue(audioItem.effects.videoEffects.isEmpty())

        assertEquals(3, videoSequence.editedMediaItems.size)
        val early = videoSequence.editedMediaItems[0]
        assertEquals(0L, early.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(1_000L, early.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(10_000_000L, early.durationUs)
        assertFalse(early.removeVideo)
        assertTrue(early.removeAudio)
        assertTrue(early.effects.videoEffects.isEmpty())
        assertGap(videoSequence.editedMediaItems[1], 1_500_000L)
        val late = videoSequence.editedMediaItems[2]
        assertEquals(1_000L, late.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(3_000L, late.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(10_000_000L, late.durationUs)
        assertFalse(late.removeVideo)
        assertTrue(late.removeAudio)
        assertEquals(2f, requireNotNull(late.speedProvider).getSpeed(0L), 0f)
        assertEquals(C.TIME_UNSET, requireNotNull(late.speedProvider).getNextSpeedChangeTimeUs(0L))
        assertEquals(1_000_000L, late.getPresentationDurationUs())
        assertEquals(60, late.frameRate)
        assertTrue(late.effects.videoEffects.isEmpty())
        assertEquals(3, composition.effects.videoEffects.size)
        val presentation = composition.effects.videoEffects[0] as Presentation
        assertTrue(composition.effects.videoEffects[1] is NleVideoTransformEffect)
        assertTrue(composition.effects.videoEffects[2] is OverlayEffect)
        val outputSize = presentation.configure(16, 16)
        assertEquals(128, outputSize.width)
        assertEquals(72, outputSize.height)
    }

    @Test
    fun reversedVideoUsesPreparedFileAndZeroBasedRange() {
        val source = mediaSource()
        val track = NleTrack("video", NleTrackType.VIDEO, "Video")
        val clip = NleClip(
            id = "reversed",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0L,
            sourceStartMs = 1_000L,
            sourceEndMs = 3_000L,
            reversed = true,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = listOf(clip),
            width = 128,
            height = 72,
        )
        val reversedUri = Uri.parse("file:///cache/reversed.mp4")
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
            reversedVideoUris = mapOf(clip.id to reversedUri),
        )
        val item = composition.sequences.single().editedMediaItems.single()
        assertEquals(reversedUri, item.mediaItem.localConfiguration?.uri)
        assertEquals(0L, item.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(2_000L, item.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(2_000_000L, item.durationUs)
    }

    @Test
    fun reversedAudioWithoutPreparedFilePlaysForwardWithMixAndPitch() {
        val source = mediaSource().copy(channelCount = 1)
        val track = NleTrack("audio", NleTrackType.AUDIO, "Audio")
        val clip = NleClip(
            id = "audio",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 2_000L,
            videoEnabled = false,
            audioEnabled = true,
            reversed = true,
            pitch = 1.5f,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(
                NleTrack("video", NleTrackType.VIDEO, "Video"),
                track,
            ),
            clips = listOf(
                NleClip("video-clip", source.id, "video", 0L, 0L, 2_000L),
                clip,
            ),
            width = 128,
            height = 72,
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
        )
        val audioItem = composition.sequences.first { C.TRACK_TYPE_AUDIO in it.trackTypes }
            .editedMediaItems.single()
        val processors = audioItem.effects.audioProcessors
        // ReversingAudioProcessor must never be used inside Transformer's AudioGraph; reversed
        // audio is prepared as a file. Until that file exists the preview plays the clip forward.
        assertTrue(processors.none { it is ReversingAudioProcessor })
        assertTrue(processors[0] is ChannelMixingAudioProcessor)
        assertTrue(processors[1] is SonicAudioProcessor)
        // Video items never receive audio processors.
        val videoItem = composition.sequences.first { C.TRACK_TYPE_VIDEO in it.trackTypes }
            .editedMediaItems.single()
        assertTrue(videoItem.effects.audioProcessors.isEmpty())
    }

    @Test
    fun preparedReversedAudioFileReplacesBufferingProcessor() {
        val source = mediaSource().copy(channelCount = 2)
        val track = NleTrack("audio", NleTrackType.AUDIO, "Audio")
        val clip = NleClip(
            id = "audio",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0L,
            sourceStartMs = 500L,
            sourceEndMs = 2_500L,
            videoEnabled = false,
            audioEnabled = true,
            reversed = true,
            pitch = 1.5f,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(
                NleTrack("video", NleTrackType.VIDEO, "Video"),
                track,
            ),
            clips = listOf(
                NleClip("video-clip", source.id, "video", 0L, 0L, 2_000L),
                clip,
            ),
            width = 128,
            height = 72,
        )
        val reversedUri = Uri.parse("file:///cache/reversed.m4a")
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
            reversedAudioUris = mapOf(clip.id to reversedUri),
        )
        val audioItem = composition.sequences.first { C.TRACK_TYPE_AUDIO in it.trackTypes }
            .editedMediaItems.single()
        assertEquals(reversedUri, audioItem.mediaItem.localConfiguration?.uri)
        assertEquals(0L, audioItem.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(2_000L, audioItem.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(2_000_000L, audioItem.durationUs)
        val processors = audioItem.effects.audioProcessors
        assertTrue(processors.none { it is ReversingAudioProcessor })
        assertTrue(processors.single() is SonicAudioProcessor)
    }

    @Test
    fun singleVideoTransformEffectMapsBaseAndKeyframedRectangles() {
        val source = mediaSource().copy(width = 128, height = 72, durationMs = 2_000L)
        val track = NleTrack("video", NleTrackType.VIDEO, "Video")
        val clip = NleClip(
            id = "clip",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 2_000L,
        ).upsertVideoKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
            .upsertVideoKeyframe(2_000L, NleTransform(0f, 0f, 0.5f, 0.5f))
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = listOf(clip),
            width = 128,
            height = 72,
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
        )
        val effect = composition.effects.videoEffects
            .filterIsInstance<NleVideoTransformEffect>()
            .single()
        effect.configure(128, 72)
        val start = FloatArray(9)
        effect.getMatrix(0L).getValues(start)
        assertEquals(1f, start[0], 0.001f)
        assertEquals(1f, start[4], 0.001f)
        assertEquals(0f, start[2], 0.001f)
        assertEquals(0f, start[5], 0.001f)

        // Halfway through the clip smoothstep reaches 0.5: target becomes 0.75 at the top-left.
        val middle = FloatArray(9)
        effect.getMatrix(1_000_000L).getValues(middle)
        assertEquals(0.75f, middle[0], 0.001f)
        assertEquals(0.75f, middle[4], 0.001f)
        assertEquals(-0.25f, middle[2], 0.001f)
        assertEquals(0.25f, middle[5], 0.001f)
    }

    @Test
    fun multiTrackCompositorAnimatesOverlayTransform() {
        val source = mediaSource().copy(width = 128, height = 72, durationMs = 2_000L)
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(
                NleTrack("background", NleTrackType.VIDEO, "Video 1"),
                NleTrack("overlay", NleTrackType.VIDEO, "Video 2"),
            ),
            clips = listOf(
                NleClip("base", source.id, "background", 0L, 0L, 2_000L),
                NleClip("overlay", source.id, "overlay", 0L, 0L, 2_000L)
                    .upsertVideoKeyframe(0L, NleTransform(0f, 0f, 1f, 1f))
                    .upsertVideoKeyframe(2_000L, NleTransform(0f, 0f, 0.5f, 0.5f)),
            ),
            width = 128,
            height = 72,
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
        )
        val settings = composition.videoCompositorSettings as NleVideoCompositorSettings
        // Sequence 0 = background, 1 = overlay.
        val start = settings.getOverlaySettings(1, 0L)
        assertEquals(1f, start.scale.first, 0.001f)
        assertEquals(0f, start.overlayFrameAnchor.first, 0.001f)
        assertEquals(0f, start.overlayFrameAnchor.second, 0.001f)
        assertEquals(0f, start.backgroundFrameAnchor.first, 0.001f)
        assertEquals(0f, start.backgroundFrameAnchor.second, 0.001f)
        val middle = settings.getOverlaySettings(1, 1_000_000L)
        assertEquals(0.75f, middle.scale.first, 0.001f)
        assertEquals(0.75f, middle.scale.second, 0.001f)
        // Center (0.375, 0.375) in top-left normalized coordinates -> NDC (-0.25, 0.25).
        assertEquals(-0.25f, middle.backgroundFrameAnchor.first, 0.001f)
        assertEquals(0.25f, middle.backgroundFrameAnchor.second, 0.001f)
    }

    @Test
    fun fractionalSpeedUsesRoundedTimelineSpeedAndFrameRateCap() {
        val source = mediaSource().copy(durationMs = 1_000L)
        val project = nleProjectForSource(source).let {
            it.copy(clips = it.clips.map { clip -> clip.copy(speed = 3f) })
        }
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
            maximumFrameRate = 30,
        )
        val item = composition.sequences.single().editedMediaItems.single()
        assertEquals(333L, project.clips.single().outputDurationMs)
        assertEquals(1_000f / 333f, requireNotNull(item.speedProvider).getSpeed(0L), 0f)
        assertEquals(333_000.0, item.getPresentationDurationUs().toDouble(), 1.0)
        assertEquals(30, item.frameRate)
    }

    @Test
    fun nonStereoAudioIsMixedToStereoAndKeepsCompositionPresentation() {
        val source = mediaSource().copy(channelCount = 1)
        val project = nleProjectForSourceWithAudio(source)
        val uris = mapOf(source.id to Uri.parse(source.uri))
        val composition = NleCompositionBuilder.build(project, uris)
        assertEquals(2, composition.sequences.size)
        val videoItem = composition.sequences[0].editedMediaItems.single()
        assertTrue(videoItem.effects.audioProcessors.isEmpty())
        assertTrue(videoItem.effects.videoEffects.isEmpty())
        assertTrue(videoItem.removeAudio)
        val audioItem = composition.sequences[1].editedMediaItems.single()
        assertTrue(audioItem.effects.audioProcessors.single() is ChannelMixingAudioProcessor)
        assertTrue(audioItem.removeVideo)
        val presentation = composition.effects.videoEffects.first() as Presentation
        assertTrue(composition.effects.videoEffects[1] is NleVideoTransformEffect)
        val outputSize = presentation.configure(16, 16)
        assertEquals(64, outputSize.width)
        assertEquals(64, outputSize.height)

        val stereo = NleCompositionBuilder.build(
            project.copy(sources = listOf(source.copy(channelCount = 2))),
            uris,
        ).sequences[1].editedMediaItems.single()
        assertTrue(stereo.effects.audioProcessors.isEmpty())

        val mutedAudioTrackId = project.tracks.single { it.type == NleTrackType.AUDIO }.id
        val muted = NleCompositionBuilder.build(project.toggleTrackMuted(mutedAudioTrackId), uris)
        val mutedSequence = muted.sequences.single()
        assertEquals(setOf(C.TRACK_TYPE_VIDEO), mutedSequence.trackTypes)
        val mutedItem = mutedSequence.editedMediaItems.single()
        assertTrue(mutedItem.effects.audioProcessors.isEmpty())
        assertTrue(mutedItem.removeAudio)
    }

    @Test
    fun firstSequenceIsPaddedToProjectDurationWhenCanvasExtendsTheEdit() {
        val source = mediaSource()
        val visibleTrack = NleTrack("video", NleTrackType.VIDEO, "Video")
        val hiddenTrack = NleTrack("hidden", NleTrackType.VIDEO, "Hidden", hidden = true)
        val audioTrack = NleTrack("audio", NleTrackType.AUDIO, "Audio")
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(hiddenTrack, audioTrack, visibleTrack),
            clips = listOf(
                NleClip("hidden", source.id, hiddenTrack.id, 0L, 0L, 10_000L),
                NleClip(
                    "audio",
                    source.id,
                    audioTrack.id,
                    0L,
                    0L,
                    1_000L,
                    videoEnabled = false,
                    audioEnabled = true,
                ),
                NleClip("visible", source.id, visibleTrack.id, 0L, 0L, 1_000L),
            ),
            canvasItems = listOf(canvasItem("canvas").copy(endMs = 3_000L)),
        )
        assertEquals(3_000L, project.durationMs)
        val composition = NleCompositionBuilder.build(project, mapOf(source.id to Uri.parse(source.uri)))
        assertEquals(2, composition.sequences.size)
        assertEquals(1, composition.sequences[0].editedMediaItems.size)
        assertEquals(2, composition.sequences[1].editedMediaItems.size)
        assertGap(composition.sequences[1].editedMediaItems[1], 2_000_000L)
    }

    @Test
    fun mutedVideoTrackStillExportsVideoAndHiddenVideoTrackIsSkipped() {
        val source = mediaSource()
        val project = nleProjectForSource(source)
        val muted = NleCompositionBuilder.build(
            project = project.toggleTrackMuted("track-video"),
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
        )
        val item = muted.sequences.single().editedMediaItems.single()
        assertFalse(item.removeVideo)
        assertTrue(item.removeAudio)
        assertEquals(setOf(C.TRACK_TYPE_VIDEO), muted.sequences.single().trackTypes)

        val withAudio = nleProjectForSourceWithAudio(source)
        val audioTrackId = withAudio.tracks.single { it.type == NleTrackType.AUDIO }.id
        val mutedAudio = NleCompositionBuilder.build(
            project = withAudio.toggleTrackMuted(audioTrackId),
            sourceUris = mapOf(source.id to Uri.parse(source.uri)),
        )
        assertEquals(1, mutedAudio.sequences.size)
        assertEquals(setOf(C.TRACK_TYPE_VIDEO), mutedAudio.sequences.single().trackTypes)

        val hidden = project.toggleTrackHidden("track-video")
        assertThrows(IllegalArgumentException::class.java) {
            NleCompositionBuilder.build(hidden, mapOf(source.id to Uri.parse(source.uri)))
        }
    }

    @Test
    fun videoTrackAlwaysUsesOnlyVideoTrackType() {
        val source = mediaSource()
        val uris = mapOf(source.id to Uri.parse(source.uri))
        val sourceWithoutAudio = nleProjectForSource(source.copy(hasAudio = false))
        val split = nleProjectForSourceWithAudio(source)
        for (project in listOf(sourceWithoutAudio, split)) {
            val composition = NleCompositionBuilder.build(project, uris)
            val videoSequence = composition.sequences.first { C.TRACK_TYPE_VIDEO in it.trackTypes }
            assertEquals(setOf(C.TRACK_TYPE_VIDEO), videoSequence.trackTypes)
            assertTrue(videoSequence.editedMediaItems.single().removeAudio)
            assertEquals(
                project.clips.any { it.audioEnabled },
                composition.sequences.any { it.trackTypes == setOf(C.TRACK_TYPE_AUDIO) },
            )
        }
    }

    @Test
    fun projectCanvasItemsAreUsedByDefaultAndCanBeOverridden() {
        val source = mediaSource()
        val canvas = canvasItem("project-canvas")
        val project = nleProjectForSource(source).copy(canvasItems = listOf(canvas))
        val uris = mapOf(source.id to Uri.parse(source.uri))
        val defaultComposition = NleCompositionBuilder.build(project, uris)
        assertEquals(3, defaultComposition.effects.videoEffects.size)
        assertTrue(defaultComposition.effects.videoEffects[0] is Presentation)
        assertTrue(defaultComposition.effects.videoEffects[1] is NleVideoTransformEffect)
        assertTrue(defaultComposition.effects.videoEffects[2] is OverlayEffect)

        val emptyComposition = NleCompositionBuilder.build(project, uris, canvasItems = emptyList())
        assertEquals(2, emptyComposition.effects.videoEffects.size)
        assertTrue(emptyComposition.effects.videoEffects[0] is Presentation)
        assertTrue(emptyComposition.effects.videoEffects[1] is NleVideoTransformEffect)
    }

    @Test
    fun multiVideoTrackCompositionUsesProjectSizeAndTransparentSparseLayers() {
        val longSource = mediaSource().copy(
            id = "long",
            durationMs = 31_000L,
            width = 1280,
            height = 720,
        )
        val smallSource = mediaSource().copy(
            id = "small",
            durationMs = 30_000L,
            width = 64,
            height = 64,
        )
        val project = NleProject(
            sources = listOf(longSource, smallSource),
            tracks = listOf(
                NleTrack("video-1", NleTrackType.VIDEO, "Video 1"),
                NleTrack("audio", NleTrackType.AUDIO, "Audio"),
                NleTrack("video-2", NleTrackType.VIDEO, "Video 2"),
            ),
            clips = listOf(
                // Video 1 starts with a 30s gap and only has a clip at 30..31s.
                NleClip("late", longSource.id, "video-1", 30_000L, 0L, 1_000L),
                // Video 2 covers 0..30s with a small imported clip.
                NleClip("early", smallSource.id, "video-2", 0L, 0L, 30_000L),
                NleClip(
                    "audio",
                    longSource.id,
                    "audio",
                    0L,
                    0L,
                    30_000L,
                    videoEnabled = false,
                    audioEnabled = true,
                ),
            ),
            width = 1280,
            height = 720,
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(
                longSource.id to Uri.parse("content://volumen/long"),
                smallSource.id to Uri.parse("content://volumen/small"),
            ),
        )

        val settings = composition.videoCompositorSettings as NleVideoCompositorSettings
        assertTrue(
            "A multi-video composition must not apply the single-track transform effect on top " +
                "of the composited output",
            composition.effects.videoEffects.none { it is NleVideoTransformEffect },
        )
        // Sequence indices follow project.tracks order: 0 = Video 1, 1 = Audio, 2 = Video 2.
        assertEquals(0f, settings.getOverlaySettings(0, 5_000_000L).alphaScale)
        val lower = settings.getOverlaySettings(2, 5_000_000L)
        assertEquals(1f, lower.alphaScale)
        assertEquals(11.25f, lower.scale.first)
        assertEquals(1f, settings.getOverlaySettings(0, 30_500_000L).alphaScale)
        assertEquals(0f, settings.getOverlaySettings(2, 30_500_000L).alphaScale)
        val output = settings.getOutputSize(listOf(Size(16, 16), Size(1280, 720)))
        assertEquals(1280, output.width)
        assertEquals(720, output.height)
        // The compositor already outputs project-sized frames; a composition-level Presentation
        // would be redundant and breaks CompositionPlayer preview when video layers overlap.
        assertTrue(composition.effects.videoEffects.none { it is Presentation })
    }

    private fun assertGap(item: EditedMediaItem, durationUs: Long) {
        assertNull(item.mediaItem.localConfiguration)
        assertEquals(durationUs, item.durationUs)
    }

    private fun canvasItem(id: String): MediaCanvasItem = MediaCanvasItem(
        id = id,
        type = MediaCanvasType.RECTANGLE,
        startMs = 0L,
        endMs = 1_000L,
        x = 0.1f,
        y = 0.1f,
        width = 0.2f,
        height = 0.2f,
    )

    private fun mediaSource(): NleMediaSource = NleMediaSource(
        id = "source",
        name = "source.mp4",
        uri = "content://dev.volumen.android.nle/source",
        mime = "video/mp4",
        durationMs = 10_000L,
        width = 64,
        height = 64,
        hasVideo = true,
        hasAudio = true,
    )
}
