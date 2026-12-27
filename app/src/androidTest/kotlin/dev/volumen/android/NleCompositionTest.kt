@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.ChannelMixingAudioProcessor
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
                NleClip("audio", source.id, audioTrack.id, 500L, 500L, 1_500L, videoEnabled = false),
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
        assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), videoSequence.trackTypes)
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
        assertFalse(early.removeAudio)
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
        assertEquals(2, composition.effects.videoEffects.size)
        val presentation = composition.effects.videoEffects[0] as Presentation
        assertTrue(composition.effects.videoEffects[1] is OverlayEffect)
        val outputSize = presentation.configure(16, 16)
        assertEquals(128, outputSize.width)
        assertEquals(72, outputSize.height)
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
        val project = nleProjectForSource(source)
        val uris = mapOf(source.id to Uri.parse(source.uri))
        val composition = NleCompositionBuilder.build(project, uris)
        val item = composition.sequences.single().editedMediaItems.single()
        assertTrue(item.effects.audioProcessors.single() is ChannelMixingAudioProcessor)
        assertTrue(item.effects.videoEffects.isEmpty())
        val presentation = composition.effects.videoEffects.single() as Presentation
        val outputSize = presentation.configure(16, 16)
        assertEquals(64, outputSize.width)
        assertEquals(64, outputSize.height)

        val stereo = NleCompositionBuilder.build(
            project.copy(sources = listOf(source.copy(channelCount = 2))),
            uris,
        ).sequences.single().editedMediaItems.single()
        assertTrue(stereo.effects.audioProcessors.isEmpty())

        val muted = NleCompositionBuilder.build(project.toggleTrackMuted("track-video"), uris)
            .sequences.single().editedMediaItems.single()
        assertTrue(muted.effects.audioProcessors.isEmpty())
        assertTrue(muted.removeAudio)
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
                NleClip("audio", source.id, audioTrack.id, 0L, 0L, 1_000L, videoEnabled = false),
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
    fun mutedTrackRemovesAudioAndHiddenVideoTrackIsSkipped() {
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

        val hidden = project.toggleTrackHidden("track-video")
        assertThrows(IllegalArgumentException::class.java) {
            NleCompositionBuilder.build(hidden, mapOf(source.id to Uri.parse(source.uri)))
        }
    }

    @Test
    fun videoTrackWithoutEnabledAudioUsesOnlyVideoTrackType() {
        val source = mediaSource()
        val uris = mapOf(source.id to Uri.parse(source.uri))
        val sourceWithoutAudio = nleProjectForSource(source.copy(hasAudio = false))
        val disabledAudio = nleProjectForSource(source).let { project ->
            project.copy(clips = project.clips.map { it.copy(audioEnabled = false) })
        }
        for (project in listOf(sourceWithoutAudio, disabledAudio)) {
            val composition = NleCompositionBuilder.build(project, uris)
            assertEquals(setOf(C.TRACK_TYPE_VIDEO), composition.sequences.single().trackTypes)
            assertTrue(composition.sequences.single().editedMediaItems.single().removeAudio)
        }
    }

    @Test
    fun projectCanvasItemsAreUsedByDefaultAndCanBeOverridden() {
        val source = mediaSource()
        val canvas = canvasItem("project-canvas")
        val project = nleProjectForSource(source).copy(canvasItems = listOf(canvas))
        val uris = mapOf(source.id to Uri.parse(source.uri))
        val defaultComposition = NleCompositionBuilder.build(project, uris)
        assertEquals(2, defaultComposition.effects.videoEffects.size)
        assertTrue(defaultComposition.effects.videoEffects[0] is Presentation)
        assertTrue(defaultComposition.effects.videoEffects[1] is OverlayEffect)

        val emptyComposition = NleCompositionBuilder.build(project, uris, canvasItems = emptyList())
        assertTrue(emptyComposition.effects.videoEffects.single() is Presentation)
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
