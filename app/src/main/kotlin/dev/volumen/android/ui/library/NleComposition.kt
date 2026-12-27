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
            val track = project.track(clip.trackId) ?: return@any false
            val source = project.source(clip.sourceId) ?: return@any false
            nleClipOutputFlags(track, clip, source).video
        }
        require(hasVisibleVideo) { "A multi-track Composition needs at least one visible video clip" }

        val sequences = buildList {
            var paddedFirstVideoSequence = false
            for (track in project.tracks) {
                // Muted audio tracks and hidden video tracks are omitted entirely. Their items would
                // otherwise remove both audio and video, which Media3 rejects.
                if (!nleTrackIsExported(track)) continue
                val trackClips = project.clips.filter { it.trackId == track.id }
                    .sortedBy(NleClip::timelineStartMs)
                if (trackClips.isEmpty()) continue
                val clipEntries = trackClips.map { clip ->
                    val source = requireNotNull(project.source(clip.sourceId)) {
                        "Unknown media source ${clip.sourceId}"
                    }
                    clip to nleClipOutputFlags(track, clip, source)
                }
                val hasVideo = clipEntries.any { it.second.video }
                val hasAudio = clipEntries.any { it.second.audio }
                if (!hasVideo && !hasAudio) continue
                val trackTypes = buildSet {
                    if (hasVideo) add(C.TRACK_TYPE_VIDEO)
                    if (hasAudio) add(C.TRACK_TYPE_AUDIO)
                }
                val sequenceBuilder = EditedMediaItemSequence.Builder(trackTypes)
                var cursorMs = 0L
                var itemCount = 0
                for ((clip, flags) in clipEntries) {
                    require(clip.timelineStartMs >= cursorMs) {
                        "Clips overlap on track ${track.id}"
                    }
                    if (flags.isEmpty) {
                        // The clip is muted or has both media tracks disabled. Skip it while still
                        // advancing the cursor so following gaps keep their timeline position.
                        cursorMs = clip.timelineEndMs
                        continue
                    }
                    if (clip.timelineStartMs > cursorMs) {
                        sequenceBuilder.addGap((clip.timelineStartMs - cursorMs) * 1_000L)
                    }
                    sequenceBuilder.addItem(
                        editedMediaItem(
                            project = project,
                            sourceUris = sourceUris,
                            clip = clip,
                            flags = flags,
                            maximumFrameRate = maximumFrameRate,
                        ),
                    )
                    cursorMs = clip.timelineEndMs
                    itemCount++
                }
                if (itemCount == 0) continue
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
        clip: NleClip,
        flags: NleClipOutputFlags,
        maximumFrameRate: Int,
    ): EditedMediaItem {
        val source = requireNotNull(project.source(clip.sourceId)) {
            "Unknown media source ${clip.sourceId}"
        }
        require(flags.video || flags.audio) {
            "Clip ${clip.id} has no enabled audio or video tracks"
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
            .setRemoveVideo(!flags.video)
            .setRemoveAudio(!flags.audio)
        if (clip.speed != 1f) {
            val speedProvider = object : SpeedProvider {
                override fun getSpeed(timeUs: Long): Float = clip.timelineSpeed

                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
            }
            builder.setSpeed(SpeedParameters(speedProvider, /* shouldMaintainPitch= */ true))
            if (maximumFrameRate > 0) builder.setFrameRate(maximumFrameRate)
        }
        val audioProcessors = if (flags.audio && source.channelCount != 2 &&
            nleCanMixToStereo(source.channelCount)
        ) {
            listOf(
                ChannelMixingAudioProcessor().apply {
                    putChannelMixingMatrix(
                        // createForConstantGain only supports <= 2 input channels; the constant
                        // power matrix supports 1..6 channels (including 5.1) and downmixes to stereo.
                        ChannelMixingMatrix.createForConstantPower(source.channelCount, 2),
                    )
                },
            )
        } else {
            // Unknown/unsupported layouts (>6 channels) are left to Media3 instead of throwing
            // from ChannelMixingMatrix.
            emptyList()
        }
        if (audioProcessors.isNotEmpty()) {
            builder.setEffects(Effects(audioProcessors, emptyList()))
        }
        return builder.build()
    }
}
