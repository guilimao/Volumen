package dev.volumen.downloader

import android.content.Context
import android.os.Bundle
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.GalleryDlVersion
import dev.volumen.model.MediaInfo
import dev.volumen.model.RuntimeVersion
import dev.volumen.ytdlp.GalleryDlProbeResult
import dev.volumen.ytdlp.GalleryDlRuntimeProbe
import dev.volumen.ytdlp.RuntimeProbe
import dev.volumen.ytdlp.RuntimeProbeResult
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

@Singleton
class EngineGateway @Inject constructor(
    @ApplicationContext context: Context,
    private val json: Json,
) {
    private val client = EngineContentClient(context)

    suspend fun inspect(url: String): MediaInfo = withContext(Dispatchers.IO) {
        val response = client.call(EngineProvider.METHOD_INSPECT, arg = url)
        json.decodeFromString(MediaInfo.serializer(), client.requirePayload(response))
    }
}

@Singleton
class EngineProbeClient @Inject constructor(
    @ApplicationContext context: Context,
) : RuntimeProbe, GalleryDlRuntimeProbe {
    private val client = EngineContentClient(context)

    override suspend fun probe(archive: File, expectedVersion: RuntimeVersion): RuntimeProbeResult = withContext(Dispatchers.IO) {
        val response = client.call(
            EngineProvider.METHOD_PROBE,
            extras = Bundle().apply {
                putString(EngineProvider.KEY_ARCHIVE, archive.absolutePath)
                putString(EngineProvider.KEY_VERSION, expectedVersion.raw)
            },
        )
        response.getString(EngineProvider.KEY_ERROR)?.let { throw IllegalStateException(it) }
        val version = response.getString(EngineProvider.KEY_VERSION)
            ?: throw IllegalStateException("Probe response has no version")
        RuntimeProbeResult(
            version = RuntimeVersion(version),
            ejsVersion = response.getString(EngineProvider.KEY_EJS_VERSION),
            quickJsAvailable = response.getBoolean(EngineProvider.KEY_QUICKJS),
            ffmpegAvailable = response.getBoolean(EngineProvider.KEY_FFMPEG),
            galleryDlAvailable = response.getBoolean(EngineProvider.KEY_GALLERY_DL),
            galleryDlVersion = response.getString(EngineProvider.KEY_GALLERY_DL_VERSION),
        )
    }

    override suspend fun probe(directory: File, expectedVersion: GalleryDlVersion): GalleryDlProbeResult = withContext(Dispatchers.IO) {
        val response = client.call(
            EngineProvider.METHOD_PROBE_GALLERY_DL,
            extras = Bundle().apply {
                putString(EngineProvider.KEY_GALLERY_DL_PATH, directory.absolutePath)
                putString(EngineProvider.KEY_VERSION, expectedVersion.raw)
            },
        )
        response.getString(EngineProvider.KEY_ERROR)?.let { throw IllegalStateException(it) }
        val version = response.getString(EngineProvider.KEY_VERSION)
            ?.let { GalleryDlVersion(it) }
            ?: throw IllegalStateException("gallery-dl probe response has no version")
        val modulePath = response.getString(EngineProvider.KEY_MODULE_PATH)
            ?: throw IllegalStateException("gallery-dl probe response has no module path")
        GalleryDlProbeResult(version, modulePath)
    }
}

@dagger.Module
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
abstract class EngineBindings {
    @dagger.Binds
    abstract fun bindRuntimeProbe(client: EngineProbeClient): RuntimeProbe

    @dagger.Binds
    abstract fun bindGalleryDlRuntimeProbe(client: EngineProbeClient): GalleryDlRuntimeProbe
}
