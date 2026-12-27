package dev.volumen.android.ui.library

enum class ConversionAction(val label: String) {
    COMPRESS("压缩"),
    TRANSCODE("转码"),
    MAKE_GIF("制作动图"),
    ADJUST_AUDIO("调整音频"),
}

data class ConversionConfig(
    val format: String,
    val qualityPreset: Int = 80,
    val gifSeconds: Double = 3.0,
    val gifWidth: Int = 480,
    val gifNativeResolution: Boolean = true,
    val gifNativeFrameRate: Boolean = true,
    val gifFps: Int = 15,
    val gifConfig: GifConversionConfig? = null,
    val audioVolume: Float = 1f,
    val fadeSeconds: Int = 0,
    val extractAudio: Boolean = false,
)

data class ConversionUiState(
    val running: Boolean = false,
    val progress: Float? = null,
    val status: String? = null,
    val error: String? = null,
    val completedTaskId: String? = null,
)
