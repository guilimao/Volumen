@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Raised when a reversed video cannot be produced (unreadable source, no video track, codec failure). */
internal class NleReverseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Selects how the all-intra intermediate is produced.
 *
 * [AUTO] uses Media3 Transformer first and falls back to the MediaCodec surface transcode when the
 * encoder does not emit every frame as a key frame. The explicit values exist so tests can exercise
 * both paths independently; production callers should use [AUTO] (the default of [reversedVideo]).
 */
internal enum class NleAllIntraStrategy { AUTO, TRANSFORMER, MEDIACODEC }

/**
 * Produces video-only reversed MP4 files for NLE clips.
 *
 * Reversal is a two-pass process because Media3 Transformer has no reverse effect and MediaCodec
 * cannot decode a normal inter-frame stream backwards:
 *
 * 1. The requested source range is transcoded to a video-only **all-intra** H.264 MP4. Every sample
 *    is a key frame, so samples become independently reorderable. The pass uses Media3 Transformer
 *    with `i-frame-interval = 0` and `max-bframes = 0`; if a device encoder ignores that request, a
 *    MediaCodec surface transcode that requests a sync frame for every frame takes over.
 * 2. The all-intra samples are staged to a scratch file, emitted in reverse frame order with
 *    monotonically increasing timestamps, and muxed with [MediaMuxer]. Frame durations are preserved
 *    (so variable-frame-rate sources keep their timing) and a final EOS timestamp records the exact
 *    duration of the last frame.
 *
 * Video files are video-only. Audio clips are reversed separately by [reversedAudio], which decodes
 * PCM, reverses frames and re-encodes AAC into an audio-only M4A: Media3 1.12's AudioGraph deadlocks
 * when a processor buffers its whole input until EOS, so audio reversal is a file preprocessing step
 * (the same shape as video) rather than an in-pipeline [ReversingAudioProcessor]. Both returned files
 * cover exactly `[startMs, endMs)`, so callers place them on the timeline with source range
 * `0..(endMs - startMs)`.
 *
 * Results are cached under `cacheDir/nle-reverse` keyed by media kind, source URI, range and (for
 * file URIs) file identity. Encoding runs with Transformer on the main looper, while file IO, audio
 * codecs and muxing run on [Dispatchers.IO]; [onProgress] may therefore be invoked from either
 * thread and should be thread-safe (for example a `MutableStateFlow` update).
 */
