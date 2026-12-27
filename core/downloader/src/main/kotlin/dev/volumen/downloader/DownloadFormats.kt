package dev.volumen.downloader

import dev.volumen.model.DownloadRequest
import dev.volumen.model.QualityMode

object DownloadFormats {
    fun forMode(mode: QualityMode, ffmpegAvailable: Boolean): Pair<String, String> = when (mode) {
        QualityMode.COMPATIBLE -> if (ffmpegAvailable) {
            "bv*[ext=mp4][vcodec^=avc1]+ba[ext=m4a][acodec^=mp4a]/bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4][vcodec^=avc1][acodec^=mp4a]/b[ext=mp4]/bv*[vcodec^=avc1]+ba[acodec^=mp4a]/b[vcodec^=avc1][acodec^=mp4a]" to "兼容 MP4"
        } else {
            "b[ext=mp4][vcodec^=avc1][acodec^=mp4a]/b[ext=mp4][acodec!=none][vcodec!=none]/b[vcodec^=avc1][acodec^=mp4a]" to "兼容格式（无 FFmpeg）"
        }
        QualityMode.BEST -> if (ffmpegAvailable) {
            "bv*+ba/b" to "最佳画质（MKV）"
        } else {
            "b[acodec!=none][vcodec!=none]" to "最佳兼容格式（无 FFmpeg）"
        }
        // Never fall back to a muxed video format in an audio-only mode.
        QualityMode.AUDIO_ORIGINAL -> "ba" to "仅音频（原始格式）"
        QualityMode.AUDIO_M4A -> if (ffmpegAvailable) {
            "ba" to "仅音频（M4A）"
        } else {
            "ba" to "仅音频（需要 FFmpeg 转码）"
        }
    }

    fun request(
        source: DownloadRequest,
        ffmpegAvailable: Boolean,
    ): DownloadRequest {
        val isManagedMode = source.formatSelector in MANAGED_SELECTORS
        if (!isManagedMode) return source
        val mode = when (source.formatSelector) {
            MANAGED_COMPATIBLE -> QualityMode.COMPATIBLE
            MANAGED_BEST -> QualityMode.BEST
            MANAGED_AUDIO_ORIGINAL -> QualityMode.AUDIO_ORIGINAL
            MANAGED_AUDIO_M4A -> QualityMode.AUDIO_M4A
            else -> return source
        }
        val (selector, label) = forMode(mode, ffmpegAvailable)
        return source.copy(
            formatSelector = selector,
            formatLabel = label,
            mergeOutputFormat = when (mode) {
                QualityMode.COMPATIBLE -> "mp4".takeIf { ffmpegAvailable }
                QualityMode.BEST -> "mkv".takeIf { ffmpegAvailable }
                else -> null
            },
            extractAudioM4A = mode == QualityMode.AUDIO_M4A && ffmpegAvailable,
        )
    }

    const val MANAGED_COMPATIBLE = "managed:compatible"
    const val MANAGED_BEST = "managed:best"
    const val MANAGED_AUDIO_ORIGINAL = "managed:audio-original"
    const val MANAGED_AUDIO_M4A = "managed:audio-m4a"
    private val MANAGED_SELECTORS = setOf(
        MANAGED_COMPATIBLE, MANAGED_BEST, MANAGED_AUDIO_ORIGINAL, MANAGED_AUDIO_M4A,
    )
}
