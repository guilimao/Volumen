package dev.volumen.android.ui.download

import android.content.Context
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.downloader.DownloadService
import dev.volumen.downloader.EngineGateway
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.FormatCatalog
import dev.volumen.model.FormatCategory
import dev.volumen.model.FormatChoice
import dev.volumen.model.FormatGroup
import dev.volumen.model.MediaInfo
import dev.volumen.model.MediaErrorMapper
import dev.volumen.model.MediaErrorCode
import dev.volumen.model.MediaException
import dev.volumen.model.QualityMode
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
    private val mutableFormatGroups = MutableStateFlow<List<FormatGroup>>(emptyList())
    val formatGroups: StateFlow<List<FormatGroup>> = mutableFormatGroups.asStateFlow()
    private val mutableSelectedFormat = MutableStateFlow<FormatChoice?>(null)
    val selectedFormat: StateFlow<FormatChoice?> = mutableSelectedFormat.asStateFlow()
    private val mutableSelectedAudioFormat = MutableStateFlow<FormatChoice?>(null)
    val selectedAudioFormat: StateFlow<FormatChoice?> = mutableSelectedAudioFormat.asStateFlow()
    private val mutableSelectedImageIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedImageIds: StateFlow<Set<String>> = mutableSelectedImageIds.asStateFlow()
    private val mutableSelectedCategory = MutableStateFlow<FormatCategory?>(null)
    val selectedCategory: StateFlow<FormatCategory?> = mutableSelectedCategory.asStateFlow()
    private val mutableCustomExpanded = MutableStateFlow(false)
    val customExpanded: StateFlow<Boolean> = mutableCustomExpanded.asStateFlow()

    val tasks: StateFlow<List<DownloadTask>> = repository.observeTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            mutableQuality.value = settings.settings.first().defaultQuality
        }
    }

    fun setUrl(value: String) {
        mutableUrl.value = value
        resetSelection()
    }

    private fun resetSelection() {
        mutableMedia.value = null
        mutableError.value = null
        mutableCustomExpanded.value = false
        mutableSelectedFormat.value = null
        mutableSelectedAudioFormat.value = null
        mutableSelectedImageIds.value = emptySet()
        mutableSelectedCategory.value = null
        mutableFormatGroups.value = emptyList()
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
                    val groups = FormatCatalog.build(info, ffmpegAvailable = true)
                    val selected = FormatCatalog.defaultChoice(info, groups, mutableQuality.value)
                    if (selected == null) {
                        throw MediaException(MediaErrorCode.NO_MEDIA, "链接中没有可下载的格式")
                    }
                    mutableFormatGroups.value = groups
                    mutableSelectedImageIds.value = groups
                        .firstOrNull { it.category == FormatCategory.IMAGE }
                        ?.choices
                        .orEmpty()
                        .map { it.id }
                        .toSet()
                    mutableSelectedFormat.value = selected
                    mutableSelectedCategory.value = selected.category
                    mutableSelectedAudioFormat.value = groups
                        .firstOrNull { it.category == FormatCategory.AUDIO }
                        ?.customChoices
                        ?.firstOrNull()
                    mutableCustomExpanded.value = false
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

    fun selectCategory(category: FormatCategory) {
        mutableSelectedCategory.value = category
        mutableCustomExpanded.value = false
        val current = mutableSelectedFormat.value
        if (category == FormatCategory.IMAGE) {
            mutableSelectedFormat.value = imageChoices().firstOrNull { it.id in mutableSelectedImageIds.value }
        } else if (current == null || current.category != category) {
            mutableSelectedFormat.value = mutableFormatGroups.value
                .firstOrNull { it.category == category }
                ?.let { group -> group.choices.firstOrNull() ?: group.customChoices.firstOrNull() }
        }
    }

    fun selectFormat(choice: FormatChoice) {
        mutableSelectedFormat.value = choice
        mutableSelectedCategory.value = choice.category
        if (choice.category == FormatCategory.IMAGE && choice.id !in mutableSelectedImageIds.value) {
            mutableSelectedImageIds.value = mutableSelectedImageIds.value + choice.id
        }
        if (choice.needsAudio && mutableSelectedAudioFormat.value == null) {
            mutableSelectedAudioFormat.value = mutableFormatGroups.value
                .firstOrNull { it.category == FormatCategory.AUDIO }
                ?.customChoices
                ?.firstOrNull()
        }
    }

    fun selectAudioFormat(choice: FormatChoice) {
        mutableSelectedAudioFormat.value = choice
    }

    fun setImageSelected(choice: FormatChoice, selected: Boolean) {
        if (choice.category != FormatCategory.IMAGE) return
        mutableSelectedImageIds.value = if (selected) {
            mutableSelectedImageIds.value + choice.id
        } else {
            mutableSelectedImageIds.value - choice.id
        }
        if (mutableSelectedCategory.value == FormatCategory.IMAGE) {
            mutableSelectedFormat.value = imageChoices().firstOrNull { it.id in mutableSelectedImageIds.value }
        }
    }

    fun setAllImagesSelected(selected: Boolean) {
        val choices = imageChoices()
        mutableSelectedImageIds.value = if (selected) choices.map { it.id }.toSet() else emptySet()
        if (mutableSelectedCategory.value == FormatCategory.IMAGE) {
            mutableSelectedFormat.value = choices.firstOrNull { it.id in mutableSelectedImageIds.value }
        }
    }

    fun toggleCustomFormats() {
        mutableCustomExpanded.value = !mutableCustomExpanded.value
    }

    fun download() {
        val info = mutableMedia.value ?: return
        if (mutableEnqueuing.value) return
        val category = mutableSelectedCategory.value ?: mutableSelectedFormat.value?.category
        val selectedChoice = mutableSelectedFormat.value
        val selectedImageIds = mutableSelectedImageIds.value
        val audio = mutableSelectedAudioFormat.value
        val groups = mutableFormatGroups.value
        val sourceUrl = mutableUrl.value
        mutableEnqueuing.value = true
        viewModelScope.launch {
            try {
                val choices = FormatCatalog.choicesForDownload(groups, category, selectedChoice, selectedImageIds)
                if (choices.isEmpty()) {
                    throw MediaException(
                        MediaErrorCode.NO_MEDIA,
                        if (category == FormatCategory.IMAGE) "请至少选择一张图像" else "请先选择可用的下载格式",
                    )
                }
                val availableAudio = groups
                    .firstOrNull { it.category == FormatCategory.AUDIO }
                    ?.customChoices
                    .orEmpty()
                choices.forEach { choice ->
                    if (choice.needsAudio && availableAudio.isNotEmpty() && audio == null) {
                        throw MediaException(MediaErrorCode.NO_MEDIA, "请选择配套音轨")
                    }
                }
                val requests = choices.map { choice ->
                    buildDownloadRequest(info, choice, audio, sourceUrl)
                }
                requests.forEach { request ->
                    val task = repository.enqueue(request)
                    DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                }
                mutableMedia.value = null
                mutableUrl.value = ""
                resetSelection()
            } catch (error: Exception) {
                mutableError.value = friendlyError(error)
            } finally {
                mutableEnqueuing.value = false
            }
        }
    }

    private fun imageChoices(): List<FormatChoice> = mutableFormatGroups.value
        .firstOrNull { it.category == FormatCategory.IMAGE }
        ?.choices
        .orEmpty()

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
        MediaErrorMapper.fromThrowable(error).message

    companion object {
        fun isSupportedUrl(value: String): Boolean = runCatching {
            val uri = URI(value.trim())
            (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)

    }
}

internal fun buildDownloadRequest(
    info: MediaInfo,
    choice: FormatChoice,
    audio: FormatChoice?,
    sourceUrl: String,
): DownloadRequest {
    val plan = FormatCatalog.resolveDownload(choice, audio)
    val itemUrl = choice.mediaItemId?.let { itemId -> info.items.firstOrNull { it.id == itemId }?.url }
    val directUrl = choice.directUrl ?: itemUrl ?: info.directUrl.takeIf { choice.mediaItemId == null }
    if (choice.category == FormatCategory.IMAGE && directUrl == null) {
        throw MediaException(MediaErrorCode.NO_MEDIA, "所选图像缺少下载地址")
    }
    return DownloadRequest(
        url = directUrl ?: info.webpageUrl.ifBlank { sourceUrl },
        webpageUrl = info.webpageUrl,
        title = info.title,
        thumbnail = info.thumbnail,
        extractor = info.extractor,
        formatSelector = plan.selector,
        formatLabel = plan.label,
        engine = info.engine,
        mediaKind = choice.mediaKind,
        directUrl = directUrl,
        directExtension = choice.extension ?: info.extension,
        mergeOutputFormat = plan.mergeOutputFormat,
        extractAudioM4A = choice.extractAudioM4A,
    )
}