@Singleton
class NleReverseRenderer @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val cacheLock = Any()
    private val keyLocks = ConcurrentHashMap<String, Mutex>()

    private val cacheDirectory: File
        get() = File(context.cacheDir, CACHE_DIRECTORY_NAME)

    private val workDirectory: File
        get() = File(context.cacheDir, WORK_DIRECTORY_NAME)

    /**
     * Returns a video-only MP4 containing `[startMs, endMs)` of [sourceUri] played backwards.
     *
     * The returned file lives in the renderer's cache and must be treated as read-only; callers that
     * need a stable copy should copy it before calling [clearCache]. A cache hit returns the existing
     * file without re-encoding.
     *
     * @throws IllegalArgumentException for a blank URI or an empty range.
     * @throws NleReverseException when the source has no video track or cannot be transcoded.
     */
    suspend fun reversedVideo(
        sourceUri: String,
        startMs: Long,
        endMs: Long,
        onProgress: (Float) -> Unit = {},
    ): File = reversedVideoInternal(
        sourceUri = sourceUri,
        startMs = startMs,
        endMs = endMs,
        strategy = NleAllIntraStrategy.AUTO,
        onProgress = onProgress,
    )

    /**
     * Returns an audio-only M4A (AAC in an MP4 container) containing `[startMs, endMs)` of
     * [sourceUri] played backwards.
     *
     * Audio is decoded to PCM 16-bit with MediaExtractor + MediaCodec, reversed by whole frames and
     * re-encoded to AAC with the source's sample rate and channel layout (mono or stereo). This is
     * the reliable alternative to reversing audio inside Media3's AudioGraph: pass the returned URI
     * to the composition with a zero-based clipping range instead of using [ReversingAudioProcessor].
     *
     * Sources with more than two channels are rejected with [NleReverseException] because the AAC
     * encoder path preserves only mono/stereo layouts; callers can keep such clips forward or
     * downmix them beforehand. Results are cached under `cacheDir/nle-reverse` as `.m4a` files.
     *
     * @throws IllegalArgumentException for a blank URI or an empty range.
     * @throws NleReverseException when the source has no audio track, uses an unsupported channel
     *   layout/PCM encoding, or cannot be decoded/encoded.
     */
    suspend fun reversedAudio(
        sourceUri: String,
        startMs: Long,
        endMs: Long,
        onProgress: (Float) -> Unit = {},
    ): File = reversedAudioInternal(sourceUri, startMs, endMs, onProgress)

    /**
     * Test seam: same as [reversedVideo] but forces a specific all-intra strategy. Not part of the
     * public integration surface.
     */
    internal suspend fun reversedVideoWithStrategy(
        sourceUri: String,
        startMs: Long,
        endMs: Long,
        strategy: NleAllIntraStrategy,
        onProgress: (Float) -> Unit = {},
    ): File = reversedVideoInternal(sourceUri, startMs, endMs, strategy, onProgress)

    /**
     * Prepares reversed media files for every clip with `clip.reversed` and returns
     * `clip.id -> file:// URI` for use as the clip's composition source.
     *
     * - Video clips (`clip.videoEnabled`) are reversed by [reversedVideo] into a video-only MP4.
     * - Audio clips (`clip.audioEnabled`) are reversed by [reversedAudio] into an audio-only M4A
     *   (AAC, preserving sample rate and mono/stereo channel layout).
     *
     * Each returned file contains only the clip's source range in reverse order (duration
     * `sourceEndMs - sourceStartMs`), matching the composition builder's effective range
     * `0..(sourceEndMs - sourceStartMs)` for reversed clips. Reversed audio clips must therefore use
     * the returned URI with a zero-based clipping range instead of [ReversingAudioProcessor].
     *
     * Work is sequential (one Transformer/encoder at a time) so codec resources are never
     * oversubscribed; progress is weighted by clip duration. Fails fast with [NleReverseException]
     * if a reversed clip references a missing source or a source without the required track.
     */
    suspend fun prepareReversedVideos(
        project: NleProject,
        onProgress: (Float) -> Unit = {},
    ): Map<String, String> {
        val reversedClips = project.clips.filter { it.reversed }
        if (reversedClips.isEmpty()) {
            onProgress(1f)
            return emptyMap()
        }
        val entries = reversedClips.map { clip ->
            val source = project.source(clip.sourceId)
                ?: throw NleReverseException("倒放片段 ${clip.id} 引用了不存在的素材")
            if (clip.videoEnabled && !source.hasVideo) {
                throw NleReverseException("素材 ${source.name} 没有视频轨道，无法倒放")
            }
            if (clip.audioEnabled && !source.hasAudio) {
                throw NleReverseException("素材 ${source.name} 没有音频轨道，无法倒放")
            }
            clip to source
        }
        val totalWeight = entries.sumOf { (clip, _) ->
            (clip.sourceEndMs - clip.sourceStartMs).coerceAtLeast(1L)
        }
        var completedWeight = 0L
        val result = LinkedHashMap<String, String>(entries.size)
        for ((clip, source) in entries) {
            val weight = (clip.sourceEndMs - clip.sourceStartMs).coerceAtLeast(1L)
            val baseFraction = completedWeight.toFloat() / totalWeight.toFloat()
            val spanFraction = weight.toFloat() / totalWeight.toFloat()
            val onLocalProgress: (Float) -> Unit = { localProgress ->
                val overall = baseFraction + spanFraction * localProgress.coerceIn(0f, 1f)
                onProgress(overall.coerceIn(0f, 1f))
            }
            val file = if (clip.videoEnabled) {
                reversedVideo(
                    sourceUri = source.uri,
                    startMs = clip.sourceStartMs,
                    endMs = clip.sourceEndMs,
                    onProgress = onLocalProgress,
                )
            } else {
                reversedAudio(
                    sourceUri = source.uri,
                    startMs = clip.sourceStartMs,
                    endMs = clip.sourceEndMs,
                    onProgress = onLocalProgress,
                )
            }
            result[clip.id] = Uri.fromFile(file).toString()
            completedWeight += weight
            onProgress((completedWeight.toFloat() / totalWeight.toFloat()).coerceIn(0f, 1f))
        }
        return result
    }

    /** Alias for [prepareReversedVideos], which prepares both reversed video and audio clips. */
    suspend fun prepareReversedMedia(
        project: NleProject,
        onProgress: (Float) -> Unit = {},
    ): Map<String, String> = prepareReversedVideos(project, onProgress)

    /** Deletes every cached reversed file and any leftover work directory. */
    fun clearCache() {
        synchronized(cacheLock) {
            runCatching { cacheDirectory.deleteRecursively() }
            runCatching { workDirectory.deleteRecursively() }
        }
    }

    private suspend fun reversedVideoInternal(
        sourceUri: String,
        startMs: Long,
        endMs: Long,
        strategy: NleAllIntraStrategy,
        onProgress: (Float) -> Unit,
    ): File {
        require(sourceUri.isNotBlank()) { "sourceUri must not be blank" }
        require(startMs >= 0L) { "startMs must not be negative" }
        require(endMs > startMs) { "endMs must be greater than startMs" }
        val uri = Uri.parse(sourceUri)
        val key = cacheKey(sourceUri, startMs, endMs, MEDIA_KIND_VIDEO)
        val target = File(cacheDirectory, "$key.mp4")
        val mutex = keyLocks.getOrPut(key) { Mutex() }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                ensureSourceReadable(uri)
                if (target.isFile && target.length() > 0L && isValidCachedVideo(target)) {
                    onProgress(1f)
                    return@withContext target
                }
                if (target.exists()) target.delete()
                pruneCache(keep = target)
                pruneWorkDirectories()
                val sourceInfo = inspectSource(uri)
                val effectiveEndMs = if (sourceInfo.durationMs > 0L) {
                    minOf(endMs, sourceInfo.durationMs)
                } else {
                    endMs
                }
                if (effectiveEndMs <= startMs) {
                    throw NleReverseException("倒放区间超出了源视频时长")
                }
                val workDir = File(workDirectory, "$key-${UUID.randomUUID()}").apply { mkdirs() }
                if (!workDir.isDirectory) throw NleReverseException("无法创建倒放临时目录")
                try {
                    val reversed = produceReversedVideo(
                        uri = uri,
                        sourceInfo = sourceInfo,
                        startMs = startMs,
                        endMs = effectiveEndMs,
                        workDir = workDir,
                        strategy = strategy,
                        onProgress = onProgress,
                    )
                    publishCacheFile(reversed, target)
                    onProgress(1f)
                    target
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { workDir.deleteRecursively() }
                    }
                }
            }
        }
    }

    private suspend fun produceReversedVideo(
        uri: Uri,
        sourceInfo: SourceVideoInfo,
        startMs: Long,
        endMs: Long,
        workDir: File,
        strategy: NleAllIntraStrategy,
        onProgress: (Float) -> Unit,
    ): File {
        val scratch = File(workDir, "samples.bin")
        val reversedOutput = File(workDir, "reversed.mp4")

        val intermediate = produceAllIntraIntermediate(
            uri = uri,
            sourceInfo = sourceInfo,
            startMs = startMs,
            endMs = endMs,
            workDir = workDir,
            strategy = strategy,
        ) { passProgress ->
            onProgress(PASS1_START + PASS1_SPAN * passProgress.coerceIn(0f, 1f))
        }

        val staged = stageEncodedVideoSamples(
            file = intermediate.file,
            info = intermediate.info,
            scratch = scratch,
        ) { stageProgress ->
            onProgress(STAGE_START + STAGE_SPAN * stageProgress.coerceIn(0f, 1f))
        }
        if (!staged.info.allSync) {
            throw NleReverseException("倒放中间视频仍包含非关键帧，无法安全倒序")
        }

        val timeline = muxReversedSamples(staged, reversedOutput) { muxProgress ->
            onProgress(MUX_START + MUX_SPAN * muxProgress.coerceIn(0f, 1f))
        }
        validateReversedOutput(reversedOutput, staged, timeline)
        onProgress(1f)
        return reversedOutput
    }

    /**
     * Pass 1: creates the all-intra intermediate and returns it with its inspected track metadata.
     * [AUTO] falls back from Media3 Transformer to MediaCodec when the intermediate is not all-intra
     * or Transformer fails; [TRANSFORMER] and [MEDIACODEC] force one path for diagnostics/tests.
     */
    private suspend fun produceAllIntraIntermediate(
        uri: Uri,
        sourceInfo: SourceVideoInfo,
        startMs: Long,
        endMs: Long,
        workDir: File,
        strategy: NleAllIntraStrategy,
        onProgress: (Float) -> Unit,
    ): AllIntraIntermediate {
        if (strategy == NleAllIntraStrategy.MEDIACODEC) {
            val fallback = File(workDir, "all-intra.mp4")
            runMediaCodecAllIntraTranscode(uri, startMs, endMs, sourceInfo, fallback, onProgress)
            return verifyAllIntra(fallback, "MediaCodec")
        }

        val intermediate = File(workDir, "intra.mp4")
        var transformerFailure: Throwable? = null
        try {
            transcodeAllIntraWithTransformer(uri, startMs, endMs, sourceInfo, intermediate, onProgress)
            if (!intermediate.isFile || intermediate.length() <= 0L) {
                throw NleReverseException("Media3 未生成有效的倒放中间视频")
            }
            val info = inspectEncodedVideo(intermediate)
            if (info.allSync) {
                return AllIntraIntermediate(intermediate, info)
            }
            Log.w(
                TAG,
                "Media3 intermediate is not all-intra: ${info.sampleCount} samples, falling back",
            )
            if (strategy == NleAllIntraStrategy.TRANSFORMER) {
                throw NleReverseException(
                    "Media3 生成的中间视频不是全关键帧（${info.sampleCount} 帧）",
                )
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            if (strategy == NleAllIntraStrategy.TRANSFORMER) {
                if (error is NleReverseException) throw error
                throw NleReverseException(
                    "Media3 无法生成全关键帧中间视频：${error.message ?: "未知错误"}",
                    error,
                )
            }
            transformerFailure = error
            Log.w(TAG, "Media3 all-intra pass failed; using MediaCodec fallback", error)
        }

        intermediate.delete()
        val fallback = File(workDir, "all-intra.mp4")
        onProgress(0f)
        runMediaCodecAllIntraTranscode(uri, startMs, endMs, sourceInfo, fallback, onProgress)
        val verified = verifyAllIntra(fallback, "MediaCodec")
        if (!verified.info.allSync) {
            throw NleReverseException(
                "当前设备的视频编码器无法生成全关键帧视频（${verified.info.sampleCount} 帧中仍有非关键帧）",
                transformerFailure,
            )
        }
        return verified
    }

    private fun verifyAllIntra(file: File, source: String): AllIntraIntermediate {
        if (!file.isFile || file.length() <= 0L) {
            throw NleReverseException("$source 未生成有效的倒放中间视频")
        }
        val info = inspectEncodedVideo(file)
        if (!info.allSync) {
            throw NleReverseException(
                "当前设备的视频编码器无法生成全关键帧视频（$source：${info.sampleCount} 帧中仍有非关键帧）",
            )
        }
        return AllIntraIntermediate(file, info)
    }

    // ---------------------------------------------------------------------------------------------
    // Pass 1a: Media3 Transformer all-intra transcode
    // ---------------------------------------------------------------------------------------------

    private suspend fun transcodeAllIntraWithTransformer(
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        sourceInfo: SourceVideoInfo,
        output: File,
        onProgress: (Float) -> Unit,
    ) {
        val composition = allIntraComposition(sourceUri, startMs, endMs, sourceInfo)
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(allIntraEncoderSettings(sourceInfo))
            .build()
        withContext(Dispatchers.Main.immediate) {
            kotlinx.coroutines.coroutineScope {
                var transformer: Transformer? = null
                val progressJob = launch {
                    val holder = ProgressHolder()
                    while (isActive) {
                        val current = transformer
                        if (current != null &&
                            current.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE
                        ) {
                            onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                        }
                        delay(PROGRESS_POLL_INTERVAL_MS)
                    }
                }
                try {
                    suspendCancellableCoroutine<ExportResult> { continuation ->
                        val created = Transformer.Builder(context)
                            .setVideoMimeType(VIDEO_MIME_TYPE)
                            .setEncoderFactory(encoderFactory)
                            // Force a real transcode: trim optimization could copy inter-frame
                            // samples from the source instead of producing all-intra output.
                            .experimentalSetTrimOptimizationEnabled(false)
                            .addListener(object : Transformer.Listener {
                                override fun onCompleted(
                                    composition: Composition,
                                    result: ExportResult,
                                ) {
                                    if (continuation.isActive) continuation.resume(result)
                                }

                                override fun onError(
                                    composition: Composition,
                                    result: ExportResult,
                                    exception: ExportException,
                                ) {
                                    if (continuation.isActive) {
                                        continuation.resumeWithException(exception)
                                    }
                                }
                            })
                            .build()
                        transformer = created
                        continuation.invokeOnCancellation {
                            // Transformer must be touched on its looper (the main thread here).
                            Handler(Looper.getMainLooper()).post {
                                runCatching { created.cancel() }
                            }
                        }
                        try {
                            created.start(composition, output.absolutePath)
                        } catch (error: Exception) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(error)
                            }
                        }
                    }
                } finally {
                    progressJob.cancel()
                }
            }
        }
    }

    private fun allIntraComposition(
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        sourceInfo: SourceVideoInfo,
    ): Composition {
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(clipping)
            .build()
        val itemBuilder = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(true)
            .setRemoveVideo(false)
        if (sourceInfo.durationMs > 0L) {
            itemBuilder.setDurationUs(sourceInfo.durationMs * 1_000L)
        }
        val sequence = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
            .addItem(itemBuilder.build())
            .build()
        return Composition.Builder(sequence)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    private fun allIntraEncoderSettings(sourceInfo: SourceVideoInfo): VideoEncoderSettings {
        val bitrate = allIntraBitrate(
            width = sourceInfo.width,
            height = sourceInfo.height,
            frameRate = sourceInfo.frameRate,
            sourceBitrate = sourceInfo.bitrate,
        )
        return VideoEncoderSettings.Builder()
            .setBitrate(bitrate)
            .setiFrameIntervalSeconds(0f)
            .setMaxBFrames(0)
            .build()
    }

    // ---------------------------------------------------------------------------------------------
    // Pass 1b: MediaCodec surface transcode fallback
    // ---------------------------------------------------------------------------------------------

    /**
     * Transcodes `[startUs, endUs)` of the source to an all-intra H.264 file with MediaCodec.
     *
     * The decoder renders straight into the encoder's input surface, so no YUV buffer copying or GL
     * code is needed. Clipping happens on decoder output timestamps: frames before [startUs] are
     * decoded only to satisfy inter-frame dependencies and are not rendered, and the first sample at
     * or after [endUs] ends the input. A sync frame is requested before every rendered frame and the
     * encoder is also configured with `i-frame-interval = 0`; the output is verified by the caller.
     */
    private suspend fun runMediaCodecAllIntraTranscode(
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        sourceInfo: SourceVideoInfo,
        output: File,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val session = MediaCodecAllIntraSession(
            context = context,
            sourceUri = sourceUri,
            startUs = startMs * 1_000L,
            endUs = endMs * 1_000L,
            outputFile = output,
            fallbackBitrate = allIntraBitrate(
                width = sourceInfo.width,
                height = sourceInfo.height,
                frameRate = sourceInfo.frameRate,
                sourceBitrate = sourceInfo.bitrate,
            ),
            onProgress = onProgress,
        )
        session.run()
    }

    // ---------------------------------------------------------------------------------------------
    // Pass 2: stage, reverse and mux
    // ---------------------------------------------------------------------------------------------

    private suspend fun stageEncodedVideoSamples(
        file: File,
        info: EncodedVideoInfo,
        scratch: File,
        onProgress: (Float) -> Unit,
    ): StagedSamples {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = findVideoTrack(extractor)
                ?: throw NleReverseException("倒放中间视频缺少视频轨道")
            extractor.selectTrack(trackIndex)
            val times = ArrayList<Long>(info.sampleCount.coerceAtLeast(16))
            val offsets = ArrayList<Long>(info.sampleCount.coerceAtLeast(16))
            val sizes = ArrayList<Int>(info.sampleCount.coerceAtLeast(16))
            var allSync = true
            var totalBytes = 0L
            var sampleIndex = 0
            var buffer = ByteBuffer.allocateDirect(initialSampleBufferSize(info.format))
                .order(java.nio.ByteOrder.nativeOrder())
            RandomAccessFile(scratch, "rw").use { randomAccess ->
                randomAccess.setLength(0L)
                val channel = randomAccess.channel
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val pendingSize = extractor.sampleSizeIfAvailable()
                    if (pendingSize > buffer.capacity()) {
                        if (pendingSize > MAX_SAMPLE_BYTES) {
                            throw NleReverseException("视频帧过大（$pendingSize 字节），无法倒放")
                        }
                        buffer = ByteBuffer.allocateDirect(pendingSize.toInt())
                            .order(java.nio.ByteOrder.nativeOrder())
                    }
                    var read = readSampleDataGrowing(extractor, buffer, MAX_SAMPLE_BYTES)
                    buffer = read.buffer
                    var size = read.size
                    if (size < 0) {
                        val retrySize = extractor.sampleSizeIfAvailable()
                        if (retrySize > buffer.capacity()) {
                            if (retrySize > MAX_SAMPLE_BYTES) {
                                throw NleReverseException("视频帧过大（$retrySize 字节），无法倒放")
                            }
                            buffer = ByteBuffer.allocateDirect(retrySize.toInt())
                                .order(java.nio.ByteOrder.nativeOrder())
                            read = readSampleDataGrowing(extractor, buffer, MAX_SAMPLE_BYTES)
                            buffer = read.buffer
                            size = read.size
                        }
                    }
                    if (size < 0) break
                    val ptsUs = extractor.sampleTime
                    if (ptsUs < 0L) break
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) {
                        allSync = false
                    }
                    buffer.position(0)
                    buffer.limit(size)
                    while (buffer.hasRemaining()) channel.write(buffer)
                    offsets.add(totalBytes)
                    sizes.add(size)
                    times.add(ptsUs)
                    totalBytes += size
                    sampleIndex++
                    if (sampleIndex % STAGE_PROGRESS_SAMPLE_STRIDE == 0 ||
                        sampleIndex == info.sampleCount
                    ) {
                        onProgress(stageFraction(info, ptsUs, sampleIndex))
                    }
                    if (!extractor.advance()) break
                }
            }
            if (times.isEmpty()) {
                throw NleReverseException("倒放中间视频没有可读取的视频帧")
            }
            onProgress(1f)
            return StagedSamples(
                info = info.copy(sampleCount = times.size, allSync = allSync),
                sampleTimesUs = times.toLongArray(),
                sampleOffsets = offsets.toLongArray(),
                sampleSizes = sizes.toIntArray(),
                scratchFile = scratch,
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun stageFraction(info: EncodedVideoInfo, ptsUs: Long, sampleIndex: Int): Float = when {
        info.durationUs > 0L -> (ptsUs.toFloat() / info.durationUs.toFloat()).coerceIn(0f, 1f)
        info.sampleCount > 0 -> (sampleIndex.toFloat() / info.sampleCount.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }

    /**
     * Reverses the staged all-intra samples into [output] and returns the emitted timeline.
     *
     * Frame order is reversed while each frame keeps the duration it had in the forward clip: the
     * output timestamp of the frame originally at `p[i]` is `total - p[i + 1]`, where `total` is the
     * forward clip duration. The final empty EOS sample records `total` so MediaMuxer writes the
     * exact duration of the last frame instead of repeating the previous frame's duration.
     */
    private suspend fun muxReversedSamples(
        staged: StagedSamples,
        output: File,
        onProgress: (Float) -> Unit,
    ): NleReversedTimeline {
        val timeline = nleReversedTimeline(
            sampleTimesUs = staged.sampleTimesUs,
            trackDurationUs = staged.info.durationUs,
            frameRate = staged.info.frameRate,
        )
        val sampleCount = staged.sampleTimesUs.size
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            if (staged.info.rotationDegrees != 0) {
                muxer.setOrientationHint(staged.info.rotationDegrees)
            }
            val trackIndex = muxer.addTrack(muxerVideoFormat(staged.info))
            muxer.start()
            started = true
            RandomAccessFile(staged.scratchFile, "r").use { randomAccess ->
                val channel = randomAccess.channel
                var buffer = ByteBuffer.allocateDirect(INITIAL_SAMPLE_BUFFER_BYTES)
                    .order(java.nio.ByteOrder.nativeOrder())
                val bufferInfo = MediaCodec.BufferInfo()
                val progressStride = maxOf(1, sampleCount / 50)
                val duplicateSingleFrame = sampleCount == 1 && Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                for (outputIndex in 0 until sampleCount) {
                    currentCoroutineContext().ensureActive()
                    val sourceIndex = sampleCount - 1 - outputIndex
                    val size = staged.sampleSizes[sourceIndex]
                    if (size <= 0) throw NleReverseException("倒放中间视频包含空帧")
                    if (buffer.capacity() < size) {
                        buffer = ByteBuffer.allocateDirect(size)
                            .order(java.nio.ByteOrder.nativeOrder())
                    }
                    buffer.clear()
                    buffer.limit(size)
                    readFully(channel, buffer, staged.sampleOffsets[sourceIndex], size)
                    buffer.flip()
                    bufferInfo.set(0, size, timeline.timestampsUs[outputIndex], MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(trackIndex, buffer, bufferInfo)
                    if (duplicateSingleFrame) {
                        // API < 30 ignores the EOS sample timestamp, so a single sample would be
                        // written with zero duration. Repeating the frame at half the duration
                        // makes MediaMuxer infer the right total duration.
                        buffer.position(0)
                        bufferInfo.set(
                            0,
                            size,
                            timeline.timestampsUs[outputIndex] + timeline.totalDurationUs / 2L,
                            MediaCodec.BUFFER_FLAG_KEY_FRAME,
                        )
                        muxer.writeSampleData(trackIndex, buffer, bufferInfo)
                    }
                    if (outputIndex % progressStride == 0 || outputIndex == sampleCount - 1) {
                        onProgress((outputIndex + 1).toFloat() / sampleCount.toFloat())
                    }
                }
            }
            // Explicit EOS timestamp: MediaMuxer (API 30+) uses it as the last sample's duration.
            // Older versions ignore the empty sample and repeat the previous duration.
            val eosBuffer = ByteBuffer.allocateDirect(0)
            val eosInfo = MediaCodec.BufferInfo().apply {
                set(0, 0, timeline.totalDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            muxer.writeSampleData(trackIndex, eosBuffer, eosInfo)
            muxer.stop()
            started = false
            return timeline
        } finally {
            if (started) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun readFully(
        channel: java.nio.channels.FileChannel,
        buffer: ByteBuffer,
        offset: Long,
        size: Int,
    ) {
        var readTotal = 0
        while (readTotal < size) {
            val read = channel.read(buffer, offset + readTotal)
            if (read < 0) throw NleReverseException("读取倒放中间帧数据失败")
            readTotal += read
        }
    }

    private fun muxerVideoFormat(info: EncodedVideoInfo): MediaFormat {
        val source = info.format
        val format = MediaFormat()
        format.setString(MediaFormat.KEY_MIME, info.mime)
        format.setInteger(MediaFormat.KEY_WIDTH, info.width)
        format.setInteger(MediaFormat.KEY_HEIGHT, info.height)
        for (key in CSD_KEYS) {
            val value = source.byteBufferOrNull(key) ?: continue
            val copy = value.duplicate()
            copy.position(0)
            format.setByteBuffer(key, copy)
        }
        source.intOrNull(MediaFormat.KEY_FRAME_RATE)?.let { format.setInteger(MediaFormat.KEY_FRAME_RATE, it) }
        source.intOrNull(MediaFormat.KEY_COLOR_STANDARD)?.let {
            format.setInteger(MediaFormat.KEY_COLOR_STANDARD, it)
        }
        source.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)?.let {
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, it)
        }
        source.intOrNull(MediaFormat.KEY_COLOR_RANGE)?.let {
            format.setInteger(MediaFormat.KEY_COLOR_RANGE, it)
        }
        source.byteBufferOrNull(MediaFormat.KEY_HDR_STATIC_INFO)?.let { value ->
            val copy = value.duplicate()
            copy.position(0)
            format.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, copy)
        }
        return format
    }

    private fun validateReversedOutput(
        file: File,
        staged: StagedSamples,
        timeline: NleReversedTimeline,
    ) {
        if (!file.isFile || file.length() <= 0L) {
            throw NleReverseException("倒放视频输出为空")
        }
        val info = inspectEncodedVideo(file)
        val expectedSamples = staged.sampleTimesUs.size +
            if (staged.sampleTimesUs.size == 1 && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) 1 else 0
        if (info.sampleCount != expectedSamples) {
            throw NleReverseException(
                "倒放视频帧数不一致（期望 $expectedSamples，实际 ${info.sampleCount}）",
            )
        }
        if (!info.allSync) {
            throw NleReverseException("倒放视频包含非关键帧")
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = findVideoTrack(extractor)
                ?: throw NleReverseException("倒放视频缺少视频轨道")
            extractor.selectTrack(trackIndex)
            var previousPts = -1L
            var first = true
            var count = 0
            while (true) {
                if (extractor.sampleTrackIndex < 0) break
                val ptsUs = extractor.sampleTime
                if (first) {
                    first = false
                    if (ptsUs != 0L) {
                        throw NleReverseException("倒放视频起始时间戳异常（$ptsUs）")
                    }
                } else if (ptsUs <= previousPts) {
                    throw NleReverseException("倒放视频时间戳未递增（$ptsUs <= $previousPts）")
                }
                previousPts = ptsUs
                count++
                if (!extractor.advance()) break
            }
            if (count != expectedSamples) {
                throw NleReverseException("倒放视频样本数量异常（$count）")
            }
        } finally {
            runCatching { extractor.release() }
        }
        if (info.durationUs > 0L && timeline.totalDurationUs > 0L) {
            val toleranceUs = maxOf(5_000L, timeline.totalDurationUs / 500L)
            if (abs(info.durationUs - timeline.totalDurationUs) > toleranceUs) {
                throw NleReverseException(
                    "倒放视频时长异常（期望 ${timeline.totalDurationUs}us，实际 ${info.durationUs}us）",
                )
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Audio reversal: decode PCM, reverse frames, encode AAC
    // ---------------------------------------------------------------------------------------------

    private suspend fun reversedAudioInternal(
        sourceUri: String,
        startMs: Long,
        endMs: Long,
        onProgress: (Float) -> Unit,
    ): File {
        require(sourceUri.isNotBlank()) { "sourceUri must not be blank" }
        require(startMs >= 0L) { "startMs must not be negative" }
        require(endMs > startMs) { "endMs must be greater than startMs" }
        val uri = Uri.parse(sourceUri)
        val key = cacheKey(sourceUri, startMs, endMs, MEDIA_KIND_AUDIO)
        val target = File(cacheDirectory, "$key.m4a")
        val mutex = keyLocks.getOrPut(key) { Mutex() }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                ensureSourceReadable(uri)
                if (target.isFile && target.length() > 0L && isValidCachedAudio(target)) {
                    onProgress(1f)
                    return@withContext target
                }
                if (target.exists()) target.delete()
                pruneCache(keep = target)
                pruneWorkDirectories()
                val sourceInfo = inspectAudioSource(uri)
                val effectiveEndMs = if (sourceInfo.durationMs > 0L) {
                    minOf(endMs, sourceInfo.durationMs)
                } else {
                    endMs
                }
                if (effectiveEndMs <= startMs) {
                    throw NleReverseException("倒放区间超出了源音频时长")
                }
                val workDir = File(workDirectory, "a-$key-${UUID.randomUUID()}").apply { mkdirs() }
                if (!workDir.isDirectory) throw NleReverseException("无法创建倒放临时目录")
                try {
                    val reversed = produceReversedAudio(
                        uri = uri,
                        sourceInfo = sourceInfo,
                        startMs = startMs,
                        endMs = effectiveEndMs,
                        workDir = workDir,
                        onProgress = onProgress,
                    )
                    publishCacheFile(reversed, target)
                    onProgress(1f)
                    target
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { workDir.deleteRecursively() }
                    }
                }
            }
        }
    }

    private suspend fun produceReversedAudio(
        uri: Uri,
        sourceInfo: SourceAudioInfo,
        startMs: Long,
        endMs: Long,
        workDir: File,
        onProgress: (Float) -> Unit,
    ): File {
        val output = File(workDir, "reversed-audio.m4a")
        val pcmBuffer = PcmFrameBuffer(frameSize = sourceInfo.channelCount * 2)
        val decoded = try {
            decodeAudioRange(
                uri = uri,
                sourceInfo = sourceInfo,
                startUs = startMs * 1_000L,
                endUs = endMs * 1_000L,
                pcmBuffer = pcmBuffer,
            ) { decodeProgress ->
                onProgress(AUDIO_DECODE_START + AUDIO_DECODE_SPAN * decodeProgress.coerceIn(0f, 1f))
            }
        } catch (error: IllegalStateException) {
            throw NleReverseException(error.message ?: "音频过长，无法倒放", error)
        }
        if (pcmBuffer.frameCount <= 0L) throw NleReverseException("没有可倒放的音频帧")
        val expectedDurationUs = pcmBuffer.frameCount * 1_000_000L / decoded.sampleRate
        encodeReversedPcmToAac(
            pcmBuffer = pcmBuffer,
            sampleRate = decoded.sampleRate,
            channelCount = decoded.channelCount,
            output = output,
        ) { encodeProgress ->
            onProgress(AUDIO_ENCODE_START + AUDIO_ENCODE_SPAN * encodeProgress.coerceIn(0f, 1f))
        }
        validateReversedAudioOutput(
            file = output,
            sampleRate = decoded.sampleRate,
            channelCount = decoded.channelCount,
            expectedDurationUs = expectedDurationUs,
        )
        onProgress(1f)
        return output
    }

    private data class DecodedAudio(
        val sampleRate: Int,
        val channelCount: Int,
    )

    private suspend fun decodeAudioRange(
        uri: Uri,
        sourceInfo: SourceAudioInfo,
        startUs: Long,
        endUs: Long,
        pcmBuffer: PcmFrameBuffer,
        onProgress: (Float) -> Unit,
    ): DecodedAudio {
        val rawPcm = sourceInfo.mime == "audio/raw" || sourceInfo.mime.startsWith("audio/pcm")
        return if (rawPcm) {
            decodeRawPcmRange(uri, sourceInfo, startUs, endUs, pcmBuffer, onProgress)
        } else {
            decodeCompressedAudioRange(uri, sourceInfo, startUs, endUs, pcmBuffer, onProgress)
        }
    }

    /**
     * Raw PCM sources (for example WAV) are read straight from the extractor. Chunk timestamps and
     * frame counts are intersected with `[startUs, endUs)` so the clip is frame accurate.
     */
    private suspend fun decodeRawPcmRange(
        uri: Uri,
        sourceInfo: SourceAudioInfo,
        startUs: Long,
        endUs: Long,
        pcmBuffer: PcmFrameBuffer,
        onProgress: (Float) -> Unit,
    ): DecodedAudio {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw NleReverseException("源文件没有音频轨道，无法生成倒放音频")
            val format = extractor.getTrackFormat(trackIndex)
            extractor.selectTrack(trackIndex)
            val sampleRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: sourceInfo.sampleRate
            val channelCount = format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: sourceInfo.channelCount
            if (channelCount !in 1..2) {
                throw NleReverseException("倒放音频仅支持单声道或双声道（当前 $channelCount 声道）")
            }
            val pcmEncoding = format.intOrNull(MediaFormat.KEY_PCM_ENCODING) ?: C.ENCODING_PCM_16BIT
            val inputBytesPerSample = when (pcmEncoding) {
                C.ENCODING_PCM_16BIT -> 2
                C.ENCODING_PCM_FLOAT -> 4
                else -> throw NleReverseException("不支持的 PCM 编码（$pcmEncoding），无法倒放")
            }
            val inputFrameSize = channelCount * inputBytesPerSample
            val rangeUs = (endUs - startUs).coerceAtLeast(1L)
            var sampleBuffer = ByteBuffer.allocateDirect(initialSampleBufferSize(format))
                .order(ByteOrder.nativeOrder())
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var progressAtNs = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val pendingSize = extractor.sampleSizeIfAvailable()
                if (pendingSize > sampleBuffer.capacity()) {
                    if (pendingSize > MAX_SAMPLE_BYTES) {
                        throw NleReverseException("音频数据块过大（$pendingSize 字节）")
                    }
                    sampleBuffer = ByteBuffer.allocateDirect(pendingSize.toInt())
                        .order(ByteOrder.nativeOrder())
                }
                val read = readSampleDataGrowing(extractor, sampleBuffer, MAX_SAMPLE_BYTES)
                sampleBuffer = read.buffer
                val size = read.size
                if (size < 0) break
                val ptsUs = extractor.sampleTime
                if (ptsUs < 0L) break
                if (ptsUs >= endUs) break
                val chunkFrames = size / inputFrameSize
                if (chunkFrames > 0) {
                    val firstFrame = firstFrameAtOrAfter(ptsUs, startUs, sampleRate)
                        .coerceIn(0L, chunkFrames.toLong())
                        .toInt()
                    val afterLastFrame = frameCountBefore(ptsUs, endUs, sampleRate)
                        .coerceIn(0L, chunkFrames.toLong())
                        .toInt()
                    if (afterLastFrame > firstFrame) {
                        appendPcm16Chunk(
                            source = sampleBuffer,
                            sourceOffsetBytes = firstFrame * inputFrameSize,
                            frameCount = afterLastFrame - firstFrame,
                            sourceFrameSize = inputFrameSize,
                            sourceEncoding = pcmEncoding,
                            channelCount = channelCount,
                            destination = pcmBuffer,
                        )
                    }
                }
                val nowNs = System.nanoTime()
                if (nowNs - progressAtNs >= AUDIO_PROGRESS_INTERVAL_NS) {
                    progressAtNs = nowNs
                    onProgress(((ptsUs - startUs).toFloat() / rangeUs).coerceIn(0f, 1f))
                }
                if (!extractor.advance()) break
            }
            onProgress(1f)
            return DecodedAudio(sampleRate, channelCount)
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Compressed audio (AAC/MP3/Opus/...) is decoded with MediaCodec from the sync sample at or
     * before `startUs`; decoded PCM frames are then intersected with `[startUs, endUs)` using their
     * presentation timestamps, so clipping is sample accurate rather than AAC-frame accurate.
     */
    private suspend fun decodeCompressedAudioRange(
        uri: Uri,
        sourceInfo: SourceAudioInfo,
        startUs: Long,
        endUs: Long,
        pcmBuffer: PcmFrameBuffer,
        onProgress: (Float) -> Unit,
    ): DecodedAudio {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw NleReverseException("源文件没有音频轨道，无法生成倒放音频")
            val format = extractor.getTrackFormat(trackIndex)
            extractor.selectTrack(trackIndex)
            val mime = format.stringOrNull(MediaFormat.KEY_MIME)
                ?: throw NleReverseException("源音频缺少编码格式信息")
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var outputSampleRate = sourceInfo.sampleRate
            var outputChannelCount = sourceInfo.channelCount
            var outputEncoding = C.ENCODING_PCM_16BIT
            var outputFrameSize = outputChannelCount * 2
            var inputDone = false
            var outputDone = false
            var iterations = 0
            var lastPtsUs = startUs
            var progressAtNs = 0L
            val rangeUs = (endUs - startUs).coerceAtLeast(1L)
            val bufferInfo = MediaCodec.BufferInfo()
            val timeoutUs = 10_000L
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (++iterations > MAX_AUDIO_DECODE_ITERATIONS) {
                    throw NleReverseException("音频解码超时")
                }
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(timeoutUs)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                            ?: throw NleReverseException("音频解码器未提供输入缓冲区")
                        inBuffer.clear()
                        val sampleTimeUs = extractor.sampleTime
                        if (sampleTimeUs < 0L || sampleTimeUs >= endUs) {
                            codec.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val sampleSize = extractor.readSampleData(inBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, sampleSize, sampleTimeUs, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        outputSampleRate = outFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE)
                            ?: outputSampleRate
                        outputChannelCount = outFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT)
                            ?: outputChannelCount
                        outputEncoding = outFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING)
                            ?: C.ENCODING_PCM_16BIT
                        if (outputChannelCount !in 1..2) {
                            throw NleReverseException(
                                "倒放音频仅支持单声道或双声道（当前 $outputChannelCount 声道）",
                            )
                        }
                        val bytesPerSample = when (outputEncoding) {
                            C.ENCODING_PCM_16BIT -> 2
                            C.ENCODING_PCM_FLOAT -> 4
                            else -> throw NleReverseException(
                                "音频解码器输出不支持的 PCM 编码（$outputEncoding）",
                            )
                        }
                        outputFrameSize = outputChannelCount * bytesPerSample
                    }
                    outIndex >= 0 -> {
                        val isEnd = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (!isEnd && bufferInfo.size > 0) {
                            val outBuffer = codec.getOutputBuffer(outIndex)
                            if (outBuffer != null) {
                                val chunkFrames = bufferInfo.size / outputFrameSize
                                if (chunkFrames > 0) {
                                    val firstFrame = firstFrameAtOrAfter(
                                        bufferInfo.presentationTimeUs,
                                        startUs,
                                        outputSampleRate,
                                    ).coerceIn(0L, chunkFrames.toLong()).toInt()
                                    val afterLastFrame = frameCountBefore(
                                        bufferInfo.presentationTimeUs,
                                        endUs,
                                        outputSampleRate,
                                    ).coerceIn(0L, chunkFrames.toLong()).toInt()
                                    if (afterLastFrame > firstFrame) {
                                        appendPcm16Chunk(
                                            source = outBuffer,
                                            sourceOffsetBytes = bufferInfo.offset +
                                                firstFrame * outputFrameSize,
                                            frameCount = afterLastFrame - firstFrame,
                                            sourceFrameSize = outputFrameSize,
                                            sourceEncoding = outputEncoding,
                                            channelCount = outputChannelCount,
                                            destination = pcmBuffer,
                                        )
                                    }
                                    lastPtsUs = bufferInfo.presentationTimeUs
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (isEnd) outputDone = true
                    }
                }
                val nowNs = System.nanoTime()
                if (nowNs - progressAtNs >= AUDIO_PROGRESS_INTERVAL_NS) {
                    progressAtNs = nowNs
                    onProgress(((lastPtsUs - startUs).toFloat() / rangeUs).coerceIn(0f, 1f))
                }
            }
            onProgress(1f)
            return DecodedAudio(outputSampleRate, outputChannelCount)
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Copies `frameCount` frames starting at absolute byte offset [sourceOffsetBytes] from
     * [source] into [destination], converting PCM float to PCM 16-bit when needed. Both source
     * layouts are interleaved, so frames keep their channel order.
     */
    private fun appendPcm16Chunk(
        source: ByteBuffer,
        sourceOffsetBytes: Int,
        frameCount: Int,
        sourceFrameSize: Int,
        sourceEncoding: Int,
        channelCount: Int,
        destination: PcmFrameBuffer,
    ) {
        if (frameCount <= 0) return
        if (sourceEncoding == C.ENCODING_PCM_16BIT) {
            val slice = source.duplicate()
            slice.position(sourceOffsetBytes)
            slice.limit(sourceOffsetBytes + frameCount * sourceFrameSize)
            destination.append(slice)
            return
        }
        val floats = source.duplicate().order(ByteOrder.nativeOrder())
        val output = ByteBuffer.allocate(frameCount * channelCount * 2)
            .order(ByteOrder.nativeOrder())
        for (frame in 0 until frameCount) {
            for (channel in 0 until channelCount) {
                val index = sourceOffsetBytes + (frame * channelCount + channel) * 4
                val sample = floats.getFloat(index).coerceIn(-1f, 1f)
                output.putShort((sample * Short.MAX_VALUE).roundToInt().toShort())
            }
        }
        destination.append(output.array(), 0, output.position())
    }

    /**
     * Feeds the buffered PCM frames to an AAC encoder in reverse frame order and muxes the encoded
     * samples into [output]. Each input chunk gets a presentation timestamp derived from the number
     * of frames already queued, so the reversed clip starts at 0 and keeps a constant frame rate.
     */
    private suspend fun encodeReversedPcmToAac(
        pcmBuffer: PcmFrameBuffer,
        sampleRate: Int,
        channelCount: Int,
        output: File,
        onProgress: (Float) -> Unit,
    ) {
        val totalFrames = pcmBuffer.frameCount
        if (totalFrames <= 0L) throw NleReverseException("没有可倒放的音频帧")
        val frameSize = channelCount * 2
        val totalDurationUs = totalFrames * 1_000_000L / sampleRate
        val encoderFormat = MediaFormat.createAudioFormat(AUDIO_MIME_TYPE, sampleRate, channelCount)
            .apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (channelCount == 2) 128_000 else 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val enc = MediaCodec.createEncoderByType(AUDIO_MIME_TYPE)
            encoder = enc
            enc.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val mux = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var trackIndex = -1
            var nextFrameToEmit = totalFrames - 1L
            var framesQueued = 0L
            var inputDone = false
            var encoderDone = false
            var iterations = 0
            val bufferInfo = MediaCodec.BufferInfo()
            val timeoutUs = 10_000L
            val frameScratch = ByteArray(frameSize)
            while (!encoderDone) {
                currentCoroutineContext().ensureActive()
                if (++iterations > MAX_AUDIO_ENCODE_ITERATIONS) {
                    throw NleReverseException("音频编码超时")
                }
                if (!inputDone) {
                    val inIndex = enc.dequeueInputBuffer(timeoutUs)
                    if (inIndex >= 0) {
                        val inBuffer = enc.getInputBuffer(inIndex)
                            ?: throw NleReverseException("音频编码器未提供输入缓冲区")
                        inBuffer.clear()
                        val capacityFrames = inBuffer.remaining() / frameSize
                        if (capacityFrames <= 0) {
                            throw NleReverseException("音频编码器输入缓冲区过小")
                        }
                        val framesInChunk = minOf(
                            capacityFrames,
                            (nextFrameToEmit + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                            AUDIO_ENCODE_CHUNK_FRAMES,
                        )
                        if (framesInChunk <= 0) {
                            enc.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                totalDurationUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val ptsUs = framesQueued * 1_000_000L / sampleRate
                            for (index in 0 until framesInChunk) {
                                pcmBuffer.readFrame(nextFrameToEmit, frameScratch)
                                nextFrameToEmit--
                                inBuffer.put(frameScratch, 0, frameSize)
                            }
                            enc.queueInputBuffer(inIndex, 0, framesInChunk * frameSize, ptsUs, 0)
                            framesQueued += framesInChunk
                            onProgress(
                                (framesQueued.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f),
                            )
                        }
                    }
                }
                val outIndex = enc.dequeueOutputBuffer(bufferInfo, timeoutUs)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (muxerStarted) throw NleReverseException("音频编码器输出格式发生变化")
                        trackIndex = mux.addTrack(enc.outputFormat)
                        mux.start()
                        muxerStarted = true
                    }
                    outIndex >= 0 -> {
                        val isConfig = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        val isEnd = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (bufferInfo.size > 0 && !isConfig) {
                            if (!muxerStarted) {
                                trackIndex = mux.addTrack(enc.outputFormat)
                                mux.start()
                                muxerStarted = true
                            }
                            val outBuffer = enc.getOutputBuffer(outIndex)
                                ?: throw NleReverseException("音频编码器未提供输出缓冲区")
                            outBuffer.position(bufferInfo.offset)
                            outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            mux.writeSampleData(trackIndex, outBuffer, bufferInfo)
                        }
                        enc.releaseOutputBuffer(outIndex, false)
                        if (isEnd) encoderDone = true
                    }
                }
            }
            if (!muxerStarted) throw NleReverseException("音频倒放未产生输出")
            mux.stop()
            muxer = null
            onProgress(1f)
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            muxer?.let { mux ->
                runCatching { mux.stop() }
                runCatching { mux.release() }
            }
        }
    }

    private fun validateReversedAudioOutput(
        file: File,
        sampleRate: Int,
        channelCount: Int,
        expectedDurationUs: Long,
    ) {
        if (!file.isFile || file.length() <= 0L) {
            throw NleReverseException("倒放音频输出为空")
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var audioTrack = -1
            var hasVideo = false
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = index
                if (mime.startsWith("video/")) hasVideo = true
            }
            if (audioTrack < 0) throw NleReverseException("倒放音频缺少音频轨道")
            if (hasVideo) throw NleReverseException("倒放音频不应包含视频轨道")
            val format = extractor.getTrackFormat(audioTrack)
            val outSampleRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 0
            val outChannels = format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 0
            if (outSampleRate != sampleRate) {
                throw NleReverseException("倒放音频采样率不一致（$outSampleRate != $sampleRate）")
            }
            if (outChannels != channelCount) {
                throw NleReverseException("倒放音频声道数不一致（$outChannels != $channelCount）")
            }
            val durationUs = format.longOrNull(MediaFormat.KEY_DURATION) ?: 0L
            if (durationUs > 0L && expectedDurationUs > 0L) {
                val toleranceUs = maxOf(200_000L, expectedDurationUs / 10L)
                if (abs(durationUs - expectedDurationUs) > toleranceUs) {
                    throw NleReverseException(
                        "倒放音频时长异常（期望 ${expectedDurationUs}us，实际 ${durationUs}us）",
                    )
                }
            }
            extractor.selectTrack(audioTrack)
            if (extractor.sampleTrackIndex < 0) {
                throw NleReverseException("倒放音频没有可读取的音频帧")
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Source inspection and cache management
    // ---------------------------------------------------------------------------------------------

    private fun inspectSource(uri: Uri): SourceVideoInfo {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findVideoTrack(extractor)
                ?: throw NleReverseException("源文件没有视频轨道，无法生成倒放片段")
            val format = extractor.getTrackFormat(trackIndex)
            val durationUs = format.longOrNull(MediaFormat.KEY_DURATION) ?: 0L
            val durationMs = if (durationUs > 0L) {
                (durationUs + 999L) / 1_000L
            } else {
                queryDurationMs(uri)
            }
            return SourceVideoInfo(
                durationMs = durationMs,
                width = format.intOrNull(MediaFormat.KEY_WIDTH) ?: 0,
                height = format.intOrNull(MediaFormat.KEY_HEIGHT) ?: 0,
                rotationDegrees = format.intOrNull(MediaFormat.KEY_ROTATION) ?: 0,
                frameRate = format.floatOrNull(MediaFormat.KEY_FRAME_RATE) ?: 0f,
                bitrate = format.intOrNull(MediaFormat.KEY_BIT_RATE) ?: 0,
            )
        } catch (error: NleReverseException) {
            throw error
        } catch (error: Exception) {
            throw NleReverseException("无法读取源视频信息：${error.message ?: "文件无效"}", error)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun queryDurationMs(uri: Uri): Long = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: 0L
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(0L)

    private fun inspectEncodedVideo(file: File): EncodedVideoInfo {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = findVideoTrack(extractor)
                ?: throw NleReverseException("视频文件缺少视频轨道")
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.stringOrNull(MediaFormat.KEY_MIME) ?: VIDEO_MIME_TYPE
            extractor.selectTrack(trackIndex)
            var sampleCount = 0
            var allSync = true
            while (true) {
                if (extractor.sampleTrackIndex < 0) break
                sampleCount++
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) {
                    allSync = false
                }
                if (!extractor.advance()) break
            }
            return EncodedVideoInfo(
                format = format,
                mime = mime,
                width = format.intOrNull(MediaFormat.KEY_WIDTH) ?: 0,
                height = format.intOrNull(MediaFormat.KEY_HEIGHT) ?: 0,
                rotationDegrees = format.intOrNull(MediaFormat.KEY_ROTATION) ?: 0,
                durationUs = format.longOrNull(MediaFormat.KEY_DURATION) ?: 0L,
                frameRate = format.floatOrNull(MediaFormat.KEY_FRAME_RATE) ?: 0f,
                sampleCount = sampleCount,
                allSync = allSync,
            )
        } catch (error: NleReverseException) {
            throw error
        } catch (error: Exception) {
            throw NleReverseException("无法读取倒放中间视频：${error.message ?: "文件无效"}", error)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun inspectAudioSource(uri: Uri): SourceAudioInfo {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw NleReverseException("源文件没有音频轨道，无法生成倒放音频")
            val format = extractor.getTrackFormat(trackIndex)
            val sampleRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 0
            val channelCount = format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 0
            val mime = format.stringOrNull(MediaFormat.KEY_MIME) ?: ""
            if (sampleRate <= 0 || channelCount <= 0) {
                throw NleReverseException("无法读取源音频参数")
            }
            if (channelCount !in 1..2) {
                throw NleReverseException("倒放音频仅支持单声道或双声道（当前 $channelCount 声道）")
            }
            val durationUs = format.longOrNull(MediaFormat.KEY_DURATION) ?: 0L
            val durationMs = if (durationUs > 0L) {
                (durationUs + 999L) / 1_000L
            } else {
                queryDurationMs(uri)
            }
            return SourceAudioInfo(
                durationMs = durationMs,
                sampleRate = sampleRate,
                channelCount = channelCount,
                mime = mime,
            )
        } catch (error: NleReverseException) {
            throw error
        } catch (error: Exception) {
            throw NleReverseException("无法读取源音频信息：${error.message ?: "文件无效"}", error)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun isValidCachedAudio(file: File): Boolean = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = findAudioTrack(extractor) ?: return false
            val format = extractor.getTrackFormat(trackIndex)
            val sampleRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 0
            val channelCount = format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 0
            if (sampleRate <= 0 || channelCount <= 0) return false
            extractor.selectTrack(trackIndex)
            extractor.sampleTrackIndex >= 0
        } finally {
            runCatching { extractor.release() }
        }
    }.getOrDefault(false)

    private fun isValidCachedVideo(file: File): Boolean = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = findVideoTrack(extractor) ?: return false
            val format = extractor.getTrackFormat(trackIndex)
            val width = format.intOrNull(MediaFormat.KEY_WIDTH) ?: 0
            val height = format.intOrNull(MediaFormat.KEY_HEIGHT) ?: 0
            if (width <= 0 || height <= 0) return false
            extractor.selectTrack(trackIndex)
            extractor.sampleTrackIndex >= 0
        } finally {
            runCatching { extractor.release() }
        }
    }.getOrDefault(false)

    private fun ensureSourceReadable(uri: Uri) {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw NleReverseException("无效的源文件地址")
            val file = File(path)
            if (!file.isFile || !file.canRead()) {
                throw NleReverseException("源文件不存在或无法读取")
            }
        }
    }

    private fun cacheKey(sourceUri: String, startMs: Long, endMs: Long, kind: String): String {
        val payload = buildString {
            append("v").append(CACHE_FORMAT_VERSION)
            append('|').append(kind)
            append('|').append(sourceUri)
            append('|').append(startMs)
            append('|').append(endMs)
            append('|').append(sourceFileIdentity(sourceUri))
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            hex.append(HEX_DIGITS[(byte.toInt() shr 4) and 0xF])
            hex.append(HEX_DIGITS[byte.toInt() and 0xF])
        }
        return hex.substring(0, CACHE_KEY_HEX_LENGTH)
    }

    /**
     * Includes file size and modification time for `file://` sources so replacing a source file
     * invalidates cached reversals. Content URIs keep the URI + range key.
     */
    private fun sourceFileIdentity(sourceUri: String): String {
        if (!sourceUri.startsWith("file:")) return ""
        return runCatching {
            val path = Uri.parse(sourceUri).path ?: return ""
            val file = File(path)
            if (!file.isFile) "" else "${file.length()}:${file.lastModified()}"
        }.getOrDefault("")
    }

    private fun publishCacheFile(source: File, target: File) {
        synchronized(cacheLock) {
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                throw NleReverseException("无法创建倒放缓存目录")
            }
            if (target.exists()) target.delete()
            if (!source.renameTo(target)) {
                source.copyTo(target, overwrite = true)
                source.delete()
            }
        }
        if (!target.isFile || target.length() <= 0L) {
            throw NleReverseException("倒放缓存写入失败")
        }
    }

    /** Drops expired files and then the oldest entries until the cache fits [MAX_CACHE_BYTES]. */
    private fun pruneCache(keep: File?) {
        synchronized(cacheLock) {
            val directory = cacheDirectory
            if (!directory.isDirectory) return
            val now = System.currentTimeMillis()
            val candidates = ArrayList<File>()
            for (file in directory.listFiles().orEmpty()) {
                if (!file.isFile) continue
                if (!file.name.endsWith(".mp4") && !file.name.endsWith(".m4a")) continue
                if (file != keep && now - file.lastModified() > MAX_CACHE_AGE_MS) {
                    runCatching { file.delete() }
                    continue
                }
                candidates.add(file)
            }
            var totalBytes = candidates.sumOf(File::length)
            if (totalBytes <= MAX_CACHE_BYTES) return
            candidates.sortBy(File::lastModified)
            for (file in candidates) {
                if (totalBytes <= MAX_CACHE_BYTES) break
                if (file == keep) continue
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    totalBytes -= size
                }
            }
        }
    }

    /** Removes work directories left behind by a crashed or killed export. */
    private fun pruneWorkDirectories() {
        val root = workDirectory
        val entries = root.listFiles() ?: return
        val cutoff = System.currentTimeMillis() - WORK_DIRECTORY_MAX_AGE_MS
        for (entry in entries) {
            if (entry.lastModified() < cutoff) {
                runCatching { entry.deleteRecursively() }
            }
        }
    }

    private data class SourceVideoInfo(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val frameRate: Float,
        val bitrate: Int,
    )

    private data class SourceAudioInfo(
        val durationMs: Long,
        val sampleRate: Int,
        val channelCount: Int,
        val mime: String,
    )

    private data class EncodedVideoInfo(
        val format: MediaFormat,
        val mime: String,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val durationUs: Long,
        val frameRate: Float,
        val sampleCount: Int,
        val allSync: Boolean,
    )

    private data class AllIntraIntermediate(
        val file: File,
        val info: EncodedVideoInfo,
    )

    private data class StagedSamples(
        val info: EncodedVideoInfo,
        val sampleTimesUs: LongArray,
        val sampleOffsets: LongArray,
        val sampleSizes: IntArray,
        val scratchFile: File,
    )

    private companion object {
        const val TAG = "NleReverse"
        const val CACHE_DIRECTORY_NAME = "nle-reverse"
        const val WORK_DIRECTORY_NAME = "nle-reverse-work"
        const val CACHE_FORMAT_VERSION = 2
        const val CACHE_KEY_HEX_LENGTH = 40
        const val HEX_DIGITS = "0123456789abcdef"

        const val VIDEO_MIME_TYPE = "video/avc"
        const val AUDIO_MIME_TYPE = "audio/mp4a-latm"
        const val MEDIA_KIND_VIDEO = "video"
        const val MEDIA_KIND_AUDIO = "audio"
        const val AUDIO_PROGRESS_INTERVAL_NS = 100_000_000L
        const val MAX_AUDIO_DECODE_ITERATIONS = 10_000_000
        const val MAX_AUDIO_ENCODE_ITERATIONS = 10_000_000
        const val AUDIO_ENCODE_CHUNK_FRAMES = 4096

        const val AUDIO_DECODE_START = 0.03f
        const val AUDIO_DECODE_SPAN = 0.52f
        const val AUDIO_ENCODE_START = 0.55f
        const val AUDIO_ENCODE_SPAN = 0.40f
        const val PROGRESS_POLL_INTERVAL_MS = 100L
        const val STAGE_PROGRESS_SAMPLE_STRIDE = 30
        const val MAX_SAMPLE_BYTES = 64L * 1024L * 1024L

        const val PASS1_START = 0.02f
        const val PASS1_SPAN = 0.66f
        const val STAGE_START = 0.70f
        const val STAGE_SPAN = 0.14f
        const val MUX_START = 0.85f
        const val MUX_SPAN = 0.14f

        const val MAX_CACHE_BYTES = 512L * 1024L * 1024L
        const val MAX_CACHE_AGE_MS = 7L * 24L * 60L * 60L * 1000L
        const val WORK_DIRECTORY_MAX_AGE_MS = 24L * 60L * 60L * 1000L

        val CSD_KEYS = arrayOf("csd-0", "csd-1", "csd-2")
    }
}

