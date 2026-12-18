package dev.volumen.model

enum class MediaErrorCode {
    NO_MEDIA,
    UNSUPPORTED_URL,
    LIVE_UNSUPPORTED,
    DRM_UNSUPPORTED,
    LOGIN_REQUIRED,
    ACCESS_DENIED,
    NOT_FOUND,
    RATE_LIMITED,
    GEO_RESTRICTED,
    TIMEOUT,
    NETWORK,
    EXTRACTION_FAILED,
}

class MediaException(
    val code: MediaErrorCode,
    override val message: String,
    val details: String? = null,
) : Exception(message)

object MediaErrorMapper {
    fun fromThrowable(error: Throwable): MediaException = when (error) {
        is MediaException -> error
        else -> {
            val text = error.message.orEmpty()
            val code = classify(text)
            MediaException(code, userMessage(code, text), text.takeIf(String::isNotBlank))
        }
    }

    fun classify(text: String): MediaErrorCode {
        val value = text.lowercase()
        return when {
            "no downloadable media" in value || "no images found" in value ||
                "no gallery-dl extractor" in value || "no extractor" in value -> MediaErrorCode.NO_MEDIA
            "unsupported url" in value || "no suitable extractor" in value -> MediaErrorCode.UNSUPPORTED_URL
            "is live" in value || "live stream" in value || "直播" in value -> MediaErrorCode.LIVE_UNSUPPORTED
            "drm" in value || "protected content" in value -> MediaErrorCode.DRM_UNSUPPORTED
            "login required" in value || "sign in" in value || "private video" in value ||
                "members-only" in value || "需要登录" in value -> MediaErrorCode.LOGIN_REQUIRED
            "429" in value || "too many requests" in value || "rate limit" in value -> MediaErrorCode.RATE_LIMITED
            "401" in value || "403" in value || "forbidden" in value || "access denied" in value -> MediaErrorCode.ACCESS_DENIED
            "404" in value || "not found" in value -> MediaErrorCode.NOT_FOUND
            "geo" in value || "region" in value || "country" in value || "地区" in value -> MediaErrorCode.GEO_RESTRICTED
            "timed out" in value || "timeout" in value || "超时" in value -> MediaErrorCode.TIMEOUT
            "failed to establish" in value || "connection" in value || "network" in value ||
                "name resolution" in value || "unable to download webpage" in value -> MediaErrorCode.NETWORK
            else -> MediaErrorCode.EXTRACTION_FAILED
        }
    }

    fun userMessage(code: MediaErrorCode, fallback: String = ""): String = when (code) {
        MediaErrorCode.NO_MEDIA -> "链接中没有可下载的视频、音频或图片"
        MediaErrorCode.UNSUPPORTED_URL -> "暂不支持这个链接，请检查地址或更换平台"
        MediaErrorCode.LIVE_UNSUPPORTED -> "暂不支持下载直播流"
        MediaErrorCode.DRM_UNSUPPORTED -> "该内容受 DRM 保护，无法下载"
        MediaErrorCode.LOGIN_REQUIRED -> "该内容需要登录或会员权限，当前无法访问"
        MediaErrorCode.ACCESS_DENIED -> "平台拒绝了访问，可能是链接失效或权限不足"
        MediaErrorCode.NOT_FOUND -> "没有找到对应内容，链接可能已删除"
        MediaErrorCode.RATE_LIMITED -> "请求过于频繁，请稍后再试"
        MediaErrorCode.GEO_RESTRICTED -> "该内容受地区限制，当前网络无法访问"
        MediaErrorCode.TIMEOUT -> "连接超时，请检查网络后重试"
        MediaErrorCode.NETWORK -> "网络连接失败，请检查网络后重试"
        MediaErrorCode.EXTRACTION_FAILED -> fallback.lineSequence().firstOrNull(String::isNotBlank)
            ?.take(240)
            ?: "解析失败，请稍后重试或更换链接"
    }
}
