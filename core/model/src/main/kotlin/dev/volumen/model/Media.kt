package dev.volumen.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

enum class MediaKind {
    VIDEO,
    AUDIO,
    IMAGE,
    GIF,
    GALLERY,
}

@Serializable
data class MediaItem(
    val id: String,
    val url: String,
    val extension: String,
    val title: String? = null,
    val thumbnail: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("size_bytes")
    val sizeBytes: Long? = null,
)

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
    val available: Boolean = true,
) {
    val hasVideo: Boolean get() = !videoCodec.isNullOrBlank() && videoCodec != "none"
    val hasAudio: Boolean get() = !audioCodec.isNullOrBlank() && audioCodec != "none"
    val isProgressive: Boolean get() = hasVideo && hasAudio
}

enum class FormatCategory(val label: String) {
    VIDEO("视频"),
    AUDIO("音频"),
    IMAGE("图像"),
}

data class FormatChoice(
    val id: String,
    val category: FormatCategory,
    val title: String,
    val subtitle: String,
    val selector: String,
    val mediaKind: MediaKind,
    val mergeOutputFormat: String? = null,
    val extractAudioM4A: Boolean = false,
    val sizeBytes: Long? = null,
)

data class FormatGroup(
    val category: FormatCategory,
    val choices: List<FormatChoice>,
)

object FormatCatalog {
    fun build(info: MediaInfo, ffmpegAvailable: Boolean): List<FormatGroup> {
        val groups = mutableListOf<FormatGroup>()
        val usableFormats = info.formats.filter { it.available && it.formatId.isNotBlank() }
        val videoFormats = usableFormats.filter { it.hasVideo }
        val audioFormats = usableFormats.filter { it.hasAudio }

        if (info.kind != MediaKind.AUDIO && videoFormats.isNotEmpty()) {
            val choices = mutableListOf<FormatChoice>()
            if (ffmpegAvailable) {
                choices += FormatChoice(
                    id = "managed:best",
                    category = FormatCategory.VIDEO,
                    title = "最佳画质",
                    subtitle = "自动选择最佳视频与音频，合并为 MKV",
                    selector = "managed:best",
                    mediaKind = MediaKind.VIDEO,
                    mergeOutputFormat = "mkv",
                )
                choices += FormatChoice(
                    id = "managed:compatible",
                    category = FormatCategory.VIDEO,
                    title = "兼容 MP4",
                    subtitle = "优先 MP4/M4A，适合分享与播放",
                    selector = "managed:compatible",
                    mediaKind = MediaKind.VIDEO,
                    mergeOutputFormat = "mp4",
                )
            }
            choices += videoFormats
                .filter { it.isProgressive }
                .sortedWith(compareByDescending<MediaFormat> { it.height ?: 0 }.thenByDescending { it.bitrate ?: 0.0 })
                .distinctBy { "${it.height}:${it.extension}:${it.videoCodec}" }
                .take(4)
                .map { format ->
                    FormatChoice(
                        id = "format:${format.formatId}",
                        category = FormatCategory.VIDEO,
                        title = formatLabel(format),
                        subtitle = listOfNotNull(format.videoCodec, format.audioCodec, format.sizeBytes?.let(::formatSize))
                            .joinToString(" · "),
                        selector = format.formatId,
                        mediaKind = MediaKind.VIDEO,
                        sizeBytes = format.sizeBytes,
                    )
                }
            if (choices.isNotEmpty()) groups += FormatGroup(FormatCategory.VIDEO, choices)
        }

        if (audioFormats.isNotEmpty()) {
            val choices = mutableListOf<FormatChoice>()
            choices += FormatChoice(
                id = "managed:audio-original",
                category = FormatCategory.AUDIO,
                title = "原始音频",
                subtitle = "保留平台提供的音频格式，不转码",
                selector = "managed:audio-original",
                mediaKind = MediaKind.AUDIO,
            )
            if (ffmpegAvailable) {
                choices += FormatChoice(
                    id = "managed:audio-m4a",
                    category = FormatCategory.AUDIO,
                    title = "音频 M4A",
                    subtitle = "提取音轨并转换为 AAC M4A",
                    selector = "managed:audio-m4a",
                    mediaKind = MediaKind.AUDIO,
                    extractAudioM4A = true,
                )
            }
            choices += audioFormats
                .filter { !it.hasVideo }
                .sortedWith(compareByDescending<MediaFormat> { it.bitrate ?: 0.0 }.thenBy { it.extension })
                .distinctBy { it.extension to it.audioCodec }
                .take(3)
                .map { format ->
                    FormatChoice(
                        id = "format:${format.formatId}",
                        category = FormatCategory.AUDIO,
                        title = "${format.extension.uppercase()} 音频",
                        subtitle = listOfNotNull(format.audioCodec, format.sizeBytes?.let(::formatSize))
                            .joinToString(" · "),
                        selector = format.formatId,
                        mediaKind = MediaKind.AUDIO,
                        sizeBytes = format.sizeBytes,
                    )
                }
            groups += FormatGroup(FormatCategory.AUDIO, choices)
        }

        if (info.items.isNotEmpty()) {
            val choices = if (info.kind == MediaKind.GALLERY && info.items.size > 1) {
                listOf(
                    FormatChoice(
                        id = "gallery:all",
                        category = FormatCategory.IMAGE,
                        title = "下载全部 ${info.items.size} 项",
                        subtitle = "按原始顺序保存全部图片",
                        selector = "gallery",
                        mediaKind = MediaKind.GALLERY,
                    ),
                )
            } else {
                info.items.take(6).map { item ->
                    FormatChoice(
                        id = "image:${item.id}",
                        category = FormatCategory.IMAGE,
                        title = "原图 ${item.extension.uppercase()}",
                        subtitle = listOfNotNull(
                            item.width?.let { width -> item.height?.let { "${width}×$it" } },
                            item.sizeBytes?.let(::formatSize),
                        ).joinToString(" · "),
                        selector = "direct",
                        mediaKind = if (item.extension.equals("gif", ignoreCase = true)) MediaKind.GIF else MediaKind.IMAGE,
                        sizeBytes = item.sizeBytes,
                    )
                }
            }
            groups += FormatGroup(FormatCategory.IMAGE, choices)
        }

        return groups
    }

