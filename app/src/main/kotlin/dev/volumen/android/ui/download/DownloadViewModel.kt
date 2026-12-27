package dev.volumen.android.ui.download

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import dev.volumen.model.MediaErrorCode
import dev.volumen.model.MediaErrorMapper
import dev.volumen.model.MediaException
import dev.volumen.model.MediaInfo
import dev.volumen.model.QualityMode
import java.net.IDN
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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

    private var inspectJob: Job? = null
    private var inspectGeneration = 0L
    private var draftRevision = 0L

    init {
        viewModelScope.launch {
            settings.settings
                .map { it.defaultQuality }
                .distinctUntilChanged()
                .collect { mutableQuality.value = it }
        }
    }

    fun setUrl(value: String) {
        mutableUrl.value = value
        cancelInspect()
        resetSelection()
        draftRevision += 1
    }

    private fun cancelInspect() {
        inspectGeneration += 1
        inspectJob?.cancel()
        inspectJob = null
        mutableInspecting.value = false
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
        draftRevision += 1
    }

    fun importUrl(value: String) {
        setUrl(value)
        inspect()
    }

    fun inspect(urlOverride: String? = null) {
        val candidate = extractUrlFromText(urlOverride ?: mutableUrl.value)
        cancelInspect()
        resetSelection()
        if (candidate == null) {
            mutableError.value = "请输入有效的 http 或 https 媒体链接"
            return
        }
        val generation = inspectGeneration
        mutableInspecting.value = true
        inspectJob = viewModelScope.launch {
            try {
                // Read the latest saved default so a cold-start shared link uses the current setting.
                val preferredQuality = settings.settings.first().defaultQuality
                mutableQuality.value = preferredQuality
                val info = engineGateway.inspect(candidate)
                if (generation != inspectGeneration) return@launch
                if (info.isLive) {
                    mutableMedia.value = null
                    mutableError.value = "暂不支持下载直播流"
                    return@launch
                }
                val groups = FormatCatalog.build(info, ffmpegAvailable = true)
                val selected = FormatCatalog.defaultChoice(info, groups, preferredQuality)
                    ?: throw MediaException(MediaErrorCode.NO_MEDIA, "链接中没有可下载的格式")
                if (generation != inspectGeneration) return@launch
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == inspectGeneration) {
                    mutableMedia.value = null
                    mutableError.value = friendlyError(error)
                }
            } finally {
                if (generation == inspectGeneration) {
                    mutableInspecting.value = false
                }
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
        draftRevision += 1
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
        draftRevision += 1
    }

    fun selectAudioFormat(choice: FormatChoice) {
        mutableSelectedAudioFormat.value = choice
        draftRevision += 1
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
        draftRevision += 1
    }

    fun setAllImagesSelected(selected: Boolean) {
        val choices = imageChoices()
        mutableSelectedImageIds.value = if (selected) choices.map { it.id }.toSet() else emptySet()
        if (mutableSelectedCategory.value == FormatCategory.IMAGE) {
            mutableSelectedFormat.value = choices.firstOrNull { it.id in mutableSelectedImageIds.value }
        }
        draftRevision += 1
    }

    fun toggleCustomFormats() {
        mutableCustomExpanded.value = !mutableCustomExpanded.value
        draftRevision += 1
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
        val startRevision = draftRevision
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
                val saveFolder = settings.settings.first().saveFolder
                requests.forEach { request ->
                    val task = repository.enqueue(request)
                    DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id, saveFolder)
                }
                // Only clear the form if the user did not edit it while the enqueue was running.
                if (draftRevision == startRevision) {
                    mutableUrl.value = ""
                    resetSelection()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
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

    private fun startService(action: String, taskId: String?) {
        viewModelScope.launch {
            val saveFolder = settings.settings.first().saveFolder
            DownloadService.start(context, action, taskId, saveFolder)
        }
    }

    fun pause(taskId: String) = startService(DownloadService.ACTION_PAUSE, taskId)
    fun resume(taskId: String) = startService(DownloadService.ACTION_RESUME, taskId)
    fun cancel(taskId: String) = startService(DownloadService.ACTION_CANCEL, taskId)

    fun retry(taskId: String) {
        viewModelScope.launch {
            val saveFolder = settings.settings.first().saveFolder
            repository.updateStatus(taskId, DownloadStatus.QUEUED, null)
            DownloadService.start(context, DownloadService.ACTION_RETRY, taskId, saveFolder)
        }
    }

    fun clearFinished() {
        viewModelScope.launch { repository.clearFinished() }
    }

    private fun friendlyError(error: Exception): String =
        MediaErrorMapper.fromThrowable(error).message

    companion object {
        fun isSupportedUrl(value: String): Boolean = extractUrlFromText(value) != null
    }
}

private val SHARED_URL_PATTERN = Regex("https?://[^\\s<>\"'，。；：！？）】》]+", RegexOption.IGNORE_CASE)
private const val URL_TRAILING_PUNCTUATION = ".,;:!?)]}>\"'，。；：！？）】》"

/**
 * Extracts the first http(s) URL from pasted or shared text, trimming trailing punctuation.
 * Accepts uppercase schemes and IDN hosts, and rejects anything that is not http(s).
 */
fun extractUrlFromText(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val match = SHARED_URL_PATTERN.find(trimmed)
    val raw = when {
        match != null -> match.value
        trimmed.none(Char::isWhitespace) -> trimmed
        else -> return null
    }
    val candidate = raw.trimEnd { it in URL_TRAILING_PUNCTUATION }
    if (candidate.isEmpty()) return null
    val uri = runCatching { Uri.parse(candidate) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host
    if (host.isNullOrBlank()) {
        // Some Uri implementations do not expose a host for IDN authorities; validate manually.
        val authority = uri.authority ?: return null
        val hostPart = authority.substringAfterLast('@').substringBefore(':')
        if (hostPart.isBlank() || hostPart.any(Char::isWhitespace)) return null
        val asciiHost = runCatching { IDN.toASCII(hostPart) }.getOrNull() ?: return null
        if (asciiHost.isBlank()) return null
    } else if (host.any(Char::isWhitespace)) {
        return null
    }
    return candidate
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
