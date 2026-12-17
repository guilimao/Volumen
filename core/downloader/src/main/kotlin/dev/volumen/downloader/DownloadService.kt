package dev.volumen.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.downloads.MediaStorePublisher
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadStatus
import dev.volumen.ytdlp.EngineDownloadOptions
import dev.volumen.ytdlp.YtDlpCancellation
import dev.volumen.ytdlp.YtDlpEngine
import dev.volumen.ytdlp.YtDlpRuntimeManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@AndroidEntryPoint
class DownloadService : Service() {
    @Inject lateinit var engine: YtDlpEngine
    @Inject lateinit var runtimeManager: YtDlpRuntimeManager
    @Inject lateinit var repository: DownloadRepository
    @Inject lateinit var publisher: MediaStorePublisher
    @Inject lateinit var logStore: DownloadLogStore
    @Inject lateinit var json: Json

    private val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val activeTokens = ConcurrentHashMap<String, String>()
    private val pauseRequests = ConcurrentHashMap.newKeySet<String>()
    private val cancelRequests = ConcurrentHashMap.newKeySet<String>()
    private val progressFlows = ConcurrentHashMap<String, MutableStateFlow<DownloadProgress>>()
    private val progressJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    @Volatile private var currentTaskId: String? = null
    @Volatile private var currentTitle: String = "Volumen"
    private var lastNotificationUpdate = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        scope.launch {
            engine.events.collect { payload -> handleEngineEvent(payload) }
        }
        scope.launch {
            for (taskId in queue) {
                pending.remove(taskId)
                if (activeTokens.isEmpty()) process(taskId)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent ?: return START_NOT_STICKY
        val action = command.action ?: return START_NOT_STICKY
        if (action != ACTION_STOP) ensureForeground("准备下载队列", null)
        when (action) {
            ACTION_ENQUEUE -> {
                val taskId = command.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                scope.launch { enqueue(taskId) }
            }
            ACTION_RESUME, ACTION_RETRY -> {
                val taskId = command.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                scope.launch {
                    repository.updateStatus(taskId, DownloadStatus.QUEUED, null)
                    enqueue(taskId)
                }
            }
            ACTION_PAUSE -> command.getStringExtra(EXTRA_TASK_ID)?.let(::pause)
            ACTION_CANCEL -> command.getStringExtra(EXTRA_TASK_ID)?.let(::cancel)
            ACTION_RECOVER -> scope.launch { recoverQueue() }
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun enqueue(taskId: String) {
        synchronized(pending) {
            if (activeTokens.containsKey(taskId) || pending.contains(taskId)) return
            pending.add(taskId)
        }
        queue.send(taskId)
    }

    private suspend fun recoverQueue() {
        val tasks = repository.observeTasks().first()
        val recoverIds = tasks.filter {
            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
        }.map { it.id }
        tasks.filter { it.status == DownloadStatus.RUNNING }.forEach {
            repository.updateStatus(it.id, DownloadStatus.QUEUED, "应用重新打开，继续未完成的下载")
        }
        recoverIds.forEach { enqueue(it) }
        if (recoverIds.isEmpty()) stopSelf()
    }

    private suspend fun process(taskId: String) {
        val task = repository.getTask(taskId)
        if (task == null || task.status != DownloadStatus.QUEUED) {
            stopIfIdle()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            repository.updateStatus(taskId, DownloadStatus.FAILED, "需要存储权限才能导出到 Downloads")
            stopIfIdle()
            return
        }

        currentTaskId = taskId
        currentTitle = task.request.title
        repository.updateStatus(taskId, DownloadStatus.RUNNING)
        val token = YtDlpCancellation.create()
        activeTokens[taskId] = token
        startProgressObserver(taskId)
        var terminal = false
        try {
            val runtime = runtimeManager.ensureInstalled()
            val ffmpegAvailable = engine.ffmpegPath() != null
            val request = DownloadFormats.request(task.request, ffmpegAvailable)
            if (task.request.formatSelector == DownloadFormats.MANAGED_AUDIO_M4A && !ffmpegAvailable) {
                error("FFmpeg 不可用，无法提取 M4A 音频")
            }
            val outputDirectory = outputDirectory(taskId)
            outputDirectory.mkdirs()
            val result = engine.download(
                EngineDownloadOptions(
                    taskId = taskId,
                    url = request.url,
                    archivePath = runtime.archive.absolutePath,
                    outputDirectory = outputDirectory.absolutePath,
                    formatSelector = request.formatSelector,
                    mergeOutputFormat = request.mergeOutputFormat,
                    extractAudioM4A = request.extractAudioM4A,
                    quickJsPath = engine.quickJsPath(),
                    ffmpegPath = engine.ffmpegPath(),
                    engine = request.engine,
                    mediaKind = request.mediaKind,
                    directUrl = request.directUrl,
                    directExtension = request.directExtension,
                ),
                token,
            )
            currentTitle = "正在导入媒体"
            updateNotification(progress = null)
            val outputs = result.files.map { path ->
                val source = File(path)
                val uri = publisher.publish(source)
                DownloadOutput(source.name, uri?.toString().orEmpty())
            }
            repository.complete(taskId, outputs)
            result.files.forEach { File(it).delete() }
            terminal = true
        } catch (cancelled: CancellationException) {
            terminal = true
            withContext(NonCancellable) {
                val status = if (cancelRequests.contains(taskId)) DownloadStatus.CANCELLED else DownloadStatus.PAUSED
                repository.updateStatus(taskId, status)
            }
        } catch (error: Exception) {
            terminal = true
            val message = error.message?.lineSequence()
                ?.map(String::trim)
                ?.firstOrNull(String::isNotEmpty)
                ?.take(500)
                ?: "下载失败"
            logStore.append(taskId, "error", message)
            repository.updateStatus(taskId, DownloadStatus.FAILED, message)
        } finally {
            withContext(NonCancellable) {
                if (!terminal) {
                    val status = if (cancelRequests.contains(taskId)) DownloadStatus.CANCELLED else DownloadStatus.PAUSED
                    repository.updateStatus(taskId, status)
                }
                if (cancelRequests.contains(taskId)) outputDirectory(taskId).deleteRecursively()
                activeTokens.remove(taskId)
                progressJobs.remove(taskId)?.cancel()
                progressFlows.remove(taskId)
                YtDlpCancellation.release(token)
                pauseRequests.remove(taskId)
                cancelRequests.remove(taskId)
                currentTaskId = null
                currentTitle = "Volumen"
            }
            updateNotification(progress = null)
            stopIfIdle()
        }
    }

    private fun pause(taskId: String) {
        pauseRequests.add(taskId)
        activeTokens[taskId]?.let(YtDlpCancellation::cancel)
        scope.launch {
            if (!activeTokens.containsKey(taskId)) repository.updateStatus(taskId, DownloadStatus.PAUSED)
            updateNotification(progress = null)
        }
    }

    private fun cancel(taskId: String) {
        cancelRequests.add(taskId)
        activeTokens[taskId]?.let(YtDlpCancellation::cancel)
        scope.launch {
            if (!activeTokens.containsKey(taskId)) {
                repository.updateStatus(taskId, DownloadStatus.CANCELLED)
                outputDirectory(taskId).deleteRecursively()
            }
            updateNotification(progress = null)
        }
    }

    private fun handleEngineEvent(payload: String) {
        when (val event = DownloadEventParser.parse(payload)) {
            is DownloadEngineEvent.Progress -> {
                if (!activeTokens.containsKey(event.progress.taskId)) return
                progressFlows[event.progress.taskId]?.value = event.progress
                maybeUpdateNotification(event.progress)
            }
            is DownloadEngineEvent.Log -> {
                if (activeTokens.containsKey(event.taskId)) logStore.append(event.taskId, event.level, event.message)
            }
            is DownloadEngineEvent.Finished -> {
                progressFlows[event.taskId]?.value = DownloadProgress(
                    taskId = event.taskId,
                    downloadedBytes = event.downloadedBytes,
                    totalBytes = event.downloadedBytes,
                )
            }
            null -> Unit
        }
    }

    private fun startProgressObserver(taskId: String) {
        val flow = MutableStateFlow(DownloadProgress(taskId))
        progressFlows[taskId] = flow
        progressJobs[taskId] = scope.launch {
            flow.collectLatest { progress ->
                delay(750)
                repository.updateProgress(progress)
            }
        }
    }

    private fun maybeUpdateNotification(progress: DownloadProgress) {
        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdate >= 600) {
            lastNotificationUpdate = now
            updateNotification(progress)
        }
    }

    private fun ensureForeground(title: String, progress: DownloadProgress?) {
        val notification = buildNotification(title, progress)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private fun updateNotification(progress: DownloadProgress?) {
        if (currentTaskId == null && pending.isEmpty() && activeTokens.isEmpty()) return
        ensureForeground(currentTitle, progress)
    }

    private fun buildNotification(title: String, progress: DownloadProgress?): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val text = progress?.let {
            buildString {
                append(if (it.fraction != null) "${(it.fraction!! * 100).toInt()}%" else "下载中")
                it.speedBytesPerSecond?.takeIf { speed -> speed > 0 }?.let { speed -> append(" · ${formatBytes(speed)}/s") }
                it.etaSeconds?.takeIf { eta -> eta > 0 }?.let { eta -> append(" · ${formatDuration(eta)}") }
            }
        } ?: "队列中还有 ${pending.size} 个任务"
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(dev.volumen.downloader.R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)
        progress?.fraction?.let { builder.setProgress(100, (it * 100).toInt(), false) }
            ?: builder.setProgress(0, 0, true)
        currentTaskId?.let { taskId ->
            builder.addAction(0, "暂停", serviceIntent(ACTION_PAUSE, taskId, 1))
            builder.addAction(0, "取消", serviceIntent(ACTION_CANCEL, taskId, 2))
        }
        return builder.build()
    }

    private fun serviceIntent(action: String, taskId: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, DownloadService::class.java).setAction(action).putExtra(EXTRA_TASK_ID, taskId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun outputDirectory(taskId: String): File {
        require(taskId.matches(Regex("[a-fA-F0-9-]{1,64}"))) { "Invalid task id" }
        val base = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
        return File(base, "Volumen/$taskId")
    }

    private fun stopIfIdle() {
        if (activeTokens.isEmpty() && pending.isEmpty()) stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "下载队列",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "显示媒体下载进度与队列操作"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        currentTaskId?.let(::pause)
        stopSelf()
    }

    override fun onDestroy() {
        activeTokens.values.forEach(YtDlpCancellation::cancel)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_ENQUEUE = "dev.volumen.action.ENQUEUE"
        const val ACTION_RESUME = "dev.volumen.action.RESUME"
        const val ACTION_RETRY = "dev.volumen.action.RETRY"
        const val ACTION_PAUSE = "dev.volumen.action.PAUSE"
        const val ACTION_CANCEL = "dev.volumen.action.CANCEL"
        const val ACTION_RECOVER = "dev.volumen.action.RECOVER"
        const val ACTION_STOP = "dev.volumen.action.STOP"
        const val EXTRA_TASK_ID = "task_id"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context, action: String, taskId: String? = null) {
            val intent = Intent(context, DownloadService::class.java).setAction(action)
            taskId?.let { intent.putExtra(EXTRA_TASK_ID, it) }
            ContextCompat.startForegroundService(context, intent)
        }

        fun formatBytes(bytes: Double): String {
            if (bytes < 1024) return "${bytes.toInt()} B"
            val units = listOf("KB", "MB", "GB", "TB")
            var value = bytes / 1024
            var unit = 0
            while (value >= 1024 && unit < units.lastIndex) {
                value /= 1024
                unit++
            }
            return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
        }

        fun formatDuration(seconds: Long): String {
            val hours = seconds / 3600
            val minutes = (seconds % 3600) / 60
            val secs = seconds % 60
            return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
        }
    }
}
