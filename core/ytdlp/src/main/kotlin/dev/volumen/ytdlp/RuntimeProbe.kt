package dev.volumen.ytdlp

import dev.volumen.model.RuntimeVersion
import java.io.File

interface RuntimeProbe {
    suspend fun probe(archive: File, expectedVersion: RuntimeVersion): RuntimeProbeResult
}

data class RuntimeProbeResult(
    val version: RuntimeVersion,
    val ejsVersion: String?,
    val quickJsAvailable: Boolean,
    val ffmpegAvailable: Boolean,
    val galleryDlAvailable: Boolean,
    val galleryDlVersion: String?,
)
