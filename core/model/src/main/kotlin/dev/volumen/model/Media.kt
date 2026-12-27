package dev.volumen.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

private val AUDIO_EXTENSIONS = setOf("m4a", "mp3", "aac", "opus", "ogg", "flac", "wav", "mka")
private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "mpeg", "mpg", "3gp", "ts")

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
    val resolution: String? = null,
    val available: Boolean = true,
) {
    private val videoCodecPresent: Boolean get() = !videoCodec.isNullOrBlank() && !videoCodec.equals("none", true)
    private val audioCodecPresent: Boolean get() = !audioCodec.isNullOrBlank() && !audioCodec.equals("none", true)
    private val videoEvidence: Boolean
        get() = extension.lowercase() in VIDEO_EXTENSIONS || note.orEmpty().contains("video", ignoreCase = true)
    private val audioEvidence: Boolean
        get() = extension.lowercase() in AUDIO_EXTENSIONS || note.orEmpty().contains("audio", ignoreCase = true)
    private val audioOnlyNote: Boolean get() = note.orEmpty().contains("audio only", ignoreCase = true)
    private val videoOnlyNote: Boolean get() = note.orEmpty().contains("video only", ignoreCase = true)

    val hasVideo: Boolean
        get() = !audioOnlyNote && (videoCodecPresent ||
            (audioCodec.equals("none", true) && !videoCodec.equals("none", true)) ||
            (!videoCodec.equals("none", true) && videoEvidence))
    val hasAudio: Boolean
        get() = !videoOnlyNote && (audioCodecPresent ||
            (videoCodec.equals("none", true) && !audioCodec.equals("none", true)) ||
            (!audioCodec.equals("none", true) && audioEvidence))
    val isProgressive: Boolean get() = hasVideo && hasAudio
    val isAudioOnly: Boolean get() = hasAudio && !hasVideo
    val isVideoOnly: Boolean get() = hasVideo && !hasAudio
    val hasKnownResolution: Boolean
        get() = height != null || !resolution.isNullOrBlank() &&
            resolution.lowercase() !in setOf("none", "unknown", "audio only")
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
    val directUrl: String? = null,
    val extension: String? = null,
    val needsAudio: Boolean = false,
    val mediaItemId: String? = null,
)

data class FormatGroup(
    val category: FormatCategory,
    val choices: List<FormatChoice>,
    val customChoices: List<FormatChoice> = emptyList(),
)

data class ResolvedFormat(
    val selector: String,
    val mergeOutputFormat: String?,
    val label: String,
    val mergesAudio: Boolean,
)

object FormatCatalog {
    fun build(info: MediaInfo, ffmpegAvailable: Boolean): List<FormatGroup> {
        val groups = mutableListOf<FormatGroup>()
        val usableFormats = info.formats.filter { it.available && it.formatId.isNotBlank() }
        val videoFormats = usableFormats.filter { it.hasVideo }
        val audioFormats = usableFormats.filter { it.isAudioOnly }

        if (info.items.isNotEmpty()) {
            val choices = info.items.mapIndexed { index, item ->
                FormatChoice(
                    id = "image:${item.id}",
                    category = FormatCategory.IMAGE,
                    title = item.title?.takeIf { it.isNotBlank() } ?: "图像 ${index + 1} · ${item.extension.uppercase()}",
                    subtitle = listOfNotNull(
                        item.width?.let { width -> item.height?.let { "${width}×$it" } },
                        item.sizeBytes?.let(::formatSize),
                    ).joinToString(" · "),
                    selector = "direct",
                    mediaKind = if (item.extension.equals("gif", ignoreCase = true)) MediaKind.GIF else MediaKind.IMAGE,
                    sizeBytes = item.sizeBytes,
                    directUrl = item.url,
                    extension = item.extension,
                    mediaItemId = item.id,
                )
            }
            groups += FormatGroup(FormatCategory.IMAGE, choices)
        }

        if (info.kind != MediaKind.AUDIO && videoFormats.isNotEmpty()) {
            val choices = mutableListOf<FormatChoice>()
            if (ffmpegAvailable) {
                choices += FormatChoice(
                    id = "managed:best",
                    category = FormatCategory.VIDEO,
                    title = "最佳画质",
                    subtitle = "自动",
                    selector = "managed:best",
                    mediaKind = MediaKind.VIDEO,
                    mergeOutputFormat = "mkv",
                )
                choices += FormatChoice(
                    id = "managed:compatible",
                    category = FormatCategory.VIDEO,
                    title = "兼容 MP4",
                    subtitle = "MP4",
                    selector = "managed:compatible",
                    mediaKind = MediaKind.VIDEO,
                    mergeOutputFormat = "mp4",
                )
            }
            val customChoices = videoFormats
                .sortedWith(
                    compareByDescending<MediaFormat> { it.hasKnownResolution }
                        .thenByDescending { it.height ?: 0 }
                        .thenByDescending { it.bitrate ?: 0.0 }
                        .thenBy { it.formatId },
                )
                .map { format ->
                    FormatChoice(
                        id = "format:${format.formatId}",
                        category = FormatCategory.VIDEO,
                        title = formatLabel(format),
                        subtitle = formatDetails(format),
                        selector = format.formatId,
                        mediaKind = MediaKind.VIDEO,
                        sizeBytes = format.sizeBytes,
                        extension = format.extension,
                        needsAudio = !format.hasAudio,
                    )
                }
            if (choices.isNotEmpty() || customChoices.isNotEmpty()) {
                groups += FormatGroup(FormatCategory.VIDEO, choices, customChoices)
            }
        }

        if (audioFormats.isNotEmpty()) {
            val choices = mutableListOf<FormatChoice>()
            choices += FormatChoice(
                id = "managed:audio-original",
                category = FormatCategory.AUDIO,
                title = "原始音频",
                subtitle = "不转码",
                selector = "managed:audio-original",
                mediaKind = MediaKind.AUDIO,
            )
            if (ffmpegAvailable) {
                choices += FormatChoice(
                    id = "managed:audio-m4a",
                    category = FormatCategory.AUDIO,
                    title = "音频 M4A",
                    subtitle = "AAC",
                    selector = "managed:audio-m4a",
                    mediaKind = MediaKind.AUDIO,
                    extractAudioM4A = true,
                )
            }
            val customChoices = audioFormats
                .sortedWith(compareByDescending<MediaFormat> { it.bitrate ?: 0.0 }.thenBy { it.extension }.thenBy { it.formatId })
                .map { format ->
                    FormatChoice(
                        id = "format:${format.formatId}",
                        category = FormatCategory.AUDIO,
                        title = "${format.extension.uppercase()} 音轨",
                        subtitle = formatDetails(format),
                        selector = format.formatId,
                        mediaKind = MediaKind.AUDIO,
                        sizeBytes = format.sizeBytes,
                        extension = format.extension,
                    )
                }
            groups += FormatGroup(FormatCategory.AUDIO, choices, customChoices)
        }

        return groups
    }

