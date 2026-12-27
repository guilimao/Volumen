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
            val redacted = UrlRedaction.redact(text)
            MediaException(code, userMessage(code, redacted), redacted.takeIf(String::isNotBlank))
        }
    }

    fun classify(text: String): MediaErrorCode {
        val value = text.lowercase()
        return when {
            NO_MEDIA.containsMatchIn(value) -> MediaErrorCode.NO_MEDIA
            UNSUPPORTED_URL.containsMatchIn(value) -> MediaErrorCode.UNSUPPORTED_URL
            LIVE.containsMatchIn(value) -> MediaErrorCode.LIVE_UNSUPPORTED
            DRM.containsMatchIn(value) -> MediaErrorCode.DRM_UNSUPPORTED
            LOGIN_REQUIRED.containsMatchIn(value) -> MediaErrorCode.LOGIN_REQUIRED
            RATE_LIMITED.containsMatchIn(value) -> MediaErrorCode.RATE_LIMITED
            ACCESS_DENIED.containsMatchIn(value) -> MediaErrorCode.ACCESS_DENIED
            NOT_FOUND.containsMatchIn(value) -> MediaErrorCode.NOT_FOUND
            GEO_RESTRICTED.containsMatchIn(value) -> MediaErrorCode.GEO_RESTRICTED
            TIMEOUT.containsMatchIn(value) -> MediaErrorCode.TIMEOUT
            NETWORK.containsMatchIn(value) -> MediaErrorCode.NETWORK
            else -> MediaErrorCode.EXTRACTION_FAILED
        }
    }

    /** Redacts URL credentials and token-bearing parts from raw error text. */
    fun redactSensitive(text: String): String = UrlRedaction.redact(text)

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

    private val NO_MEDIA = Regex("""no downloadable media|no images found|no gallery-dl extractor|\bno extractors?\b""")
    private val UNSUPPORTED_URL = Regex("""unsupported url|\bno suitable extractor\b""")
    private val LIVE = Regex("""\bis live\b|\blive stream\b|直播""")
    private val DRM = Regex("""\bdrm\b|protected content""")
    private val LOGIN_REQUIRED = Regex("""login required|\bsign[ -]?in\b|private video|members-only|需要登录""")

    // Status codes only count when they appear as an HTTP/status value or with the
    // canonical reason phrase; otherwise video ids and byte counts cause false matches.
    private val STATUS_PREFIX = """\b(?:http(?:[\s_]*error)?|status(?:[\s_]*code)?|error|code)\s*[:=]?\s*"""
    private val RATE_LIMITED = Regex("$STATUS_PREFIX" + """429\b|\b429\s+too many requests\b|too many requests|rate[ -]?limit""")
    private val ACCESS_DENIED = Regex("$STATUS_PREFIX" + """(?:401|403)\b|\b(?:401|403)\s+(?:unauthorized|forbidden)\b|\bunauthorized\b|\bforbidden\b|access denied""")
    private val NOT_FOUND = Regex("$STATUS_PREFIX" + """404\b|\b404\s+not found\b|not found""")
    private val GEO_RESTRICTED = Regex("""\bgeo(?:[ -]?(?:blocked|restricted|locked))?\b|\bregion(?:al)?(?:[ -]?(?:blocked|restricted|locked|unavailable))?\b|\bcountr(?:y|ies)(?:[ -]?(?:blocked|restricted))?\b|地区""")
    private val TIMEOUT = Regex("""timed out|\btimeouts?\b|超时""")
    private val NETWORK = Regex("""failed to establish|\bconnections?\b|\bnetwork\b|name resolution|unable to download webpage""")
}
