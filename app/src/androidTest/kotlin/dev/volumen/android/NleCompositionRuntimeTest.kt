package dev.volumen.android

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleCompositionBuilder
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises Media3's real EditedMediaItem validation for multichannel and muted-audio projects. */
@RunWith(AndroidJUnit4::class)
class NleCompositionRuntimeTest {
    private val sourceUri = Uri.parse("file:///tmp/volumen-nle-test.mp4")

    @Test
    fun sixChannelAudioDoesNotCrashCompositionBuild() {
        val source = NleMediaSource(
            id = "surround",
            name = "surround.mp4",
            uri = sourceUri.toString(),
            mime = "video/mp4",
            durationMs = 2_000,
            width = 1280,
            height = 720,
            hasVideo = true,
            hasAudio = true,
            channelCount = 6,
        )
        val track = NleTrack("video", NleTrackType.VIDEO, "Video")
        val clip = NleClip(
            id = "clip",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0,
            sourceStartMs = 0,
            sourceEndMs = 2_000,
        )
        val composition = NleCompositionBuilder.build(
            project = NleProject(listOf(source), listOf(track), listOf(clip)),
            sourceUris = mapOf(source.id to sourceUri),
        )
        assertTrue(composition.sequences.isNotEmpty())
    }

    @Test
    fun mutedAudioTrackDoesNotProduceBothRemoveFlags() {
        val videoSource = NleMediaSource(
            id = "video",
            name = "video.mp4",
            uri = sourceUri.toString(),
            mime = "video/mp4",
            durationMs = 2_000,
            width = 640,
            height = 360,
            hasVideo = true,
            hasAudio = false,
        )
        val audioSource = NleMediaSource(
            id = "audio",
            name = "audio.m4a",
            uri = sourceUri.toString(),
            mime = "audio/mp4",
            durationMs = 2_000,
            hasVideo = false,
            hasAudio = true,
            channelCount = 2,
        )
        val videoTrack = NleTrack("video", NleTrackType.VIDEO, "Video")
        val audioTrack = NleTrack("audio", NleTrackType.AUDIO, "Audio", muted = true)
        val project = NleProject(
            sources = listOf(videoSource, audioSource),
            tracks = listOf(videoTrack, audioTrack),
            clips = listOf(
                NleClip("v", videoSource.id, videoTrack.id, 0, 0, 2_000),
                NleClip(
                    "a",
                    audioSource.id,
                    audioTrack.id,
                    0,
                    0,
                    2_000,
                    videoEnabled = false,
                    audioEnabled = true,
                ),
            ),
        )
        val composition = NleCompositionBuilder.build(
            project = project,
            sourceUris = mapOf(videoSource.id to sourceUri, audioSource.id to sourceUri),
        )
        assertTrue(composition.sequences.isNotEmpty())
    }
}