    fun defaultChoice(info: MediaInfo, groups: List<FormatGroup>, preferredQuality: QualityMode): FormatChoice? {
        if (info.isImage) return groups.firstOrNull { it.category == FormatCategory.IMAGE }?.choices?.firstOrNull()
        if (info.kind == MediaKind.AUDIO) return groups.firstOrNull { it.category == FormatCategory.AUDIO }?.choices?.firstOrNull()
        val video = groups.firstOrNull { it.category == FormatCategory.VIDEO }?.choices.orEmpty()
        val preferred = if (preferredQuality == QualityMode.BEST) "managed:best" else "managed:compatible"
        return video.firstOrNull { it.id == preferred } ?: video.firstOrNull()
    }

    private fun formatLabel(format: MediaFormat): String =
        listOfNotNull(format.height?.let { "${it}p" }, format.extension.uppercase()).joinToString(" ")

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1024.0 / 1024 / 1024)
        bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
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
    val kind: MediaKind = MediaKind.VIDEO,
    @SerialName("direct_url")
    val directUrl: String? = null,
    val extension: String? = null,
    val engine: String = "yt-dlp",
    val items: List<MediaItem> = emptyList(),
    val formats: List<MediaFormat> = emptyList(),
) {
    val bestProgressiveFormat: MediaFormat?
        get() = formats.filter { it.isProgressive }.maxByOrNull { it.height ?: 0 }
}

val MediaInfo.isImage: Boolean
    get() = kind == MediaKind.IMAGE || kind == MediaKind.GIF || kind == MediaKind.GALLERY
