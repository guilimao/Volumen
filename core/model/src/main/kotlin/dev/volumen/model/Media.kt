package dev.volumen.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class MediaFormat(
    @SerialName("format_id")
    val formatId: String,
    val extension: String,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Double? = null,
    @SerialName("video_codec")
    val videoCodec: String? = null,
    @SerialName("audio_codec")
    val audioCodec: String? = null,
    @SerialName("size_bytes")
    val sizeBytes: Long? = null,
    val bitrate: Double? = null,
    val note: String? = null,
    val protocol: String? = null,
) {
    val hasVideo: Boolean get() = !videoCodec.isNullOrBlank() && videoCodec != "none"
    val hasAudio: Boolean get() = !audioCodec.isNullOrBlank() && audioCodec != "none"
    val isProgressive: Boolean get() = hasVideo && hasAudio
}

@Serializable
data class MediaInfo(
    val id: String,
    val title: String,
    @SerialName("webpage_url")
    val webpageUrl: String,
    val extractor: String? = null,
    val uploader: String? = null,
    val thumbnail: String? = null,
    @SerialName("duration")
    val durationSeconds: Double? = null,
    @SerialName("is_live")
    val isLive: Boolean = false,
    val formats: List<MediaFormat> = emptyList(),
) {
    val bestProgressiveFormat: MediaFormat?
        get() = formats.filter { it.isProgressive }.maxByOrNull { it.height ?: 0 }
}