// -------------------------------------------------------------------------------------------------
// Pure timeline math and MediaFormat helpers
// -------------------------------------------------------------------------------------------------

/** Output timestamps and total duration for a reversed frame sequence. */
internal data class NleReversedTimeline(
    val timestampsUs: LongArray,
    val totalDurationUs: Long,
)

/**
 * Maps forward sample timestamps to increasing reversed timestamps.
 *
 * For strictly increasing forward timestamps the frame originally shown during `[p[i], p[i+1])`
 * is emitted during `[T - p[i+1], T - p[i])`, where `T` is the forward duration. This keeps
 * variable-frame-rate timing intact and yields uniform spacing for constant-frame-rate input. If
 * the forward timestamps are not strictly increasing, frames are spaced uniformly using the frame
 * rate (or the average delta / track duration) so the result is still muxable and has the right
 * duration.
 */
internal fun nleReversedTimeline(
    sampleTimesUs: LongArray,
    trackDurationUs: Long,
    frameRate: Float,
): NleReversedTimeline {
    require(sampleTimesUs.isNotEmpty()) { "A reversed timeline needs at least one sample" }
    val count = sampleTimesUs.size
    val basePts = sampleTimesUs[0]
    val normalized = LongArray(count) { sampleTimesUs[it] - basePts }
    var strictlyIncreasing = true
    for (index in 1 until count) {
        if (normalized[index] <= normalized[index - 1]) {
            strictlyIncreasing = false
            break
        }
    }
    val frameDurationUs = estimateFrameDurationUs(normalized, trackDurationUs, frameRate)
    if (!strictlyIncreasing) {
        val total = frameDurationUs * count
        return NleReversedTimeline(
            timestampsUs = LongArray(count) { it * frameDurationUs },
            totalDurationUs = total,
        )
    }
    val lastPts = normalized[count - 1]
    val inferredLastDuration = if (count >= 2) {
        (normalized[count - 1] - normalized[count - 2]).coerceAtLeast(1L)
    } else {
        frameDurationUs
    }
    val lastDuration = if (trackDurationUs > lastPts) {
        trackDurationUs - lastPts
    } else {
        inferredLastDuration
    }
    val total = lastPts + lastDuration
    val timestamps = LongArray(count) { outputIndex ->
        // outputIndex 0 is the original last frame and starts at 0.
        val boundary = if (outputIndex == 0) total else normalized[count - outputIndex]
        total - boundary
    }
    return NleReversedTimeline(timestampsUs = timestamps, totalDurationUs = total)
}

