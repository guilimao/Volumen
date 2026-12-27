package dev.volumen.converter

enum class AnimationFormat(val extension: String) {
    GIF("gif"),
    APNG("apng"),
    WEBP("webp"),
    MP4("mp4"),
}

enum class AnimationDither(val ffmpegName: String) {
    NONE("none"),
    BAYER("bayer"),
    HECKBERT("heckbert"),
    FLOYD_STEINBERG("floyd_steinberg"),
    SIERRA_2("sierra2"),
    SIERRA_2_4A("sierra2_4a"),
    SIERRA_3("sierra3"),
    BURKES("burkes"),
    ATKINSON("atkinson"),
}

enum class AnimationLoopMode {
    INFINITE,
    ONCE,
    CUSTOM,
}

data class AnimationCrop(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)
