@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.annotation.SuppressLint
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Upper bound for the PCM bytes buffered during audio reversal ([PcmFrameBuffer], shared by
 * [ReversingAudioProcessor] and file-based audio reversal). 128 MiB is about 11.6 minutes of 48 kHz
 * stereo 16-bit audio (23.3 minutes of mono). Longer clips fail with a clear error instead of
 * exhausting the heap; callers that allow arbitrary clip lengths should reject reversing audio above
 * this limit before export.
 */
internal const val NLE_MAX_REVERSE_AUDIO_BYTES: Long = 128L * 1024L * 1024L

/** Below this distance from 1.0 the pitch helper skips Sonic instead of running a near no-op. */
private const val NLE_PITCH_NO_CHANGE_EPSILON = 1e-4f

/** Frames copied into each direct output buffer. */
private const val REVERSE_OUTPUT_CHUNK_BYTES = 64 * 1024

/**
 * Reverses a PCM 16-bit audio stream by whole frames (all channels of one sample stay together).
 *
 * Media3 has no reverse audio processor, so the stream is buffered until [queueEndOfStream] and
 * then emitted in reverse frame order. Input is stored in fixed-size chunks and the reversed
 * output is produced lazily one chunk at a time; peak memory is therefore the buffered PCM plus
 * one output chunk (rather than two full copies). Buffering the whole clip is required because
 * the last frame is the first output frame.
 *
 * The processor keeps the input format unchanged, so duration and channel layout are preserved.
 * The audio pipeline feeds it already-clipped samples, which means a clip range reverses exactly
 * that range rather than the whole source file.
 *
 * **Known limitation (Media3 1.12):** this processor is not used by the NLE export/preview pipeline.
 * A processor that emits nothing until EOS deadlocks Media3 Transformer's `AudioGraph` (verified on
 * the emulator with both AAC and WAV sources), so [NleReverseRenderer.reversedAudio] reverses audio
 * to an M4A file instead. The class is kept as a unit-tested reference implementation; do not add it
 * to a Transformer/Composition audio effects list.
 */
// BaseAudioProcessor's internal output/ended state cannot express "buffer everything, emit after
// EOS", so getOutput()/isEnded() are implemented from scratch; the class is a reference/test
// implementation and is deliberately not used inside Transformer's AudioGraph.
@SuppressLint("MissingSuperCall")
internal class ReversingAudioProcessor(
    private val maxBufferedBytes: Long = NLE_MAX_REVERSE_AUDIO_BYTES,
) : BaseAudioProcessor() {
    init {
        require(maxBufferedBytes > 0L) { "maxBufferedBytes must be positive" }
    }

    private var buffer: PcmFrameBuffer? = null
    private var frameSize = 0
    private var outputChunkFrames = 1
    private var frameScratch: ByteArray? = null

    private var nextFrameToEmit = -1L
    private var currentOutput: ByteBuffer? = null
    private var eosReceived = false

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.channelCount <= 0 ||
            inputAudioFormat.bytesPerFrame <= 0
        ) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        clearBufferedAudio()
        frameSize = inputAudioFormat.bytesPerFrame
        outputChunkFrames = maxOf(1, REVERSE_OUTPUT_CHUNK_BYTES / frameSize)
        frameScratch = ByteArray(frameSize)
        buffer = PcmFrameBuffer(frameSize, maxBufferedBytes)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!isActive || eosReceived) {
            // Media3 only calls active processors; consuming the buffer keeps direct unit-test
            // callers from observing a partially consumed input.
            inputBuffer.position(inputBuffer.limit())
            return
        }
        if (!inputBuffer.hasRemaining()) return
        val store = buffer ?: throw IllegalStateException("ReversingAudioProcessor is not configured")
        store.append(inputBuffer)
    }

    override fun onQueueEndOfStream() {
        eosReceived = true
        // A trailing partial frame cannot be reversed as audio; drop it rather than emitting
        // misaligned bytes to downstream processors.
        val frameCount = buffer?.frameCount ?: 0L
        nextFrameToEmit = frameCount - 1L
        if (frameCount == 0L) buffer?.clear()
    }

    override fun getOutput(): ByteBuffer {
        val pending = currentOutput
        if (pending != null && pending.hasRemaining()) return pending
        currentOutput = null
        if (!eosReceived || nextFrameToEmit < 0L || frameSize <= 0) return AudioProcessor.EMPTY_BUFFER

        val store = buffer ?: return AudioProcessor.EMPTY_BUFFER
        val framesInChunk = minOf(outputChunkFrames.toLong(), nextFrameToEmit + 1L).toInt()
        val scratch = frameScratch ?: ByteArray(frameSize).also { frameScratch = it }
        val output = ByteBuffer.allocateDirect(framesInChunk * frameSize)
            .order(ByteOrder.nativeOrder())
        for (index in 0 until framesInChunk) {
            store.readFrame(nextFrameToEmit, scratch)
            nextFrameToEmit--
            output.put(scratch, 0, frameSize)
        }
        output.flip()
        currentOutput = output
        if (nextFrameToEmit < 0L) {
            // Every frame has been copied out; release the input storage before downstream
            // processors drain the final chunk so both copies are never alive together.
            store.clear()
        }
        return output
    }

    override fun isEnded(): Boolean =
        eosReceived && nextFrameToEmit < 0L && currentOutput?.hasRemaining() != true

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        clearBufferedAudio()
    }

    override fun onReset() {
        clearBufferedAudio()
        frameSize = 0
        outputChunkFrames = 1
        frameScratch = null
    }

    private fun clearBufferedAudio() {
        buffer?.clear()
        nextFrameToEmit = -1L
        currentOutput = null
        eosReceived = false
    }
}