private fun estimateFrameDurationUs(
    normalizedPtsUs: LongArray,
    trackDurationUs: Long,
    frameRate: Float,
): Long {
    if (frameRate.isFinite() && frameRate > 0.01f) {
        val fromRate = (1_000_000.0 / frameRate).roundToLong()
        if (fromRate > 0L) return fromRate
    }
    val count = normalizedPtsUs.size
    if (count >= 2) {
        val averageDelta = (normalizedPtsUs[count - 1] - normalizedPtsUs[0]) / (count - 1)
        if (averageDelta > 0L) return averageDelta
    }
    if (trackDurationUs > 0L) {
        return (trackDurationUs / count).coerceAtLeast(1L)
    }
    return DEFAULT_FRAME_DURATION_US
}

private const val DEFAULT_FRAME_DURATION_US = 33_333L

internal fun allIntraBitrate(
    width: Int,
    height: Int,
    frameRate: Float,
    sourceBitrate: Int,
): Int {
    val safeWidth = width.coerceAtLeast(1)
    val safeHeight = height.coerceAtLeast(1)
    val fps = if (frameRate.isFinite() && frameRate > 0f) frameRate.coerceIn(1f, 120f) else 30f
    val pixelRate = safeWidth.toDouble() * safeHeight.toDouble() * fps.toDouble()
    val fromPixels = pixelRate * ALL_INTRA_BITS_PER_PIXEL
    val fromSource = if (sourceBitrate > 0) sourceBitrate * ALL_INTRA_BITRATE_MULTIPLIER else 0.0
    return maxOf(fromPixels, fromSource, MIN_ALL_INTRA_BITRATE.toDouble())
        .coerceAtMost(MAX_ALL_INTRA_BITRATE.toDouble())
        .toInt()
}

