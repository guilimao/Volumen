package dev.volumen.data.images

enum class ImageFormat(
    val extension: String,
    val mimeType: String,
) {
    GIF("gif", "image/gif"),
    JPEG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    APNG("apng", "image/png"),
    WEBP("webp", "image/webp"),
    BMP("bmp", "image/bmp"),
    ;

    companion object {
        fun fromExtension(extension: String?): ImageFormat? =
            when (extension?.trim()?.removePrefix(".")?.lowercase()) {
                "gif" -> GIF
                "jpg", "jpeg", "jpe", "jfif" -> JPEG
                "png" -> PNG
                "apng" -> APNG
                "webp" -> WEBP
                "bmp" -> BMP
                else -> null
            }
    }
}
