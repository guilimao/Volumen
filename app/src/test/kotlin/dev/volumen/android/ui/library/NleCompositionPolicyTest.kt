package dev.volumen.android.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val clip = NleClip(
            id = "audio-clip",
            sourceId = source.id,
            trackId = audioTrack.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 1_000L,
            videoEnabled = false,
        )
        val flags = nleClipOutputFlags(audioTrack, clip, source)
        assertFalse(flags.video)
        assertFalse(flags.audio)
        assertTrue(flags.isEmpty)
        assertFalse(nleTrackIsExported(audioTrack))
    }

    @Test
    fun mutedVideoTrackKeepsVideoAndDropsAudioWithoutRemovingBoth() {
        val source = mediaSource()
        val videoTrack = NleTrack("video", NleTrackType.VIDEO, "Video", muted = true)
        val clip = NleClip("video-clip", source.id, videoTrack.id, 0L, 0L, 1_000L)
        val flags = nleClipOutputFlags(videoTrack, clip, source)
        assertTrue(flags.video)
        assertFalse(flags.audio)
        assertFalse(flags.isEmpty)
        assertTrue(nleTrackIsExported(videoTrack))
    }

    @Test
    fun videoDisabledClipOnMutedVideoTrackIsSkipped() {
        val source = mediaSource()
        val mutedTrack = NleTrack("video", NleTrackType.VIDEO, "Video", muted = true)
        val audioOnlyClip = NleClip(
            "audio-only",
            source.id,
            mutedTrack.id,
            0L,
            0L,
            1_000L,
            videoEnabled = false,
        )
        val mutedFlags = nleClipOutputFlags(mutedTrack, audioOnlyClip, source)
        assertFalse(mutedFlags.video)
        assertFalse(mutedFlags.audio)
        assertTrue(mutedFlags.isEmpty)

        val unmutedFlags = nleClipOutputFlags(mutedTrack.copy(muted = false), audioOnlyClip, source)
        assertFalse(unmutedFlags.video)
        assertTrue(unmutedFlags.audio)
        assertFalse(unmutedFlags.isEmpty)
    }

    @Test
    fun hiddenVideoTrackIsNotExportedAndSourceCapabilitiesAreRespected() {
        val source = mediaSource()
        val hidden = NleTrack("hidden", NleTrackType.VIDEO, "Hidden", hidden = true)
        val clip = NleClip("hidden-clip", source.id, hidden.id, 0L, 0L, 1_000L)
        assertFalse(nleTrackIsExported(hidden))
        assertFalse(nleClipOutputFlags(hidden, clip, source).video)

        val visible = NleTrack("visible", NleTrackType.VIDEO, "Visible")
        val noAudioSource = source.copy(hasAudio = false)
        val flags = nleClipOutputFlags(visible, clip.copy(trackId = visible.id), noAudioSource)
        assertTrue(flags.video)
        assertFalse(flags.audio)
        assertFalse(flags.isEmpty)
        assertTrue(nleTrackIsExported(visible))
    }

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
