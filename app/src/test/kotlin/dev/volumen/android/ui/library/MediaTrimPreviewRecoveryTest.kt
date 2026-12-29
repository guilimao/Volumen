@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoFrameProcessingException
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTrimPreviewRecoveryTest {
    @Test
    fun frameProcessingFailureIsRecoverable() {
        assertTrue(
            isRecoverablePreviewError(
                PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
                null,
            ),
        )
    }

    @Test
    fun frameProcessorInitFailureIsRecoverable() {
        assertTrue(
            isRecoverablePreviewError(
                PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED,
                null,
            ),
        )
    }

    @Test
    fun timeoutOrFrameProcessingCauseIsRecoverable() {
        val timeout = IllegalStateException(
            "wrapped",
            TimeoutException("GL frame processing timed out"),
        )
        assertTrue(isRecoverablePreviewError(PlaybackException.ERROR_CODE_UNSPECIFIED, timeout))
        assertTrue(
            isRecoverablePreviewError(
                PlaybackException.ERROR_CODE_UNSPECIFIED,
                VideoFrameProcessingException("frame processor error"),
            ),
        )
    }

    @Test
    fun unrelatedPlaybackErrorsAreNotAutoRecovered() {
        assertFalse(
            isRecoverablePreviewError(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, null),
        )
        assertFalse(
            isRecoverablePreviewError(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                IllegalStateException("decoder init failed"),
            ),
        )
    }
}