private const val ALL_INTRA_BITRATE_MULTIPLIER = 4.0
private const val ALL_INTRA_BITS_PER_PIXEL = 0.12
private const val MIN_ALL_INTRA_BITRATE = 2_000_000
private const val MAX_ALL_INTRA_BITRATE = 40_000_000

private fun findVideoTrack(extractor: MediaExtractor): Int? {
    for (index in 0 until extractor.trackCount) {
        val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
        if (mime != null && mime.startsWith("video/", ignoreCase = true)) return index
    }
    return null
}

private fun findAudioTrack(extractor: MediaExtractor): Int? {
    for (index in 0 until extractor.trackCount) {
        val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
        if (mime != null && mime.startsWith("audio/", ignoreCase = true)) return index
    }
    return null
}

/**
 * First frame index in a chunk starting at [ptsUs] whose timestamp is at or after [targetUs].
 * Frame `j` is shown at `ptsUs + j * 1e6 / sampleRate`; returns 0 when the chunk already starts
 * inside the requested range.
 */
private fun firstFrameAtOrAfter(ptsUs: Long, targetUs: Long, sampleRate: Int): Long {
    if (targetUs <= ptsUs) return 0L
    val numerator = (targetUs - ptsUs) * sampleRate.toLong()
    return (numerator + 999_999L) / 1_000_000L
}

