package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NleCompositionPolicyTest {
    @Test
    fun stereoDownmixSupportsOneThroughSixChannelsOnly() {
        for (channels in 1..6) {
            assertTrue("channels=$channels", nleCanMixToStereo(channels))
        }
        assertFalse(nleCanMixToStereo(0))
        assertFalse(nleCanMixToStereo(-2))
        assertFalse(nleCanMixToStereo(7))
        assertFalse(nleCanMixToStereo(8))
        assertEquals(6, NLE_MAX_MIXABLE_CHANNELS)
    }

    @Test
    fun mutedAudioTrackClipProducesNoOutputAndTrackIsNotExported() {
        val source = mediaSource()
        val audioTrack = NleTrack("audio", NleTrackType.AUDIO, "Audio", muted = true)
        val clip = audioOnlyClip(source, audioTrack)
        val flags = nleClipOutputFlags(audioTrack, clip, source)
        assertFalse(flags.video)
        assertFalse(flags.audio)
        assertTrue(flags.isEmpty)
        assertFalse(nleTrackIsExported(audioTrack))
    }

    @Test
    fun unmutedAudioTrackClipOutputsAudioOnly() {
        val source = mediaSource()
        val audioTrack = NleTrack("audio", NleTrackType.AUDIO, "Audio")
        val clip = audioOnlyClip(source, audioTrack)
        val flags = nleClipOutputFlags(audioTrack, clip, source)
        assertFalse(flags.video)
        assertTrue(flags.audio)
        assertFalse(flags.isEmpty)
        assertTrue(nleTrackIsExported(audioTrack))
    }

    @Test
    fun videoClipOnVideoTrackOutputsVideoOnly() {
        val source = mediaSource()
        val videoTrack = NleTrack("video", NleTrackType.VIDEO, "Video")
        val clip = NleClip("video-clip", source.id, videoTrack.id, 0L, 0L, 1_000L)
        val flags = nleClipOutputFlags(videoTrack, clip, source)
        assertTrue(flags.video)
        assertFalse(flags.audio)
        assertFalse(flags.isEmpty)
        assertTrue(nleTrackIsExported(videoTrack))
    }

    @Test
    fun hiddenVideoTrackIsNotExportedAndSourceCapabilitiesAreRespected() {
        val source = mediaSource()
        val hidden = NleTrack("hidden", NleTrackType.VIDEO, "Hidden", hidden = true)
        val clip = NleClip("hidden-clip", source.id, hidden.id, 0L, 0L, 1_000L)
        assertFalse(nleTrackIsExported(hidden))
        assertFalse(nleClipOutputFlags(hidden, clip, source).video)

        val visible = NleTrack("visible", NleTrackType.VIDEO, "Visible")
        val noVideoSource = source.copy(hasVideo = false, hasAudio = true)
        val flags = nleClipOutputFlags(visible, clip.copy(trackId = visible.id), noVideoSource)
        assertFalse(flags.video)
        assertFalse(flags.audio)
        assertTrue(flags.isEmpty)
        assertTrue(nleTrackIsExported(visible))

        val visibleVideoOnly = source.copy(hasAudio = false)
        val videoFlags = nleClipOutputFlags(visible, clip.copy(trackId = visible.id), visibleVideoOnly)
        assertTrue(videoFlags.video)
        assertFalse(videoFlags.audio)
        assertFalse(videoFlags.isEmpty)
    }

    @Test
    fun strictTrackIssueRejectsMixedTracksAndUnknownReferences() {
        val source = mediaSource()
        val videoTrack = NleTrack("video", NleTrackType.VIDEO, "Video")
        val audioTrack = NleTrack("audio", NleTrackType.AUDIO, "Audio")
        val clean = NleProject(
            sources = listOf(source),
            tracks = listOf(videoTrack, audioTrack),
            clips = listOf(
                NleClip("video", source.id, videoTrack.id, 0L, 0L, 1_000L),
                audioOnlyClip(source, audioTrack),
            ),
        )
        assertTrue(clean.strictTrackIssue() == null)

        val audioOnVideo = clean.copy(
            clips = listOf(audioOnlyClip(source, videoTrack)),
        )
        assertNotNull(audioOnVideo.strictTrackIssue())

        val videoOnAudio = clean.copy(
            clips = listOf(NleClip("video", source.id, audioTrack.id, 0L, 0L, 1_000L)),
        )
        assertNotNull(videoOnAudio.strictTrackIssue())

        val unknownTrack = clean.copy(
            clips = listOf(NleClip("video", source.id, "missing", 0L, 0L, 1_000L)),
        )
        assertNotNull(unknownTrack.strictTrackIssue())

        val unknownSource = clean.copy(
            clips = listOf(NleClip("video", "missing", videoTrack.id, 0L, 0L, 1_000L)),
        )
        assertNotNull(unknownSource.strictTrackIssue())
    }

    private fun audioOnlyClip(source: NleMediaSource, track: NleTrack): NleClip = NleClip(
        id = "audio-clip",
        sourceId = source.id,
        trackId = track.id,
        timelineStartMs = 0L,
        sourceStartMs = 0L,
        sourceEndMs = 1_000L,
        videoEnabled = false,
        audioEnabled = true,
    )

    private fun mediaSource(): NleMediaSource = NleMediaSource(
        id = "source",
        name = "source.mp4",
        uri = "content://volumen/source",
        mime = "video/mp4",
        durationMs = 1_000L,
        width = 64,
        height = 64,
        hasVideo = true,
        hasAudio = true,
    )
}
