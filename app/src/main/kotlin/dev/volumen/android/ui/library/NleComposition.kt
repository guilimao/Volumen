@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects

internal object NleCompositionBuilder {
    fun build(
        project: NleProject,
        sourceUris: Map<String, Uri>,
        canvasItems: List<MediaCanvasItem> = project.canvasItems,
        maximumFrameRate: Int = 60,
    ): Composition {
        val hasVisibleVideo = project.clips.any { clip ->
            val track = project.track(clip.trackId)
            val source = project.source(clip.sourceId)
            clip.videoEnabled && track != null && track.type == NleTrackType.VIDEO && !track.hidden &&
                source?.hasVideo == true
        }
        require(hasVisibleVideo) { "A multi-track Composition needs at least one visible video clip" }

        val sequences = buildList {
            var paddedFirstVideoSequence = false
            for (track in project.tracks) {
                if (track.type == NleTrackType.VIDEO && track.hidden) continue
                val trackClips = project.clips.filter { it.trackId == track.id }
                    .sortedBy(NleClip::timelineStartMs)
                if (trackClips.isEmpty()) continue
                val trackTypes = when (track.type) {
                    NleTrackType.VIDEO -> {
                        val hasAudio = !track.muted && trackClips.any { clip ->
                            clip.audioEnabled && project.source(clip.sourceId)?.hasAudio == true
                        }
                        if (hasAudio) {
                            setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
                        } else {
                            setOf(C.TRACK_TYPE_VIDEO)
                        }
                    }

                    NleTrackType.AUDIO -> setOf(C.TRACK_TYPE_AUDIO)
                }
                val sequenceBuilder = EditedMediaItemSequence.Builder(trackTypes)
                var cursorMs = 0L
                for (clip in trackClips) {
                    require(clip.timelineStartMs >= cursorMs) {
                        "Clips overlap on track ${track.id}"
                    }
                    if (clip.timelineStartMs > cursorMs) {
                        sequenceBuilder.addGap((clip.timelineStartMs - cursorMs) * 1_000L)
                    }
                    sequenceBuilder.addItem(editedMediaItem(project, sourceUris, track, clip, maximumFrameRate))
                    cursorMs = clip.timelineEndMs
                }
                if (track.type == NleTrackType.VIDEO && !paddedFirstVideoSequence &&
                    cursorMs < project.durationMs
                ) {
                    sequenceBuilder.addGap((project.durationMs - cursorMs) * 1_000L)
                }
                add(sequenceBuilder.build())
                if (track.type == NleTrackType.VIDEO) paddedFirstVideoSequence = true
            }
        }
        require(sequences.isNotEmpty()) { "A Composition needs at least one non-empty track" }

        val compositionBuilder = Composition.Builder(sequences)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        val compositionVideoEffects = buildList<Effect> {
            if (project.width > 0 && project.height > 0) {
                add(
                    Presentation.createForWidthAndHeight(
                        project.width,
                        project.height,
                        Presentation.LAYOUT_SCALE_TO_FIT,
                    ),
                )
            }
            if (canvasItems.isNotEmpty()) {
                add(OverlayEffect(listOf(MediaCanvasOverlay(canvasItems))))
            }
        }
        if (compositionVideoEffects.isNotEmpty()) {
            compositionBuilder.setEffects(Effects(emptyList(), compositionVideoEffects))
        }
        return compositionBuilder.build()
    }

    private fun editedMediaItem(
        project: NleProject,
        sourceUris: Map<String, Uri>,
        track: NleTrack,
        clip: NleClip,
        maximumFrameRate: Int,
    ): EditedMediaItem {
        val source = requireNotNull(project.source(clip.sourceId)) {
            "Unknown media source ${clip.sourceId}"
        }
        require(clip.sourceEndMs <= source.durationMs) {
            "Clip ${clip.id} extends past source ${source.id}"
        }
        require(source.durationMs <= Long.MAX_VALUE / 1_000L) {
            "Source ${source.id} is too long for Media3"
        }
        val uri = requireNotNull(sourceUris[clip.sourceId]) {
            "Missing URI for media source ${clip.sourceId}"
        }
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(clip.sourceStartMs)
            .setEndPositionMs(clip.sourceEndMs)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setClippingConfiguration(clipping)
            .build()
        val builder = EditedMediaItem.Builder(mediaItem)
            // CompositionPlayer needs the original source duration, not the clipped duration.
            .setDurationUs(source.durationMs * 1_000L)
            .setRemoveVideo(!clip.videoEnabled)
            .setRemoveAudio(!clip.audioEnabled || track.muted)
        if (clip.speed != 1f) {
            val speedProvider = object : SpeedProvider {
                override fun getSpeed(timeUs: Long): Float = clip.timelineSpeed

                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
            }
            builder.setSpeed(SpeedParameters(speedProvider, /* shouldMaintainPitch= */ true))
            if (maximumFrameRate > 0) builder.setFrameRate(maximumFrameRate)
        }
        val audioProcessors = if (clip.audioEnabled && !track.muted &&
            source.channelCount > 0 && source.channelCount != 2
        ) {
            listOf(
                ChannelMixingAudioProcessor().apply {
                    putChannelMixingMatrix(
                        ChannelMixingMatrix.createForConstantGain(source.channelCount, 2),
                    )
                },
            )
        } else {
            emptyList()
        }
        if (audioProcessors.isNotEmpty()) {
            builder.setEffects(Effects(audioProcessors, emptyList()))
        }
        return builder.build()
    }
}