/** Number of frames from the start of a chunk at [ptsUs] whose timestamp is strictly before [endUs]. */
private fun frameCountBefore(ptsUs: Long, endUs: Long, sampleRate: Int): Long {
    if (endUs <= ptsUs) return 0L
    val numerator = (endUs - ptsUs) * sampleRate.toLong()
    return (numerator + 999_999L) / 1_000_000L
}

private data class ExtractorSampleRead(
    val size: Int,
    val buffer: ByteBuffer,
)

/**
 * Reads one sample, growing the direct buffer if the extractor rejects it as too small.
 *
 * `MediaExtractor.getSampleSize()` only exists on API 28+, while the app supports API 26. On older
 * devices the initial buffer may be too small for a large encoded frame, so retry with a doubled
 * buffer instead of relying on the API-28 accessor.
 */
private fun readSampleDataGrowing(
    extractor: MediaExtractor,
    initialBuffer: ByteBuffer,
    maxBytes: Long,
): ExtractorSampleRead {
    var buffer = initialBuffer
    while (true) {
        try {
            return ExtractorSampleRead(extractor.readSampleData(buffer, 0), buffer)
        } catch (error: IllegalArgumentException) {
            if (buffer.capacity().toLong() >= maxBytes) {
                throw NleReverseException("媒体样本过大，无法倒放", error)
            }
            val nextCapacity = (buffer.capacity().toLong() * 2L)
                .coerceAtMost(maxBytes)
                .toInt()
                .coerceAtLeast(buffer.capacity() + 1)
            buffer = ByteBuffer.allocateDirect(nextCapacity)
                .order(ByteOrder.nativeOrder())
        }
    }
}