/**
 * Chunked, frame-oriented PCM storage shared by the reverse audio processor and file-based audio
 * reversal.
 *
 * Input is stored in fixed-size chunks so the whole clip never needs one contiguous allocation and
 * a growing buffer never has to copy its contents. Chunks are filled to exactly
 * [PCM_INPUT_CHUNK_BYTES] except for the last one, so a logical byte offset maps directly onto
 * (chunk index, offset) and frames that straddle chunk boundaries are read in two pieces.
 *
 * The byte limit guards against unbounded memory growth; exceeding it throws [IllegalStateException]
 * with a clear message instead of letting the heap run out.
 */
internal class PcmFrameBuffer(
    private val frameSize: Int,
    private val maxBytes: Long = NLE_MAX_REVERSE_AUDIO_BYTES,
) {
    init {
        require(frameSize > 0) { "frameSize must be positive" }
        require(maxBytes > 0L) { "maxBytes must be positive" }
    }

    private val chunks = ArrayList<ByteArray>()
    private var currentChunk: ByteArray? = null
    private var currentChunkUsed = 0
    private var totalBytes = 0L

    /** Number of complete frames currently buffered; a trailing partial frame is not counted. */
    val frameCount: Long
        get() = totalBytes / frameSize

    val byteCount: Long
        get() = totalBytes

    /** Appends all remaining bytes of [source], consuming it. */
    fun append(source: ByteBuffer) {
        if (!source.hasRemaining()) return
        reserve(source.remaining())
        var chunk = currentChunk
        while (source.hasRemaining()) {
            if (chunk == null || currentChunkUsed == PCM_INPUT_CHUNK_BYTES) {
                chunk = ByteArray(PCM_INPUT_CHUNK_BYTES)
                chunks.add(chunk)
                currentChunk = chunk
                currentChunkUsed = 0
            }
            val copy = minOf(source.remaining(), PCM_INPUT_CHUNK_BYTES - currentChunkUsed)
            source.get(chunk, currentChunkUsed, copy)
            currentChunkUsed += copy
            totalBytes += copy
        }
    }

    /** Appends a byte range; [length] does not need to be frame aligned until the final stream end. */
    fun append(bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        reserve(length)
        var sourceOffset = offset
        var remaining = length
        var chunk = currentChunk
        while (remaining > 0) {
            if (chunk == null || currentChunkUsed == PCM_INPUT_CHUNK_BYTES) {
                chunk = ByteArray(PCM_INPUT_CHUNK_BYTES)
                chunks.add(chunk)
                currentChunk = chunk
                currentChunkUsed = 0
            }
            val copy = minOf(remaining, PCM_INPUT_CHUNK_BYTES - currentChunkUsed)
            System.arraycopy(bytes, sourceOffset, chunk, currentChunkUsed, copy)
            currentChunkUsed += copy
            sourceOffset += copy
            remaining -= copy
            totalBytes += copy
        }
    }

    /** Copies complete frame [frameIndex] into [destination] (which must be at least frameSize). */
    fun readFrame(frameIndex: Long, destination: ByteArray) {
        require(frameIndex >= 0L && frameIndex < frameCount) { "frameIndex out of range" }
        var logicalOffset = frameIndex * frameSize
        var written = 0
        while (written < frameSize) {
            val chunkIndex = (logicalOffset / PCM_INPUT_CHUNK_BYTES).toInt()
            val offsetInChunk = (logicalOffset % PCM_INPUT_CHUNK_BYTES).toInt()
            val chunk = chunks[chunkIndex]
            val copy = minOf(frameSize - written, PCM_INPUT_CHUNK_BYTES - offsetInChunk)
            System.arraycopy(chunk, offsetInChunk, destination, written, copy)
            written += copy
            logicalOffset += copy
        }
    }

    /** Drops every buffered byte and releases the chunk arrays. */
    fun clear() {
        chunks.clear()
        currentChunk = null
        currentChunkUsed = 0
        totalBytes = 0L
    }

    private fun reserve(additionalBytes: Int) {
        val next = totalBytes + additionalBytes
        if (next > maxBytes) {
            throw IllegalStateException(
                "Audio clip is too long to reverse: more than " +
                    "${maxBytes / (1024L * 1024L)} MiB of PCM",
            )
        }
    }

    private companion object {
        const val PCM_INPUT_CHUNK_BYTES = 64 * 1024
    }
}

/**
 * Builds the pitch-shifting audio processor for an NLE audio clip.
 *
 * Returns `null` when no pitch change is needed (pitch at 1.0, or a non-positive/non-finite value
 * that cannot mean "shift up or down"), so callers can simply omit the processor. Positive pitches
 * are clamped to [NLE_MIN_AUDIO_PITCH]..[NLE_MAX_AUDIO_PITCH]; the returned [SonicAudioProcessor]
 * preserves duration and only changes pitch (speed remains handled by Media3's speed parameters).
 *
 * Sonic accepts any positive pitch; the 0.25×–4× range matches the clip speed range. At the
 * extremes Sonic's pitch-period search (65–400 Hz) still tracks a 440 Hz tone (measured at 110 Hz
 * and 1760 Hz), though very large shifts inevitably sound more synthetic.
 *
 * Sonic supports one or two channels, so for sources with more channels the caller must place the
 * existing channel-mixing processor before this one in the audio effects list.
 */
internal fun nlePitchAudioProcessor(pitch: Float): AudioProcessor? {
    if (!pitch.isFinite() || pitch <= 0f) return null
    val clamped = pitch.coerceIn(NLE_MIN_AUDIO_PITCH, NLE_MAX_AUDIO_PITCH)
    if (abs(clamped - 1f) < NLE_PITCH_NO_CHANGE_EPSILON) return null
    return SonicAudioProcessor().apply { setPitch(clamped) }
}
