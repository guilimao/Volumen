package dev.volumen.ytdlp

import android.content.Context
import com.chaquo.python.PyException
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.model.MediaFormat
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaItem
import dev.volumen.model.MediaKind
import dev.volumen.model.MediaErrorCode
import dev.volumen.model.MediaErrorMapper
import dev.volumen.model.MediaException
import dev.volumen.model.GalleryDlVersion
import dev.volumen.model.RuntimeVersion
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

@Serializable
data class EngineInspectOptions(
    val url: String,
    @SerialName("archive_path")
    val archivePath: String,
    @SerialName("quickjs_path")
    val quickJsPath: String?,
    @SerialName("ffmpeg_path")
    val ffmpegPath: String?,
    @SerialName("gallery_dl_path")
    val galleryDlPath: String? = null,
)

@Serializable
data class EngineDownloadOptions(
    @SerialName("task_id")
    val taskId: String,
    val url: String,
    @SerialName("archive_path")
    val archivePath: String,
    @SerialName("output_directory")
    val outputDirectory: String,
    @SerialName("format_selector")
    val formatSelector: String,
    @SerialName("merge_output_format")
    val mergeOutputFormat: String?,
    @SerialName("extract_audio_m4a")
    val extractAudioM4A: Boolean,
    @SerialName("quickjs_path")
    val quickJsPath: String?,
    @SerialName("ffmpeg_path")
    val ffmpegPath: String?,
    val engine: String = "yt-dlp",
    @SerialName("media_kind")
    val mediaKind: MediaKind = MediaKind.VIDEO,
    @SerialName("direct_url")
    val directUrl: String? = null,
    @SerialName("direct_extension")
    val directExtension: String? = null,
    @SerialName("gallery_dl_path")
    val galleryDlPath: String? = null,
)

data class EngineDownloadResult(
    val files: List<String>,
    val runtimeVersion: String,
)