/** `getSampleSize()` is API 28+; older devices rely on [readSampleDataGrowing] instead. */
private fun MediaExtractor.sampleSizeIfAvailable(): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) sampleSize else -1L

private fun initialSampleBufferSize(format: MediaFormat): Int {
    val declared = format.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0
    return maxOf(INITIAL_SAMPLE_BUFFER_BYTES, minOf(declared, 16 * 1024 * 1024))
}

private const val INITIAL_SAMPLE_BUFFER_BYTES = 1 shl 20

private fun MediaFormat.intOrNull(key: String): Int? =
    if (!containsKey(key)) null else runCatching { getInteger(key) }.getOrNull()

private fun MediaFormat.longOrNull(key: String): Long? =
    if (!containsKey(key)) null else runCatching { getLong(key) }.getOrNull()

private fun MediaFormat.floatOrNull(key: String): Float? {
    if (!containsKey(key)) return null
    return runCatching { getFloat(key) }.getOrNull()
        ?: runCatching { getInteger(key).toFloat() }.getOrNull()
}

private fun MediaFormat.stringOrNull(key: String): String? =
    if (!containsKey(key)) null else runCatching { getString(key) }.getOrNull()

private fun MediaFormat.byteBufferOrNull(key: String): ByteBuffer? =
    if (!containsKey(key)) null else runCatching { getByteBuffer(key) }.getOrNull()

