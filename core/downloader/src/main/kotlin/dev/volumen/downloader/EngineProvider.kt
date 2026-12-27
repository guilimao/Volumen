package dev.volumen.downloader

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.model.GalleryDlVersion
import dev.volumen.model.RuntimeVersion
import dev.volumen.model.MediaErrorMapper
import dev.volumen.model.MediaException
import dev.volumen.ytdlp.YtDlpEngine
import dev.volumen.ytdlp.YtDlpRuntimeManager
import java.io.File
import kotlinx.coroutines.runBlocking

/** Synchronous cross-process API. Binder owns the call lifetime, so no Message can be recycled. */
class EngineProvider : ContentProvider() {
    private lateinit var engine: YtDlpEngine
    private lateinit var runtimeManager: YtDlpRuntimeManager

    override fun onCreate(): Boolean {
        val context = context ?: return false
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        engine = entryPoint.engine()
        runtimeManager = entryPoint.runtimeManager()
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle = try {
        when (method) {
            METHOD_INSPECT -> {
                val url = arg ?: throw IllegalArgumentException("Missing URL")
                val runtime = runBlocking { runtimeManager.ensureInstalled() }
                val info = runBlocking { engine.inspect(url, runtime) }
                Bundle().apply {
                    putString(KEY_RESULT, kotlinx.serialization.json.Json.encodeToString(
                        dev.volumen.model.MediaInfo.serializer(), info,
                    ))
                }
            }
            METHOD_PROBE -> {
                val archive = extras?.getString(KEY_ARCHIVE)
                    ?: throw IllegalArgumentException("Missing runtime archive")
                val version = RuntimeVersion(extras.getString(KEY_VERSION)
                    ?: throw IllegalArgumentException("Missing runtime version"))
                val result = runBlocking { engine.probe(File(archive), version) }
                Bundle().apply {
                    putString(KEY_VERSION, result.version.raw)
                    putString(KEY_EJS_VERSION, result.ejsVersion)
                    putBoolean(KEY_QUICKJS, result.quickJsAvailable)
                    putBoolean(KEY_FFMPEG, result.ffmpegAvailable)
                    putBoolean(KEY_GALLERY_DL, result.galleryDlAvailable)
                    putString(KEY_GALLERY_DL_VERSION, result.galleryDlVersion)
                }
            }
            METHOD_PROBE_GALLERY_DL -> {
                val directory = extras?.getString(KEY_GALLERY_DL_PATH)
                    ?: throw IllegalArgumentException("Missing gallery-dl runtime directory")
                val version = GalleryDlVersion(extras.getString(KEY_VERSION)
                    ?: throw IllegalArgumentException("Missing gallery-dl runtime version"))
                val result = runBlocking { engine.probeGalleryDl(File(directory), version) }
                Bundle().apply {
                    putString(KEY_VERSION, result.version.raw)
                    putString(KEY_MODULE_PATH, result.modulePath)
                }
            }
            else -> throw IllegalArgumentException("Unknown engine method")
        }
    } catch (error: Exception) {
        val mapped = MediaErrorMapper.fromThrowable(error)
        Bundle().apply {
            putString(KEY_ERROR, mapped.message)
            putString(KEY_ERROR_CODE, mapped.code.name)
            putString(KEY_ERROR_DETAILS, mapped.details)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val METHOD_INSPECT = "inspect"
        const val METHOD_PROBE = "probe"
        const val METHOD_PROBE_GALLERY_DL = "probe_gallery_dl"
        const val KEY_RESULT = "result"
        const val KEY_ERROR = "error"
        const val KEY_ERROR_CODE = "error_code"
        const val KEY_ERROR_DETAILS = "error_details"
        const val KEY_ARCHIVE = "archive"
        const val KEY_VERSION = "version"
        const val KEY_EJS_VERSION = "ejs_version"
        const val KEY_QUICKJS = "quickjs"
        const val KEY_FFMPEG = "ffmpeg"
        const val KEY_GALLERY_DL = "gallery_dl"
        const val KEY_GALLERY_DL_VERSION = "gallery_dl_version"
        const val KEY_GALLERY_DL_PATH = "gallery_dl_path"
        const val KEY_MODULE_PATH = "module_path"
        const val AUTHORITY_SUFFIX = ".engine"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface EngineEntryPoint {
    fun engine(): YtDlpEngine
    fun runtimeManager(): YtDlpRuntimeManager
    fun engineGateway(): EngineGateway
    fun downloadRepository(): DownloadRepository
}
