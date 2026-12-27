package dev.volumen.android.ui.library

import dev.volumen.converter.AnimationCrop
import dev.volumen.converter.AnimationFormat
import dev.volumen.converter.AnimationLoopMode
import dev.volumen.converter.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GifConversionConfigTest {
    @Test
    fun fullRangeIgnoresHiddenCustomStartAndDuration() {
        val config = GifConversionConfig(fullRange = true, startSeconds = 1.5, durationSeconds = 4.0)
        val options = config.toGifOptions()
        assertNull(options.startSeconds)
        assertNull(options.durationSeconds)
        assertNull(config.validationError(MediaMetadata(100, 100, durationSeconds = 2.0)))
    }

    @Test
    fun customRangePassesStartAndDurationWhenNotFullRange() {
        val config = GifConversionConfig(fullRange = false, startSeconds = 0.5, durationSeconds = 1.25)
        val options = config.toGifOptions()
        assertEquals(0.5, requireNotNull(options.startSeconds), 0.0)
        assertEquals(1.25, requireNotNull(options.durationSeconds), 0.0)
    }

    @Test
    fun legacyFlatConfigUsesSquareSizeAndAdvancedConfigWins() {
        val legacy = ConversionConfig(
            format = "gif",
            gifSeconds = 2.0,
            gifWidth = 120,
            gifNativeResolution = false,
        )
        val legacyOptions = legacy.toGifOptions()
        assertEquals(120, legacyOptions.maxWidth)
        assertEquals(120, legacyOptions.maxHeight)
        assertEquals(2.0, requireNotNull(legacyOptions.durationSeconds), 0.0)

        val advanced = GifConversionConfig(
            fullRange = true,
            durationSeconds = 4.0,
            nativeResolution = false,
            maxSize = 360,
        )
        val options = advanced.applyTo(ConversionConfig(format = "gif")).toGifOptions()
        assertEquals(360, options.maxWidth)
        assertEquals(360, options.maxHeight)
        assertNull(options.durationSeconds)
        assertNull(options.startSeconds)
    }

    @Test
    fun cropRequiresMetadataAndMustStayInsideSourceDimensions() {
        val config = GifConversionConfig(crop = AnimationCrop(10, 10, 80, 80))
        assertNotNull(config.validationError(null))
        assertNull(config.validationError(MediaMetadata(100, 100, durationSeconds = 1.0)))
        assertNotNull(config.validationError(MediaMetadata(80, 100, durationSeconds = 1.0)))
        assertNotNull(config.validationError(MediaMetadata(100, 80, durationSeconds = 1.0)))
        assertNotNull(GifConversionConfig(crop = AnimationCrop(-1, 0, 10, 10)).validationError(null))
        assertNotNull(GifConversionConfig(crop = AnimationCrop(0, 0, 0, 10)).validationError(null))
        assertNotNull(GifConversionConfig(crop = AnimationCrop(0, 0, 10, 0)).validationError(null))
    }

    @Test
    fun customRangeAndMp4RulesAreValidated() {
        assertNotNull(GifConversionConfig(fullRange = false, durationSeconds = null).validationError())
        val metadata = MediaMetadata(100, 100, durationSeconds = 2.0)
        assertNotNull(
            GifConversionConfig(fullRange = false, startSeconds = 1.5, durationSeconds = 1.0)
                .validationError(metadata),
        )
        assertNull(
            GifConversionConfig(fullRange = false, startSeconds = 1.0, durationSeconds = 1.0)
                .validationError(metadata),
        )
        val oddMp4 = GifConversionConfig(
            format = AnimationFormat.MP4,
            loopMode = AnimationLoopMode.ONCE,
            fullRange = false,
            durationSeconds = 1.0,
            nativeResolution = false,
            maxSize = 121,
        )
        assertNotNull(oddMp4.validationError())
        val oddCrop = GifConversionConfig(
            format = AnimationFormat.MP4,
            loopMode = AnimationLoopMode.ONCE,
            crop = AnimationCrop(0, 0, 11, 12),
        )
        assertTrue(requireNotNull(oddCrop.validationError(MediaMetadata(100, 100))).contains("偶数"))
    }
}
