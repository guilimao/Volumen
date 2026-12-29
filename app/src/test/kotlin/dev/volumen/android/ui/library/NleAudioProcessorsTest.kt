package dev.volumen.android.ui.library

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.SonicAudioProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the reverse and pitch audio processors. Media3's PCM audio processors are pure
 * Java, so they can be driven with synthetic PCM frames without an emulator.
 */
class NleAudioProcessorsTest {
    private val monoFormat = AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)
    private val stereoFormat = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun monoPcm16FramesAreReversedExactly() {
        val processor = configuredReversingProcessor(monoFormat)
        val input = pcm16(1, 2, 3, 4, 5, 6, 7, 8)

        feed(processor, input)
        processor.queueEndOfStream()

        assertFalse("Output is only available after EOS is consumed", processor.isEnded)
        val output = drain(processor)
        assertTrue(processor.isEnded)
        assertArrayEquals(pcm16(8, 7, 6, 5, 4, 3, 2, 1), output)
    }

    @Test
    fun stereoFramesKeepTheirChannelOrder() {
        val processor = configuredReversingProcessor(stereoFormat)
        // Frames: (1,2), (3,4), (5,6)
        val input = pcm16(1, 2, 3, 4, 5, 6)

        feed(processor, input)
        processor.queueEndOfStream()
        val output = drain(processor)

        // Frames must become (5,6), (3,4), (1,2), never a flat byte/sample reversal.
        assertArrayEquals(pcm16(5, 6, 3, 4, 1, 2), output)
    }

    @Test
    fun framesSplitAcrossInputBuffersAreReassembled() {
        val processor = configuredReversingProcessor(monoFormat)
        val input = pcm16(10, 20, 30, 40, 50, 60, 70, 80)

        // Odd chunk sizes cut frames in half between queueInput calls.
        feed(processor, input, chunkSize = 3)
        processor.queueEndOfStream()
        val output = drain(processor)

        assertArrayEquals(pcm16(80, 70, 60, 50, 40, 30, 20, 10), output)
    }

    @Test
    fun byteByByteInputProducesTheSameReversal() {
        val processor = configuredReversingProcessor(stereoFormat)
        val input = pcm16(1, 2, 3, 4, 5, 6)

        feed(processor, input, chunkSize = 1)
        processor.queueEndOfStream()
        val output = drain(processor)

        assertArrayEquals(pcm16(5, 6, 3, 4, 1, 2), output)
    }

    @Test
    fun trailingPartialFrameIsDropped() {
        val processor = configuredReversingProcessor(monoFormat)
        val input = pcm16(1, 2, 3) + byteArrayOf(0x7F)

        feed(processor, input)
        processor.queueEndOfStream()
        val output = drain(processor)

        assertArrayEquals(pcm16(3, 2, 1), output)
    }

    @Test
    fun emptyInputEndsImmediatelyWithoutOutput() {
        val processor = configuredReversingProcessor(monoFormat)

        processor.queueEndOfStream()

        assertTrue(processor.isEnded)
        assertFalse(processor.getOutput().hasRemaining())
        assertTrue(processor.isEnded)
    }

    @Test
    fun eosIsNotReportedUntilTheBufferedOutputIsConsumed() {
        val processor = configuredReversingProcessor(monoFormat)
        feed(processor, pcm16(1, 2, 3, 4))
        processor.queueEndOfStream()

        val output = processor.getOutput()
        assertTrue(output.hasRemaining())
        assertFalse("Buffered frames still have to be consumed", processor.isEnded)

        val bytes = ByteArray(output.remaining())
        output.get(bytes)
        assertArrayEquals(pcm16(4, 3, 2, 1), bytes)
        assertTrue(processor.isEnded)
        assertFalse(processor.getOutput().hasRemaining())
    }

    @Test
    fun singleFrameIsReversedToItself() {
        val processor = configuredReversingProcessor(stereoFormat)
        feed(processor, pcm16(123, -456))
        processor.queueEndOfStream()

        assertArrayEquals(pcm16(123, -456), drain(processor))
    }

    @Test
    fun flushDiscardsBufferedAudioFromThePreviousStream() {
        val processor = configuredReversingProcessor(monoFormat)
        feed(processor, pcm16(1, 2, 3, 4))

        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        // A flush keeps the configured format (Media3 reuses the processor for the next item)
        // but must drop the audio buffered for the previous stream.
        assertTrue(processor.isActive)

        feed(processor, pcm16(5, 6, 7, 8))
        processor.queueEndOfStream()

        assertArrayEquals(pcm16(8, 7, 6, 5), drain(processor))
    }

    @Test
    fun resetDeactivatesTheProcessorAndDropsItsBuffer() {
        val processor = configuredReversingProcessor(monoFormat)
        feed(processor, pcm16(1, 2, 3, 4))

        processor.reset()
        assertFalse(processor.isActive)
        assertFalse(processor.isEnded)

        assertEquals(monoFormat, processor.configure(monoFormat))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        feed(processor, pcm16(9, 10))
        processor.queueEndOfStream()

        assertArrayEquals(pcm16(10, 9), drain(processor))
    }

    @Test
    fun multiChunkStreamReversesFramesAcrossStorageAndOutputChunks() {
        // 3 channels => 6-byte frames. 64 KiB chunks are not divisible by 6, so frames straddle
        // storage chunk boundaries, and 180 000 bytes span several 64 KiB output chunks.
        val format = AudioFormat(48_000, 3, C.ENCODING_PCM_16BIT)
        val processor = configuredReversingProcessor(format)
        val frameCount = 30_000
        val input = ByteArray(frameCount * 6)
        val buffer = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frameCount) {
            for (channel in 0 until 3) {
                buffer.putShort(((frame * 7 + channel * 3) % 30_000 - 15_000).toShort())
            }
        }

        feed(processor, input, chunkSize = 1_003)
        processor.queueEndOfStream()
        val output = drain(processor)

        assertArrayEquals(reverseFrames(input, 6), output)
    }

    @Test
    fun oversizedInputFailsBeforeBufferingMoreThanTheLimit() {
        val processor = configuredReversingProcessor(monoFormat, maxBufferedBytes = 8)
        feed(processor, pcm16(1, 2, 3, 4))

        val error = assertThrows(IllegalStateException::class.java) {
            feed(processor, pcm16(5, 6))
        }
        assertTrue(error.message.orEmpty().contains("too long to reverse"))
    }

    @Test
    fun nonPcm16FormatsAreRejected() {
        val processor = ReversingAudioProcessor()
        assertThrows(UnhandledAudioFormatException::class.java) {
            processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT))
        }
        assertFalse(processor.isActive)

        assertThrows(UnhandledAudioFormatException::class.java) {
            processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_8BIT))
        }
        assertFalse(processor.isActive)
    }

    @Test
    fun zeroChannelFormatIsRejected() {
        val processor = ReversingAudioProcessor()
        assertThrows(UnhandledAudioFormatException::class.java) {
            processor.configure(AudioFormat(44_100, 0, C.ENCODING_PCM_16BIT))
        }
        assertFalse(processor.isActive)
    }

    @Test
    fun pitchHelperSkipsNoOpAndInvalidPitches() {
        assertNull(nlePitchAudioProcessor(1f))
        assertNull(nlePitchAudioProcessor(1.00001f))
        assertNull(nlePitchAudioProcessor(0f))
        assertNull(nlePitchAudioProcessor(-1.5f))
        assertNull(nlePitchAudioProcessor(Float.NaN))
        assertNull(nlePitchAudioProcessor(Float.POSITIVE_INFINITY))
    }

    @Test
    fun pitchHelperBuildsSonicForChangedPitches() {
        for (pitch in listOf(0.25f, 0.5f, 0.8f, 1.25f, 2f, 4f)) {
            val processor = nlePitchAudioProcessor(pitch)
            assertNotNull("pitch=$pitch", processor)
            assertTrue("pitch=$pitch", processor is SonicAudioProcessor)
        }
    }

    @Test
    fun pitchTwoDoublesTheFrequencyOfATone() {
        val tone = sinePcm16(frequencyHz = 440.0, durationSeconds = 1.0, sampleRate = 44_100)
        val output = runProcessor(nlePitchAudioProcessor(2f)!!, monoFormat, tone)

        val measured = measureFrequencyHz(samples16(output), 44_100)
        assertEquals(880.0, measured, 880.0 * 0.05)
    }

    @Test
    fun pitchIsClampedToTheSupportedRange() {
        val tone = sinePcm16(frequencyHz = 440.0, durationSeconds = 1.0, sampleRate = 44_100)

        // 5.0 clamps to 4.0 => 1760 Hz; 0.1 clamps to 0.25 => 110 Hz.
        val high = runProcessor(nlePitchAudioProcessor(5f)!!, monoFormat, tone)
        val low = runProcessor(nlePitchAudioProcessor(0.1f)!!, monoFormat, tone)

        assertEquals(1760.0, measureFrequencyHz(samples16(high), 44_100), 1760.0 * 0.05)
        assertEquals(110.0, measureFrequencyHz(samples16(low), 44_100), 110.0 * 0.05)
    }

    @Test
    fun pitchExtremesStayUsableAcrossTheWidenedRange() {
        val tone = sinePcm16(frequencyHz = 440.0, durationSeconds = 1.0, sampleRate = 44_100)

        // 0.25× and 4× are the widened UI limits; Sonic still tracks the 440 Hz tone at both ends.
        val low = runProcessor(nlePitchAudioProcessor(0.25f)!!, monoFormat, tone)
        val high = runProcessor(nlePitchAudioProcessor(4f)!!, monoFormat, tone)

        assertEquals(110.0, measureFrequencyHz(samples16(low), 44_100), 110.0 * 0.05)
        assertEquals(1760.0, measureFrequencyHz(samples16(high), 44_100), 1760.0 * 0.05)
    }

    private fun configuredReversingProcessor(
        format: AudioFormat,
        maxBufferedBytes: Long = NLE_MAX_REVERSE_AUDIO_BYTES,
    ): ReversingAudioProcessor {
        val processor = ReversingAudioProcessor(maxBufferedBytes)
        assertEquals(format, processor.configure(format))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        return processor
    }

    private fun feed(processor: AudioProcessor, bytes: ByteArray, chunkSize: Int = bytes.size) {
        var offset = 0
        while (offset < bytes.size) {
            val size = minOf(chunkSize, bytes.size - offset)
            val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(bytes, offset, size)
            buffer.flip()
            processor.queueInput(buffer)
            assertEquals("queueInput must consume its input", 0, buffer.remaining())
            offset += size
        }
    }

    private fun drain(processor: AudioProcessor): ByteArray {
        val output = ByteArrayOutputStream()
        var idleReads = 0
        while (true) {
            val buffer = processor.getOutput()
            if (buffer.hasRemaining()) {
                idleReads = 0
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                output.write(bytes)
            } else {
                if (processor.isEnded) break
                idleReads++
                check(idleReads <= 4) { "Processor neither produced output nor ended" }
            }
        }
        return output.toByteArray()
    }

    private fun runProcessor(
        processor: AudioProcessor,
        format: AudioFormat,
        input: ByteArray,
        chunkSize: Int = 4_096,
    ): ByteArray {
        assertEquals(format, processor.configure(format))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val output = ByteArrayOutputStream()
        var offset = 0
        while (offset < input.size) {
            val size = minOf(chunkSize, input.size - offset)
            val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(input, offset, size)
            buffer.flip()
            processor.queueInput(buffer)
            assertEquals(0, buffer.remaining())
            offset += size
            drainAvailable(processor, output)
        }
        processor.queueEndOfStream()
        var idleReads = 0
        while (true) {
            if (drainAvailable(processor, output)) {
                idleReads = 0
            } else if (processor.isEnded) {
                break
            } else {
                idleReads++
                check(idleReads <= 8) { "Processor neither produced output nor ended after EOS" }
            }
        }
        return output.toByteArray()
    }

    /** Appends every currently available output buffer; returns whether anything was read. */
    private fun drainAvailable(processor: AudioProcessor, output: ByteArrayOutputStream): Boolean {
        var readAny = false
        while (true) {
            val buffer = processor.getOutput()
            if (!buffer.hasRemaining()) break
            readAny = true
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            output.write(bytes)
        }
        return readAny
    }

    private fun pcm16(vararg samples: Int): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) buffer.putShort(sample.toShort())
        return buffer.array()
    }

    private fun samples16(bytes: ByteArray): IntArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return IntArray(bytes.size / 2) { buffer.short.toInt() }
    }

    private fun reverseFrames(bytes: ByteArray, frameSize: Int): ByteArray {
        val frames = bytes.size / frameSize
        val result = ByteArray(frames * frameSize)
        for (frame in 0 until frames) {
            System.arraycopy(
                bytes,
                (frames - 1 - frame) * frameSize,
                result,
                frame * frameSize,
                frameSize,
            )
        }
        return result
    }

    private fun sinePcm16(frequencyHz: Double, durationSeconds: Double, sampleRate: Int): ByteArray {
        val sampleCount = (durationSeconds * sampleRate).roundToInt()
        val buffer = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until sampleCount) {
            val value = sin(2.0 * PI * frequencyHz * index / sampleRate) * 0.8 * Short.MAX_VALUE
            buffer.putShort(value.roundToInt().toShort())
        }
        return buffer.array()
    }

    /**
     * Estimates frequency from zero crossings between the first and last crossing, which ignores
     * the leading/trailing silence or latency a time-stretching processor may emit.
     */
    private fun measureFrequencyHz(samples: IntArray, sampleRate: Int): Double {
        var crossings = 0
        var firstCrossing = -1
        var lastCrossing = -1
        for (index in 1 until samples.size) {
            val previous = samples[index - 1]
            val current = samples[index]
            if ((previous < 0) != (current < 0)) {
                crossings++
                if (firstCrossing < 0) firstCrossing = index
                lastCrossing = index
            }
        }
        assertTrue("Expected an oscillating signal", crossings >= 4 && firstCrossing >= 0)
        val spanSeconds = (lastCrossing - firstCrossing).toDouble() / sampleRate
        assertTrue("Expected a measurable signal span", spanSeconds > 0.1)
        return (crossings - 1) / (2.0 * spanSeconds)
    }
}
