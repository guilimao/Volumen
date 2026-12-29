@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.net.Uri
import android.os.Build
import android.util.Rational
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.OverlaySettings
import androidx.media3.common.SpeedParameters
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.Size
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.FrameDropEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.VideoFrameAggregationParameters

internal object NleCompositionBuilder {
    fun build(
        project: NleProject,
        sourceUris: Map<String, Uri>,
        canvasItems: List<MediaCanvasItem> = project.canvasItems,
        maximumFrameRate: Int = 60,
        frameRate: Int? = null,
    ): Composition {
        project.strictTrackIssue()?.let { issue ->
            require(false) { issue }
        }
        val hasVisibleVideo = project.clips.any { clip ->
            val track = project.track(clip.trackId) ?: return@any false
            val source = project.source(clip.sourceId) ?: return@any false
            nleClipOutputFlags(track, clip, source).video
        }
        require(hasVisibleVideo) { "A multi-track Composition needs at least one visible video clip" }

        var compositionCompositorSettings: NleVideoCompositorSettings? = null
        val sequences = buildList {
            val videoClipRanges = mutableMapOf<Int, List<NleTimeRange>>()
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
                // Every video track is padded to the project duration. Besides keeping sequence
                // timelines aligned, this makes a track that ends early emit explicit gap frames
                // (made transparent by NleVideoCompositorSettings) instead of holding its last
                // frame over the layers below.
                if (track.type == NleTrackType.VIDEO && cursorMs < project.durationMs) {
                    sequenceBuilder.addGap((project.durationMs - cursorMs) * 1_000L)
                }
                if (hasVideo) {
                    val sequenceIndex = size
                    videoClipRanges[sequenceIndex] = clipEntries
                        .filter { it.second.video }
                        .map { (clip, _) ->
                            val source = project.source(clip.sourceId)
                            NleTimeRange(
                                startUs = clip.timelineStartMs * 1_000L,
                                endUs = clip.timelineEndMs * 1_000L,
                                overlaySettings = NleVisibleOverlaySettings(
                                    fitScale(
                                        projectWidth = project.width,
                                        projectHeight = project.height,
                                        sourceWidth = source?.width ?: 0,
                                        sourceHeight = source?.height ?: 0,
                                    ),
                                ),
                            )
                        }
                        .sortedBy(NleTimeRange::startUs)
                }
                add(sequenceBuilder.build())
            }
            if (videoClipRanges.size > 1) {
                // Multiple video sequences are composited as layers. Media3's gap frames are
                // opaque black, so the compositor must make a track transparent wherever that
                // track has no clip; otherwise a gap on the top track would hide every lower
                // track instead of showing what the timeline actually contains there.
                compositionCompositorSettings = NleVideoCompositorSettings(
                    outputWidth = project.width,
                    outputHeight = project.height,
                    clipRangesByInput = videoClipRanges,
                )
            }
        }
        require(sequences.isNotEmpty()) { "A Composition needs at least one non-empty track" }

        val compositionBuilder = Composition.Builder(sequences)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        compositionCompositorSettings?.let(compositionBuilder::setVideoCompositorSettings)
        if (frameRate != null && frameRate > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Frame aggregation retimes the pipeline to a constant target rate: faster sources are
            // dropped and slower sources reuse frames. FrameDropEffect's integer stride cannot
            // express rates like 30 -> 24 fps, so it is only a fallback for API < 29.
            compositionBuilder.setVideoFrameAggregationParameters(
                VideoFrameAggregationParameters.Builder()
                    .setFrameRate(Rational(frameRate, 1))
                    .build(),
            )
        }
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
            if (frameRate != null && frameRate > 0 && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                add(FrameDropEffect.createDefaultFrameDropEffect(frameRate.toFloat()))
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

internal data class NleTimeRange(
    val startUs: Long,
    val endUs: Long,
    val overlaySettings: OverlaySettings = NleVisibleOverlaySettings(),
)

internal class NleVisibleOverlaySettings(
    private val scale: Float = 1f,
) : OverlaySettings {
    override fun getScale(): android.util.Pair<Float, Float> = android.util.Pair(scale, scale)
}

internal object NleTransparentOverlaySettings : OverlaySettings {
    override fun getAlphaScale(): Float = 0f
}

/**
 * Compositor settings for projects with more than one video track.
 *
 * Media3 inserts opaque black frames for gaps. When several video sequences are layered, a gap
 * on the top track would therefore hide every lower track. This makes a track transparent at
 * times where it has no clip, so the compositor shows the lower layers (or black when no layer
 * has video), matching the sparse timeline.
 */
internal class NleVideoCompositorSettings(
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val clipRangesByInput: Map<Int, List<NleTimeRange>>,
) : VideoCompositorSettings {
    override fun getOutputSize(inputSizes: List<Size>): Size {
        if (outputWidth > 0 && outputHeight > 0) return Size(outputWidth, outputHeight)
        return inputSizes.firstOrNull() ?: Size.UNKNOWN
    }

    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
        val ranges = clipRangesByInput[inputId] ?: return NleVisibleOverlaySettings()
        return ranges.findAt(presentationTimeUs)?.overlaySettings ?: NleTransparentOverlaySettings
    }
}

private fun List<NleTimeRange>.findAt(timeUs: Long): NleTimeRange? {
    var low = 0
    var high = size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val range = this[mid]
        when {
            timeUs < range.startUs -> high = mid - 1
            timeUs >= range.endUs -> low = mid + 1
            else -> return range
        }
    }
    return null
}

/**
 * Scales a video layer to fit the project frame while preserving its aspect ratio. The
 * compositor's default overlay scale is one source pixel per output pixel, which would draw a
 * small imported clip as a tiny rectangle in the middle of a full-size project.
 */
private fun fitScale(
    projectWidth: Int,
    projectHeight: Int,
    sourceWidth: Int,
    sourceHeight: Int,
): Float {
    if (projectWidth <= 0 || projectHeight <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
        return 1f
    }
    return minOf(
        projectWidth.toFloat() / sourceWidth,
        projectHeight.toFloat() / sourceHeight,
    )
}
