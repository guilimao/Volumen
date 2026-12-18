package dev.volumen.network

import dev.volumen.model.GalleryDlRelease
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

interface GalleryDlDownloader {
    fun download(release: GalleryDlRelease, destination: File): Flow<Long>
}

@Singleton
class GalleryDlAssetDownloader @Inject constructor(
    private val downloader: RuntimeAssetDownloader,
) : GalleryDlDownloader {
    override fun download(release: GalleryDlRelease, destination: File): Flow<Long> =
        downloader.download(
            url = release.assetUrl,
            destination = destination,
            expectedBytes = release.sizeBytes,
            maxBytes = GalleryDlRelease.MAX_WHEEL_BYTES,
            userAgent = "Volumen-Android/1.0 (+https://pypi.org/project/gallery-dl/)",
        )
}
