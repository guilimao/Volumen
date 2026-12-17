package dev.volumen.data.images

enum class ImageFormat(
    val extension: String,
    val mimeType: String,
) {
    GIF("gif", "image/gif"),
    JPEG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP("webp", "image/webp"),
    ;

    companion object {
        fun fromExtension(extension: String?): ImageFormat? =
            when (extension?.trim()?.removePrefix(".")?.lowercase()) {
                "gif" -> GIF
                "jpg", "jpeg", "jpe", "jfif" -> JPEG
                "png" -> PNG
                "webp" -> WEBP
                else -> null
            }
    }
}