@Singleton
class YtDlpEngine @Inject constructor(
    @ApplicationContext
    context: Context,
    private val json: Json,
    private val galleryDlRuntimes: Provider<GalleryDlRuntimeManager>,
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val module by lazy {
        android.util.Log.d(TAG, "Starting Python")
        if (!Python.isStarted()) Python.start(AndroidPlatform(appContext))
        android.util.Log.d(TAG, "Python started")
        Python.getInstance().getModule("volumen_bridge")
    }

    val events: SharedFlow<String> = YtDlpEventBridge.events

    suspend fun inspect(url: String, installation: RuntimeInstallation): MediaInfo {
        validateUrl(url)
        val result = mutex.withLock {
            val options = EngineInspectOptions(
                url = url,
                archivePath = installation.archive.absolutePath,
                quickJsPath = nativePath("libqjs.so"),
                ffmpegPath = nativePath("libffmpeg.so"),
                galleryDlPath = galleryDlRuntimes.get().activeInstallation()?.directory?.absolutePath,
            )
            callPython("inspect_media", json.encodeToString(EngineInspectOptions.serializer(), options))
        }
        return parseMediaInfo(result)
    }

    suspend fun download(options: EngineDownloadOptions, token: String): EngineDownloadResult {
        validateUrl(options.url)
        val result = mutex.withLock {
            val effectiveOptions = options.copy(
                galleryDlPath = galleryDlRuntimes.get().activeInstallation()?.directory?.absolutePath,
            )
            callPython(
                "download_media",
                json.encodeToString(EngineDownloadOptions.serializer(), effectiveOptions),
                token,
            )
        }
        val objectResult = json.parseToJsonElement(result).jsonObject
        val files = (objectResult["files"] as? JsonArray)?.map { it.jsonPrimitive.content }
            ?: listOf(objectResult.getValue("file_path").jsonPrimitive.content)
        return EngineDownloadResult(
            files = files,
            runtimeVersion = objectResult.getValue("runtime_version").jsonPrimitive.content,
        )
    }

    suspend fun probe(archive: File, expectedVersion: RuntimeVersion): RuntimeProbeResult {
        val options = JsonObject(mapOf(
            "archive_path" to JsonPrimitive(archive.absolutePath),
            "expected_version" to JsonPrimitive(expectedVersion.raw),
            "quickjs_path" to JsonPrimitive(nativePath("libqjs.so")),
            "ffmpeg_path" to JsonPrimitive(nativePath("libffmpeg.so")),
            "gallery_dl_path" to (galleryDlRuntimes.get().activeInstallation()?.directory?.absolutePath
                ?.let(::JsonPrimitive) ?: JsonNull),
        ))
        val result = mutex.withLock { callPython("probe", options.toString()) }
        val parsed = json.parseToJsonElement(result).jsonObject
        return RuntimeProbeResult(
            version = RuntimeVersion(parsed.getValue("version").jsonPrimitive.content),
            ejsVersion = parsed["ejs_version"]?.jsonPrimitive?.content,
            quickJsAvailable = parsed.getValue("quickjs_available").jsonPrimitive.content.toBoolean(),
            ffmpegAvailable = parsed.getValue("ffmpeg_available").jsonPrimitive.content.toBoolean(),
            galleryDlAvailable = parsed["gallery_dl_available"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
            galleryDlVersion = parsed.stringOrNull("gallery_dl_version"),
        )
    }

    suspend fun probeGalleryDl(directory: File, expectedVersion: GalleryDlVersion): GalleryDlProbeResult {
        val options = JsonObject(mapOf(
            "gallery_dl_path" to JsonPrimitive(directory.absolutePath),
            "expected_version" to JsonPrimitive(expectedVersion.raw),
        ))
        val result = mutex.withLock { callPython("probe_gallery_dl", options.toString()) }
        val parsed = json.parseToJsonElement(result).jsonObject
        val version = GalleryDlVersion(parsed.getValue("version").jsonPrimitive.content)
        check(version == expectedVersion) { "gallery-dl probe returned an unexpected version" }
        return GalleryDlProbeResult(version, parsed.getValue("module_path").jsonPrimitive.content)
    }

    fun quickJsPath(): String? = nativePath("libqjs.so")
    fun ffmpegPath(): String? = nativePath("libffmpeg.so")

    private fun nativePath(name: String): String? =
        File(appContext.applicationInfo.nativeLibraryDir, name)
            .takeIf { it.isFile && it.canExecute() }
            ?.absolutePath

    private fun callPython(function: String, vararg arguments: String): String = try {
        android.util.Log.d(TAG, "callPython $function")
        module.callAttr(function, *arguments).toString()
            .also { android.util.Log.d(TAG, "callPython $function complete") }
    } catch (error: PyException) {
        if (error.message?.contains(CANCELLED_MARKER) == true) throw CancellationException("Download cancelled")
        throw parseMediaException(error)
    }

    private fun parseMediaInfo(payload: String): MediaInfo {
        val root = json.parseToJsonElement(payload).jsonObject
        return MediaInfo(
            id = root.getValue("id").jsonPrimitive.content,
            title = root.getValue("title").jsonPrimitive.content,
            webpageUrl = root.getValue("webpage_url").jsonPrimitive.content,
            extractor = root.stringOrNull("extractor"),
            uploader = root.stringOrNull("uploader"),
            thumbnail = root.stringOrNull("thumbnail"),
            durationSeconds = root["duration"]?.jsonPrimitive?.doubleOrNull,
            isLive = root["is_live"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
            kind = root["kind"]?.jsonPrimitive?.content?.let { value ->
                runCatching { MediaKind.valueOf(value) }.getOrDefault(MediaKind.VIDEO)
            } ?: MediaKind.VIDEO,
            directUrl = root.stringOrNull("direct_url"),
            extension = root.stringOrNull("extension"),
            engine = root.stringOrNull("engine") ?: "yt-dlp",
            items = (root["items"] as? JsonArray ?: JsonArray(emptyList())).map {
                val item = it.jsonObject
                MediaItem(
                    id = item.getValue("id").jsonPrimitive.content,
                    url = item.getValue("url").jsonPrimitive.content,
                    extension = item.getValue("extension").jsonPrimitive.content,
                    title = item.stringOrNull("title"),
                    thumbnail = item.stringOrNull("thumbnail"),
                    width = item["width"]?.jsonPrimitive?.content?.toIntOrNull(),
                    height = item["height"]?.jsonPrimitive?.content?.toIntOrNull(),
                    sizeBytes = item["size_bytes"]?.jsonPrimitive?.longOrNull,
                )
            },
            formats = (root.getValue("formats") as JsonArray).map {
                json.decodeFromJsonElement(MediaFormat.serializer(), it)
            },
        )
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        this[key]?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content

    private fun validateUrl(value: String) {
        val uri = java.net.URI(value.trim())
        require((uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()) {
            "Only http and https media URLs are supported"
        }
    }

    private fun parseMediaException(error: PyException): MediaException {
        val message = error.message.orEmpty()
        val marker = "VOLUMEN_MEDIA_ERROR:"
        val payload = message.substringAfter(marker, missingDelimiterValue = "")
        if (payload.isNotBlank()) {
            return runCatching {
                val objectValue = json.parseToJsonElement(payload).jsonObject
                val code = objectValue["code"]?.jsonPrimitive?.content
                    ?.let { value -> runCatching { MediaErrorCode.valueOf(value) }.getOrNull() }
                    ?: MediaErrorCode.EXTRACTION_FAILED
                MediaException(
                    code = code,
                    message = objectValue["message"]?.jsonPrimitive?.content
                        ?: MediaErrorMapper.userMessage(code),
                    details = objectValue["details"]?.jsonPrimitive?.content,
                )
            }.getOrElse { MediaErrorMapper.fromThrowable(error) }
        }
        return MediaErrorMapper.fromThrowable(error)
    }

    companion object {
        private const val TAG = "VolumenYtDlpEngine"
        private const val CANCELLED_MARKER = "__VOLUMEN_CANCELLED__"
    }
}

object YtDlpEventBridge {
    private val mutableEvents = MutableSharedFlow<String>(extraBufferCapacity = 512)
    val events: SharedFlow<String> = mutableEvents

    @JvmStatic
    fun emit(payload: String) {
        mutableEvents.tryEmit(payload)
    }
}

object YtDlpCancellation {
    private val tokens = mutableMapOf<String, AtomicBoolean>()

    @Synchronized
    fun create(): String = UUID.randomUUID().toString().also { tokens[it] = AtomicBoolean(false) }

    @JvmStatic
    @Synchronized
    fun isCancelled(token: String): Boolean = tokens[token]?.get() == true

    @Synchronized
    fun cancel(token: String) {
        tokens[token]?.set(true)
    }

    @Synchronized
    fun release(token: String) {
        tokens.remove(token)
    }
}
