package dev.volumen.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegErrorMapperTest {
    @Test
    fun `maps unavailable encoders to codec errors`() {
        val error = FfmpegErrorMapper.map(
            "Unknown encoder 'missing_codec'\nError selecting an encoder\n",
            exitCode = 1,
        )

        assertEquals(ConversionException.Kind.CODEC_UNAVAILABLE, error.kind)
        assertTrue(error.message.orEmpty().contains("Error selecting an encoder"))
        assertNotNull(error.diagnostics)
    }

    @Test
    fun `maps corrupt input to unsupported media`() {
        val error = FfmpegErrorMapper.map(
            "moov atom not found\nInvalid data found when processing input",
            exitCode = 1,
        )

        assertEquals(ConversionException.Kind.UNSUPPORTED_MEDIA, error.kind)
    }

    @Test
    fun `maps filesystem and permission failures separately`() {
        assertEquals(
            ConversionException.Kind.PERMISSION_DENIED,
            FfmpegErrorMapper.map("Permission denied", 1).kind,
        )
        assertEquals(
            ConversionException.Kind.INVALID_INPUT,
            FfmpegErrorMapper.map("No such file or directory", 1).kind,
        )
        assertEquals(
            ConversionException.Kind.IO_ERROR,
            FfmpegErrorMapper.map("No space left on device", 1).kind,
        )
    }

    @Test
    fun `maps existing output and unknown failures`() {
        assertEquals(
            ConversionException.Kind.INVALID_OUTPUT,
            FfmpegErrorMapper.map("Output file exists. Specify -y to overwrite", 1).kind,
        )
        val unknown = FfmpegErrorMapper.map("Something unexpected happened", 42)
        assertEquals(ConversionException.Kind.PROCESS_FAILED, unknown.kind)
        assertTrue(unknown.message.orEmpty().contains("42"))
    }

    @Test
    fun `maps FFmpeg 8 decoder and filter failures to codec unavailable`() {
        listOf(
            "Cannot find a decoder for codec ID 12",
            "No such decoder",
            "Decoder (codec foo) not found",
            "No such filter: 'areverse'",
        ).forEach { stderr ->
            assertEquals(
                stderr,
                ConversionException.Kind.CODEC_UNAVAILABLE,
                FfmpegErrorMapper.map(stderr, 1).kind,
            )
        }
    }

    @Test
    fun `maps output format and muxer initialization failures to invalid output`() {
        listOf(
            "Unable to choose an output format for 'out.m4a'",
            "Error initializing the muxer for out.m4a: Invalid argument",
        ).forEach { stderr ->
            assertEquals(
                stderr,
                ConversionException.Kind.INVALID_OUTPUT,
                FfmpegErrorMapper.map(stderr, 1).kind,
            )
        }
    }
}
