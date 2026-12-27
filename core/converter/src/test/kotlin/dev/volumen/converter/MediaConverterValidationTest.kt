package dev.volumen.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MediaConverterValidationTest {
    @Test
    fun `animation start and duration reject negative non-finite and oversized values`() {
        listOf(
            GifOptions(startSeconds = -1.0),
            GifOptions(startSeconds = Double.NaN),
            GifOptions(startSeconds = Double.POSITIVE_INFINITY),
            GifOptions(startSeconds = 86_401.0),
            GifOptions(durationSeconds = 0.0),
            GifOptions(durationSeconds = -1.0),
            GifOptions(durationSeconds = Double.NaN),
            GifOptions(durationSeconds = Double.POSITIVE_INFINITY),
            GifOptions(durationSeconds = 86_401.0),
            GifOptions(frameDurationMillis = 0),
            GifOptions(frameDurationsMillis = listOf(200, 0)),
            GifOptions(fps = 0.0),
            GifOptions(fps = Double.NaN),
            GifOptions(speed = 0.0),
            GifOptions(speed = Double.NaN),
            GifOptions(loopCount = 0),
        ).forEach { options ->
            assertInvalid { MediaConverter.validateAnimationOptions(options, null) }
        }
    }

    @Test
    fun `range comparison rejects ranges beyond the source without overflowing`() {
        MediaConverter.validateAnimationOptions(
            GifOptions(startSeconds = 0.0, durationSeconds = 5.0),
            MediaMetadata(width = 100, height = 100, durationSeconds = 5.0),
        )
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(startSeconds = 4.9, durationSeconds = 0.25),
                MediaMetadata(width = 100, height = 100, durationSeconds = 5.0),
            )
        }
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(startSeconds = Double.MAX_VALUE, durationSeconds = Double.MAX_VALUE),
                MediaMetadata(width = 100, height = 100, durationSeconds = 5.0),
            )
        }
    }

    @Test
    fun `crop validation uses long arithmetic and checks source bounds`() {
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(crop = AnimationCrop(Int.MAX_VALUE, 0, 1, 1)),
                MediaMetadata(width = 100, height = 100),
            )
        }
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(crop = AnimationCrop(90, 0, 20, 10)),
                MediaMetadata(width = 100, height = 100),
            )
        }
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(crop = AnimationCrop(-1, 0, 10, 10)),
                MediaMetadata(width = 100, height = 100),
            )
        }
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(crop = AnimationCrop(0, 0, 0, 10)),
                MediaMetadata(width = 100, height = 100),
            )
        }
        MediaConverter.validateAnimationOptions(
            GifOptions(crop = AnimationCrop(90, 0, 10, 10)),
            MediaMetadata(width = 100, height = 100),
        )
    }

    @Test
    fun `sequence crop is checked against the fixed canvas`() {
        assertInvalid {
            MediaConverter.validateAnimationOptions(
                GifOptions(
                    maxWidth = 100,
                    maxHeight = 100,
                    useNativeResolution = false,
                    crop = AnimationCrop(0, 0, 101, 100),
                ),
                MediaMetadata(width = 200, height = 200),
                sequence = true,
            )
        }
        MediaConverter.validateAnimationOptions(
            GifOptions(
                maxWidth = 100,
                maxHeight = 100,
                useNativeResolution = false,
                crop = AnimationCrop(0, 0, 100, 100),
            ),
            MediaMetadata(width = 200, height = 200),
            sequence = true,
        )
    }

    private fun assertInvalid(block: () -> Unit) {
        val error = assertThrows(ConversionException::class.java) { block() }
        assertEquals(ConversionException.Kind.INVALID_INPUT, error.kind)
    }
}
