package dev.volumen.ytdlp

import dev.volumen.model.GalleryDlVersion
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class YtDlpGalleryDlRuntimeProbe @Inject constructor(
    private val engine: YtDlpEngine,
) : GalleryDlRuntimeProbe {
    override suspend fun probe(directory: File, expectedVersion: GalleryDlVersion): GalleryDlProbeResult =
        engine.probeGalleryDl(directory, expectedVersion)
}