    fun defaultChoice(info: MediaInfo, groups: List<FormatGroup>, preferredQuality: QualityMode): FormatChoice? {
        val videoGroup = groups.firstOrNull { it.category == FormatCategory.VIDEO }
        val audioGroup = groups.firstOrNull { it.category == FormatCategory.AUDIO }
        val imageGroup = groups.firstOrNull { it.category == FormatCategory.IMAGE }
        if (info.isImage && videoGroup == null && imageGroup != null) {
            groups.firstOrNull { it.category == FormatCategory.IMAGE }?.choices?.firstOrNull()?.let { return it }
        }
        val audioPreferred = when (preferredQuality) {
            QualityMode.AUDIO_M4A -> audioGroup?.choices?.firstOrNull { it.id == "managed:audio-m4a" }
                ?: audioGroup?.choices?.firstOrNull()
            QualityMode.AUDIO_ORIGINAL -> audioGroup?.choices?.firstOrNull { it.id == "managed:audio-original" }
                ?: audioGroup?.choices?.firstOrNull()
            else -> null
        }
        if (info.kind == MediaKind.AUDIO) {
            return audioPreferred ?: audioGroup?.choices?.firstOrNull() ?: audioGroup?.customChoices?.firstOrNull()
        }
        if (audioPreferred != null) return audioPreferred
        val video = videoGroup?.choices.orEmpty()
        val preferred = if (preferredQuality == QualityMode.BEST) "managed:best" else "managed:compatible"
        return video.firstOrNull { it.id == preferred } ?: video.firstOrNull()
            ?: videoGroup?.customChoices?.firstOrNull()
            ?: imageGroup?.choices?.firstOrNull()
            ?: audioGroup?.choices?.firstOrNull()
    }

    fun choicesForDownload(
        groups: List<FormatGroup>,
        selectedCategory: FormatCategory?,
        selectedFormat: FormatChoice?,
        selectedImageIds: Set<String>,
    ): List<FormatChoice> {
        val category = selectedCategory ?: selectedFormat?.category ?: return emptyList()
        if (category == FormatCategory.IMAGE) {
            return groups.firstOrNull { it.category == FormatCategory.IMAGE }
                ?.choices
                .orEmpty()
                .filter { it.id in selectedImageIds }
        }
        return listOfNotNull(selectedFormat?.takeIf { it.category == category })
    }

    fun resolveDownload(choice: FormatChoice, audio: FormatChoice?): ResolvedFormat {
        val mergesAudio = choice.needsAudio && audio != null
        return ResolvedFormat(
            selector = if (mergesAudio) "${choice.selector}+${audio.selector}" else choice.selector,
            mergeOutputFormat = if (mergesAudio) "mkv" else choice.mergeOutputFormat,
            label = when {
                mergesAudio -> "${choice.title} + ${audio.title}"
                choice.needsAudio -> "${choice.title}（无音轨）"
                else -> choice.title
            },
            mergesAudio = mergesAudio,
        )
    }

    private fun formatLabel(format: MediaFormat): String {
        val resolution = format.resolution
            ?.takeUnless { it.isBlank() || it.lowercase() in setOf("none", "unknown", "audio only") }
            ?: format.height?.let { "${it}p" }
            ?: format.width?.let { "${it}×?" }
            ?: "未知分辨率"
        return "$resolution ${format.extension.uppercase()}"
    }

    private fun formatDetails(format: MediaFormat): String = listOfNotNull(
        format.fps?.let { "${it}fps" },
        format.videoCodec?.takeUnless { it == "none" },
        format.audioCodec?.takeUnless { it == "none" } ?: if (format.hasVideo) "无音轨" else null,
        format.sizeBytes?.let(::formatSize),
        format.note,
        format.protocol,
    ).joinToString(" · ")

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