/**
 * MediaCodec fallback that produces an all-intra H.264 stream straight from the source range.
 *
 * The decoder renders into the encoder's input surface. Samples before the requested start are
 * decoded (to satisfy dependencies) but not rendered; the first sample at or after the end
 * terminates input. Every rendered frame requests a sync frame so the encoder emits an IDR even on
 * devices that ignore `i-frame-interval = 0`.
 */
private class MediaCodecAllIntraSession(
    private val context: Context,
    private val sourceUri: Uri,
    private val startUs: Long,
    private val endUs: Long,
    private val outputFile: File,
    private val fallbackBitrate: Int,
    private val onProgress: (Float) -> Unit,
) {
    private var extractor: MediaExtractor? = null
    private var decoder: MediaCodec? = null
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var muxerTrackIndex = -1
    private var muxerStarted = false
    private var encoderEnded = false
    private val decoderInfo = MediaCodec.BufferInfo()
    private val encoderInfo = MediaCodec.BufferInfo()

    fun run() {
        val expectedMs = ((endUs - startUs) / 1_000L).coerceAtLeast(1L)
        val timeoutNs = (expectedMs * 10L + 60_000L) * 1_000_000L
        val startedNs = System.nanoTime()
        var lastProgressNs = 0L
        try {
            val ex = MediaExtractor()
            extractor = ex
            ex.setDataSource(context, sourceUri, null)
            val trackIndex = findVideoTrack(ex)
                ?: throw NleReverseException("源视频没有视频轨道，无法倒放")
            val inputFormat = ex.getTrackFormat(trackIndex)
            ex.selectTrack(trackIndex)
            val mime = inputFormat.stringOrNull(MediaFormat.KEY_MIME)
                ?: throw NleReverseException("源视频缺少编码格式信息")
            val width = inputFormat.intOrNull(MediaFormat.KEY_WIDTH) ?: 0
            val height = inputFormat.intOrNull(MediaFormat.KEY_HEIGHT) ?: 0
            if (width <= 0 || height <= 0) throw NleReverseException("无法读取源视频尺寸")
            val rotation = inputFormat.intOrNull(MediaFormat.KEY_ROTATION) ?: 0
            val frameRate = inputFormat.floatOrNull(MediaFormat.KEY_FRAME_RATE) ?: 0f
            val sourceBitrate = inputFormat.intOrNull(MediaFormat.KEY_BIT_RATE) ?: 0
            val fps = if (frameRate.isFinite() && frameRate > 0f) {
                frameRate.roundToInt().coerceIn(1, 120)
            } else {
                30
            }
            val bitrate = if (sourceBitrate > 0) {
                allIntraBitrate(width, height, frameRate, sourceBitrate)
            } else {
                fallbackBitrate
            }
            val enc = createEncoder(width, height, fps, bitrate)
            encoder = enc
            val inputSurface = enc.createInputSurface()
            enc.start()
            val dec = MediaCodec.createDecoderByType(mime)
            decoder = dec
            dec.configure(inputFormat, inputSurface, null, 0)
            dec.start()
            val mux = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            if (rotation != 0) mux.setOrientationHint(rotation)

            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var inputDone = false
            var decoderDone = false
            var lastRenderedUs = startUs
            val rangeUs = (endUs - startUs).coerceAtLeast(1L)
            val ioTimeoutUs = 10_000L
            while (!encoderEnded) {
                if (System.nanoTime() - startedNs > timeoutNs) {
                    throw NleReverseException("视频倒放转码超时")
                }
                // 1. Feed the decoder. Samples outside [startUs, endUs) are never queued, except
                //    for the pre-start samples needed to decode from the preceding sync frame.
                if (!inputDone) {
                    val inIndex = dec.dequeueInputBuffer(ioTimeoutUs)
                    if (inIndex >= 0) {
                        val inputBuffer = dec.getInputBuffer(inIndex)
                            ?: throw NleReverseException("视频解码器未提供输入缓冲区")
                        inputBuffer.clear()
                        val sampleTimeUs = ex.sampleTime
                        if (sampleTimeUs < 0L || sampleTimeUs >= endUs) {
                            dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val sampleSize = ex.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                dec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(inIndex, 0, sampleSize, sampleTimeUs, 0)
                                ex.advance()
                            }
                        }
                    }
                }
                // 2. Drain encoder output first so the input surface queue keeps moving.
                drainEncoder(if (decoderDone) ioTimeoutUs else 0L)
                if (encoderEnded) break
                // 3. Drain decoder output; render frames inside the requested range to the encoder.
                if (!decoderDone) {
                    val outIndex = dec.dequeueOutputBuffer(decoderInfo, ioTimeoutUs)
                    when {
                        outIndex >= 0 -> {
                            if (decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                dec.releaseOutputBuffer(outIndex, false)
                                decoderDone = true
                                enc.signalEndOfInputStream()
                            } else {
                                val ptsUs = decoderInfo.presentationTimeUs
                                val shouldRender = ptsUs >= startUs && ptsUs < endUs
                                if (shouldRender) {
                                    requestSyncFrame(enc)
                                    dec.releaseOutputBuffer(outIndex, true)
                                    lastRenderedUs = ptsUs
                                } else {
                                    dec.releaseOutputBuffer(outIndex, false)
                                }
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                        else -> Unit
                    }
                }
                val nowNs = System.nanoTime()
                if (nowNs - lastProgressNs >= PROGRESS_INTERVAL_NS) {
                    lastProgressNs = nowNs
                    onProgress(((lastRenderedUs - startUs).toFloat() / rangeUs).coerceIn(0f, 0.99f))
                }
            }
            drainEncoder(0L)
            if (!muxerStarted) throw NleReverseException("视频倒放转码未产生输出")
            mux.stop()
            muxer = null
            onProgress(1f)
        } finally {
            release()
        }
    }

    private fun createEncoder(width: Int, height: Int, fps: Int, bitrate: Int): MediaCodec {
        // Media3 sends i-frame-interval as a float on API 25+; some encoders only accept the
        // integer form, so retry with setInteger(0) if configure rejects the float variant.
        var lastError: Exception? = null
        for (useFloatInterval in booleanArrayOf(true, false)) {
            val format = MediaFormat.createVideoFormat(VIDEO_MIME_TYPE, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                if (useFloatInterval) {
                    setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 0f)
                } else {
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching { setInteger("max-bframes", 0) }
                }
            }
            val candidate = MediaCodec.createEncoderByType(VIDEO_MIME_TYPE)
            try {
                candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return candidate
            } catch (error: Exception) {
                lastError = error
                runCatching { candidate.release() }
            }
        }
        throw NleReverseException("无法配置全关键帧视频编码器：${lastError?.message ?: "未知错误"}", lastError)
    }

    private fun drainEncoder(timeoutUs: Long) {
        val enc = encoder ?: return
        while (true) {
            val outIndex = enc.dequeueOutputBuffer(encoderInfo, timeoutUs)
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw NleReverseException("视频编码器输出格式发生变化")
                val mux = muxer ?: throw NleReverseException("视频封装器未初始化")
                muxerTrackIndex = mux.addTrack(enc.outputFormat)
                mux.start()
                muxerStarted = true
                continue
            }
            if (outIndex < 0) continue
            val info = encoderInfo
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            val isEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0 && !isConfig) {
                if (!muxerStarted) {
                    val mux = muxer ?: throw NleReverseException("视频封装器未初始化")
                    muxerTrackIndex = mux.addTrack(enc.outputFormat)
                    mux.start()
                    muxerStarted = true
                }
                val outputBuffer = enc.getOutputBuffer(outIndex)
                    ?: throw NleReverseException("视频编码器未提供输出缓冲区")
                outputBuffer.position(info.offset)
                outputBuffer.limit(info.offset + info.size)
                val mux = muxer ?: throw NleReverseException("视频封装器已释放")
                mux.writeSampleData(muxerTrackIndex, outputBuffer, info)
            }
            enc.releaseOutputBuffer(outIndex, false)
            if (isEnd) {
                encoderEnded = true
                return
            }
        }
    }

    private fun requestSyncFrame(enc: MediaCodec) {
        runCatching {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            enc.setParameters(params)
        }
    }

    private fun release() {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        encoder = null
        muxer?.let { mux ->
            runCatching { mux.stop() }
            runCatching { mux.release() }
        }
        muxer = null
        runCatching { extractor?.release() }
        extractor = null
    }

    private companion object {
        const val VIDEO_MIME_TYPE = "video/avc"
        const val PROGRESS_INTERVAL_NS = 100_000_000L
    }
}
