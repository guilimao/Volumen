package dev.volumen.android.ui.download

import android.content.Context
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.downloader.DownloadFormats
import dev.volumen.downloader.DownloadService
import dev.volumen.downloader.EngineGateway
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaKind
import dev.volumen.model.QualityMode
import dev.volumen.model.isImage
import java.net.URI
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

@HiltViewModel
class DownloadViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
    private val engineGateway: EngineGateway,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val mutableUrl = MutableStateFlow("")
    val url: StateFlow<String> = mutableUrl.asStateFlow()
    private val mutableMedia = MutableStateFlow<MediaInfo?>(null)
    val media: StateFlow<MediaInfo?> = mutableMedia.asStateFlow()
    private val mutableQuality = MutableStateFlow(QualityMode.COMPATIBLE)
    val quality: StateFlow<QualityMode> = mutableQuality.asStateFlow()
    private val mutableInspecting = MutableStateFlow(false)
    val inspecting: StateFlow<Boolean> = mutableInspecting.asStateFlow()
    private val mutableEnqueuing = MutableStateFlow(false)
    val enqueuing: StateFlow<Boolean> = mutableEnqueuing.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError.asStateFlow()

    val tasks: StateFlow<List<DownloadTask>> = repository.observeTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            mutableQuality.value = settings.settings.first().defaultQuality
        }
    }

    fun setUrl(value: String) {
        mutableUrl.value = value
        mutableMedia.value = null
        mutableError.value = null
    }

    fun importUrl(value: String) {
        setUrl(value)
        inspect(value)
    }

    fun inspect(urlOverride: String? = null) {
        val candidate = (urlOverride ?: mutableUrl.value).trim()
        if (!isSupportedUrl(candidate)) {
            mutableError.value = "请输入有效的 http 或 https 媒体链接"
            return
        }
        mutableInspecting.value = true
        mutableError.value = null
        viewModelScope.launch {
            try {
                val info = engineGateway.inspect(candidate)
                if (info.isLive) {
                    mutableMedia.value = null
                    mutableError.value = "暂不支持下载直播流"
                } else {
                    mutableMedia.value = info
                    mutableUrl.value = candidate
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableMedia.value = null
                mutableError.value = friendlyError(error)
            } finally {
                mutableInspecting.value = false
            }
        }
    }

    fun selectQuality(mode: QualityMode) {
        mutableQuality.value = mode
        viewModelScope.launch { settings.setDefaultQuality(mode) }
    }

    fun download() {
        val info = mutableMedia.value ?: return
        if (mutableEnqueuing.value) return
        mutableEnqueuing.value = true
        viewModelScope.launch {
            try {
                val (_, label) = DownloadFormats.forMode(mutableQuality.value, ffmpegAvailable = true)
                val imageMode = info.isImage
                val request = DownloadRequest(
                    url = info.webpageUrl.ifBlank { mutableUrl.value },
                    webpageUrl = info.webpageUrl,
                    title = info.title,
                    thumbnail = info.thumbnail,
                    extractor = info.extractor,
                    formatSelector = if (imageMode) {
                        if (info.kind == MediaKind.GALLERY) "gallery" else "direct"
                    } else {
                        when (mutableQuality.value) {
                            QualityMode.COMPATIBLE -> DownloadFormats.MANAGED_COMPATIBLE
                            QualityMode.BEST -> DownloadFormats.MANAGED_BEST
                            QualityMode.AUDIO_ORIGINAL -> DownloadFormats.MANAGED_AUDIO_ORIGINAL
                            QualityMode.AUDIO_M4A -> DownloadFormats.MANAGED_AUDIO_M4A
                        }
                    },
                    formatLabel = if (imageMode) imageLabel(info) else label,
                    engine = info.engine,
                    mediaKind = info.kind,
                    directUrl = info.directUrl,
                    directExtension = info.extension,
                )
                val task = repository.enqueue(request)
                DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                mutableMedia.value = null
                mutableUrl.value = ""
                mutableError.value = null
            } catch (error: Exception) {
                mutableError.value = friendlyError(error)
            } finally {
                mutableEnqueuing.value = false
            }
        }
    }

    fun pause(taskId: String) = DownloadService.start(context, DownloadService.ACTION_PAUSE, taskId)
    fun resume(taskId: String) = DownloadService.start(context, DownloadService.ACTION_RESUME, taskId)
    fun cancel(taskId: String) = DownloadService.start(context, DownloadService.ACTION_CANCEL, taskId)

    fun retry(taskId: String) {
        viewModelScope.launch {
            repository.updateStatus(taskId, DownloadStatus.QUEUED, null)
            DownloadService.start(context, DownloadService.ACTION_RETRY, taskId)
        }
    }

    fun clearFinished() {
        viewModelScope.launch { repository.clearFinished() }
    }

    private fun friendlyError(error: Exception): String =
        error.message?.lineSequence()
            ?.map(String::trim)
            ?.firstOrNull(String::isNotEmpty)
            ?.take(300)
            ?: "无法读取该媒体，请检查链接或网络"

    companion object {
        fun isSupportedUrl(value: String): Boolean = runCatching {
            val uri = URI(value.trim())
            (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)

        private fun imageLabel(info: MediaInfo): String = when (info.kind) {
            MediaKind.GALLERY -> "图集 · ${info.items.size} 项"
            MediaKind.GIF -> "GIF 动图"
            MediaKind.IMAGE -> "原始图片 · ${info.extension?.uppercase() ?: "IMAGE"}"
            else -> info.extension?.uppercase() ?: "媒体"
        }
    }
}
