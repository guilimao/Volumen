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
import dev.volumen.data.downloads.PublishedMedia
import dev.volumen.data.settings.SaveFolder
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadStatus
import dev.volumen.model.MediaErrorMapper
import dev.volumen.ytdlp.EngineDownloadOptions
import dev.volumen.ytdlp.YtDlpCancellation
import dev.volumen.ytdlp.YtDlpEngine
import dev.volumen.ytdlp.YtDlpRuntimeManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)

    // pending holds tasks that are queued or being started. A task moves from pending to
    // activeTokens atomically under the pending monitor so stopIfIdle can never observe a
    // gap and stop the service while work is still owned by the queue.
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val activeTokens = ConcurrentHashMap<String, String>()
    private val pauseRequests = ConcurrentHashMap.newKeySet<String>()
    private val cancelRequests = ConcurrentHashMap.newKeySet<String>()
    private val saveFolders = ConcurrentHashMap<String, String>()
    private val progressFlows = ConcurrentHashMap<String, MutableStateFlow<DownloadProgress>>()
    private val progressJobs = ConcurrentHashMap<String, Job>()

    // Serializes QUEUED -> RUNNING transitions with pause/cancel requests and publish guards.
    private val transitionMutex = Mutex()

    @Volatile private var latestStartId: Int = 0
    // Number of start commands whose synchronous/async handling has not settled yet.
    // Guarded by the pending monitor. stopIfIdle never stops while a command is settling.
    private var activeCommands: Int = 0
    @Volatile private var currentTaskId: String? = null
    @Volatile private var currentTitle: String = "Volumen"
    @Volatile private var lastNotificationUpdate = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        scope.launch {
            engine.events.collect { payload ->
                try {
                    handleEngineEvent(payload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // One malformed event must never stop collection for later tasks.
                }
            }
        }
        scope.launch {
            for (taskId in queue) {
                try {
                    if (activeTokens.isEmpty()) {
                        process(taskId)
                    } else {
                        // Another task is still active: keep this one queued instead of dropping it.
                        delay(250)
                        queue.trySend(taskId)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Keep consuming the queue even if one task failed unexpectedly.
                    synchronized(pending) { pending.remove(taskId) }
                    stopIfIdle()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent
        val action = command?.action
        if (command == null || action == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (action == ACTION_STOP) {
            // Never promote a stop request to a foreground service.
            synchronized(pending) { latestStartId = startId }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        beginCommand(startId)
        val taskId = command.getStringExtra(EXTRA_TASK_ID)?.takeIf(::isValidTaskId)
        val saveFolder = normalizeSaveFolder(command.getStringExtra(EXTRA_SAVE_FOLDER))
        when (action) {
            ACTION_ENQUEUE -> {
                if (taskId == null) {
                    settleCommand()
                    return START_NOT_STICKY
                }
                if (activeTokens.containsKey(taskId) || pending.contains(taskId)) {
                    // Duplicate enqueue: the worker that already owns the task keeps the FGS.
                } else {
                    rememberSaveFolder(taskId, saveFolder)
                    ensureForeground("准备下载队列", null)
                    enqueue(taskId)
                }
                settleCommand()
            }
            ACTION_RESUME, ACTION_RETRY -> {
                if (taskId == null) {
                    settleCommand()
                    return START_NOT_STICKY
                }
                if (activeTokens.containsKey(taskId) || pending.contains(taskId)) {
                    // Never overwrite the status of work that is already queued or running.
                    settleCommand()
                } else {
                    rememberSaveFolder(taskId, saveFolder)
                    ensureForeground("准备下载队列", null)
                    scope.launch { resume(taskId) }
                }
            }
            ACTION_PAUSE -> {
                if (taskId == null) settleCommand() else pause(taskId)
            }
            ACTION_CANCEL -> {
                if (taskId == null) settleCommand() else cancel(taskId)
            }
            ACTION_RECOVER -> {
                ensureForeground("准备下载队列", null)
                scope.launch { recoverQueue(saveFolder) }
            }
            else -> settleCommand()
        }
        return START_NOT_STICKY
    }

    private fun beginCommand(startId: Int) {
        synchronized(pending) {
            latestStartId = startId
            activeCommands++
        }
    }

    /** Marks a start command as fully handled and stops the service when nothing is left. */
    private fun settleCommand() {
        synchronized(pending) {
            if (activeCommands > 0) activeCommands--
            if (activeTokens.isEmpty() && pending.isEmpty() && activeCommands == 0) {
                val startId = latestStartId
                if (startId != 0) stopSelf(startId) else stopSelf()
            }
        }
    }

    private fun isValidTaskId(taskId: String): Boolean = TASK_ID_PATTERN.matches(taskId)

    private fun normalizeSaveFolder(value: String?): String? {
        val candidate = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return runCatching { SaveFolder.normalize(candidate) }.getOrNull()
    }

    private fun rememberSaveFolder(taskId: String, saveFolder: String?) {
        val folder = saveFolder ?: saveFolders[taskId] ?: return
        saveFolders[taskId] = folder
    }

    private fun saveFolderFor(taskId: String): String = saveFolders[taskId] ?: SaveFolder.DEFAULT_VALUE

    /** Registers the task synchronously before it is dispatched to the queue consumer. */
    private fun enqueue(taskId: String): Boolean {
        val accepted = synchronized(pending) {
            if (activeTokens.containsKey(taskId) || pending.contains(taskId)) {
                false
            } else {
                pending.add(taskId)
                true
            }
        }
        if (accepted) queue.trySend(taskId)
        return accepted
    }

    private suspend fun resume(taskId: String) {
        try {
            transitionMutex.withLock {
                if (activeTokens.containsKey(taskId) || pending.contains(taskId)) return@withLock
                val task = repository.getTask(taskId) ?: return@withLock
                when (task.status) {
                    DownloadStatus.COMPLETED, DownloadStatus.RUNNING -> return@withLock
                    DownloadStatus.QUEUED -> {
                        cancelRequests.remove(taskId)
                        pauseRequests.remove(taskId)
                        enqueue(taskId)
                    }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                        cancelRequests.remove(taskId)
                        pauseRequests.remove(taskId)
                        repository.updateStatus(taskId, DownloadStatus.QUEUED, null)
                        enqueue(taskId)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Leave the previous status in place; the user can retry.
        } finally {
            settleCommand()
        }
    }

    private suspend fun recoverQueue(saveFolder: String?) {
        try {
            val active = repository.getActiveTasks()
            val recoverable = active.filter {
                (it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED) &&
                    !activeTokens.containsKey(it.id)
            }
            if (recoverable.isEmpty()) return
            transitionMutex.withLock {
                recoverable.forEach { task ->
                    // Re-check under the lock: a live RUNNING task must never be rewritten to QUEUED.
                    if (activeTokens.containsKey(task.id)) return@forEach
                    saveFolders[task.id] = saveFolder ?: saveFolders[task.id] ?: SaveFolder.DEFAULT_VALUE
                    if (task.status == DownloadStatus.RUNNING) {
                        repository.requeueStaleRunning(task.id, "应用重新打开，继续未完成的下载")
                    }
                    enqueue(task.id)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Recovery is best effort; queued tasks remain in the database for the next launch.
        } finally {
            settleCommand()
        }
    }

    private fun pause(taskId: String) {
        pauseRequests.add(taskId)
        activeTokens[taskId]?.let(YtDlpCancellation::cancel)
        scope.launch {
            try {
                transitionMutex.withLock {
                    val token = activeTokens[taskId]
                    if (token != null) {
                        // Closes the race where the token was registered just after the request.
                        YtDlpCancellation.cancel(token)
                    } else {
                        val task = repository.getTask(taskId)
                        if (task != null &&
                            (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.RUNNING)
                        ) {
                            repository.updateStatus(taskId, DownloadStatus.PAUSED)
                        }
                        synchronized(pending) { pending.remove(taskId) }
                        pauseRequests.remove(taskId)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            } finally {
                updateNotification(progress = null)
                settleCommand()
            }
        }
    }

    private fun cancel(taskId: String) {
        cancelRequests.add(taskId)
        activeTokens[taskId]?.let(YtDlpCancellation::cancel)
        scope.launch {
            try {
                transitionMutex.withLock {
                    val token = activeTokens[taskId]
                    if (token != null) {
                        YtDlpCancellation.cancel(token)
                    } else {
                        val task = repository.getTask(taskId)
                        if (task != null && task.status != DownloadStatus.COMPLETED) {
                            repository.updateStatus(taskId, DownloadStatus.CANCELLED)
                        }
                        synchronized(pending) { pending.remove(taskId) }
                        cancelRequests.remove(taskId)
                        runCatching { outputDirectory(taskId).deleteRecursively() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            } finally {
                updateNotification(progress = null)
                settleCommand()
            }
        }
    }

    private class TaskStopped(val status: DownloadStatus) : CancellationException("Task stopped: $status")

    private suspend fun ensurePublishAllowed(taskId: String) {
        transitionMutex.withLock {
            if (cancelRequests.contains(taskId)) throw TaskStopped(DownloadStatus.CANCELLED)
            if (pauseRequests.contains(taskId)) throw TaskStopped(DownloadStatus.PAUSED)
            val current = repository.getTask(taskId)
            if (current == null || current.status != DownloadStatus.RUNNING) {
                val status = if (current?.status == DownloadStatus.PAUSED) {
                    DownloadStatus.PAUSED
                } else {
                    DownloadStatus.CANCELLED
                }
                throw TaskStopped(status)
            }
        }
    }

    private suspend fun process(taskId: String) {
        var token: String? = null
        var ownsTask = false
        var terminal = false
        var finalStatus: DownloadStatus? = null
        try {
            val task = repository.getTask(taskId)
            if (task == null || task.status != DownloadStatus.QUEUED) {
                terminal = true
                return
            }
            val started = transitionMutex.withLock {
                when {
                    cancelRequests.remove(taskId) -> {
                        repository.updateStatus(taskId, DownloadStatus.CANCELLED)
                        finalStatus = DownloadStatus.CANCELLED
                        terminal = true
                        false
                    }
                    pauseRequests.remove(taskId) -> {
                        repository.updateStatus(taskId, DownloadStatus.PAUSED)
                        finalStatus = DownloadStatus.PAUSED
                        terminal = true
                        false
                    }
                    else -> {
                        val current = repository.getTask(taskId)
                        when {
                            current == null || current.status != DownloadStatus.QUEUED -> {
                                terminal = true
                                false
                            }
                            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                                ContextCompat.checkSelfPermission(
                                    this,
                                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                ) != PackageManager.PERMISSION_GRANTED -> {
                                repository.updateStatus(taskId, DownloadStatus.FAILED, "需要存储权限才能导出到 Downloads")
                                finalStatus = DownloadStatus.FAILED
                                terminal = true
                                false
                            }
                            else -> {
                                val created = YtDlpCancellation.create()
                                token = created
                                ownsTask = true
                                synchronized(pending) {
                                    pending.remove(taskId)
                                    activeTokens[taskId] = created
                                }
                                repository.updateStatus(taskId, DownloadStatus.RUNNING)
                                true
                            }
                        }
                    }
                }
            }
            if (!started) return

            currentTaskId = taskId
            currentTitle = task.request.title
            startProgressObserver(taskId, task.progress)

            val runtime = runtimeManager.ensureInstalled()
            val ffmpegAvailable = engine.ffmpegPath() != null
            val request = DownloadFormats.request(task.request, ffmpegAvailable)
            if (task.request.formatSelector == DownloadFormats.MANAGED_AUDIO_M4A && !ffmpegAvailable) {
                error("FFmpeg 不可用，无法提取 M4A 音频")
            }
            val stagingDirectory = outputDirectory(taskId)
            stagingDirectory.mkdirs()
            val activeToken = checkNotNull(token) { "Missing cancellation token" }
            val result = engine.download(
                EngineDownloadOptions(
                    taskId = taskId,
                    url = request.url,
                    archivePath = runtime.archive.absolutePath,
                    outputDirectory = stagingDirectory.absolutePath,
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
                activeToken,
            )
            currentTitle = "正在导入媒体"
            updateNotification(progress = null)
            val saveFolder = saveFolderFor(taskId)
            val published = ArrayList<PublishedMedia>()
            try {
                val outputs = result.files.map { path ->
                    // Never publish files for a task that was paused/cancelled mid-download.
                    ensurePublishAllowed(taskId)
                    val media = publisher.publish(File(path), saveFolder, task.request.mediaKind)
                    published += media
                    DownloadOutput(media.displayName, media.uri.toString())
                }
                ensurePublishAllowed(taskId)
                repository.complete(taskId, outputs)
                finalStatus = DownloadStatus.COMPLETED
                terminal = true
                result.files.forEach { path -> runCatching { File(path).delete() } }
                runCatching { stagingDirectory.deleteRecursively() }
            } catch (error: Exception) {
                // Roll back anything already published so a failed import leaves no orphan.
                published.forEach { media -> runCatching { contentResolver.delete(media.uri, null, null) } }
                throw error
            }
        } catch (cancelled: CancellationException) {
            if (!ownsTask) throw cancelled
            terminal = true
            withContext(NonCancellable) {
                val status = (cancelled as? TaskStopped)?.status
                    ?: if (cancelRequests.contains(taskId)) DownloadStatus.CANCELLED else DownloadStatus.PAUSED
                finalStatus = status
                runCatching { repository.updateStatus(taskId, status) }
                if (status == DownloadStatus.CANCELLED) {
                    runCatching { outputDirectory(taskId).deleteRecursively() }
                }
            }
        } catch (error: Exception) {
            if (ownsTask) {
                terminal = true
                withContext(NonCancellable) {
                    finalStatus = DownloadStatus.FAILED
                    val message = MediaErrorMapper.fromThrowable(error).message
                    // Logging is best effort; the task must still be marked FAILED.
                    runCatching { logStore.append(taskId, "error", message) }
                    runCatching { repository.updateStatus(taskId, DownloadStatus.FAILED, message) }
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (ownsTask && !terminal) {
                    // Cancelled outside the task state machine (for example service teardown).
                    val status = if (cancelRequests.contains(taskId)) DownloadStatus.CANCELLED else DownloadStatus.PAUSED
                    finalStatus = status
                    runCatching { repository.updateStatus(taskId, status) }
                    if (status == DownloadStatus.CANCELLED) {
                        runCatching { outputDirectory(taskId).deleteRecursively() }
                    }
                }
                synchronized(pending) {
                    val activeToken = token
                    if (activeToken != null) activeTokens.remove(taskId, activeToken)
                    pending.remove(taskId)
                }
                token?.let(YtDlpCancellation::release)
                progressJobs.remove(taskId)?.cancel()
                progressFlows.remove(taskId)
                pauseRequests.remove(taskId)
                cancelRequests.remove(taskId)
                if (finalStatus == DownloadStatus.COMPLETED || finalStatus == DownloadStatus.CANCELLED) {
                    saveFolders.remove(taskId)
                }
                if (ownsTask) {
                    currentTaskId = null
                    currentTitle = "Volumen"
                }
                updateNotification(progress = null)
                stopIfIdle()
            }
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
                if (activeTokens.containsKey(event.taskId)) {
                    runCatching { logStore.append(event.taskId, event.level, event.message) }
                }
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

    private fun startProgressObserver(taskId: String, initial: DownloadProgress) {
        val flow = MutableStateFlow(initial)
        progressFlows[taskId] = flow
        progressJobs[taskId] = scope.launch {
            flow.collect { progress ->
                delay(750)
                runCatching { repository.updateProgress(progress) }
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
        runCatching { ensureForeground(currentTitle, progress) }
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
        require(isValidTaskId(taskId)) { "Invalid task id" }
        val base = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
        return File(base, "Volumen/$taskId")
    }

    private fun stopIfIdle() {
        synchronized(pending) {
            if (activeTokens.isEmpty() && pending.isEmpty() && activeCommands == 0) {
                val startId = latestStartId
                if (startId != 0) stopSelf(startId) else stopSelf()
            }
        }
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
        stopSelf(startId)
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
        const val EXTRA_SAVE_FOLDER = "save_folder"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 1001
        private val TASK_ID_PATTERN = Regex("[a-fA-F0-9-]{1,64}")

        fun start(
            context: Context,
            action: String,
            taskId: String? = null,
            saveFolder: String? = null,
        ) {
            val intent = Intent(context, DownloadService::class.java).setAction(action)
            taskId?.let { intent.putExtra(EXTRA_TASK_ID, it) }
            saveFolder?.let { intent.putExtra(EXTRA_SAVE_FOLDER, it) }
            // Pause/cancel/stop never promote the service to foreground; starting them with
            // startForegroundService would require startForeground() within 5 seconds.
            if (action == ACTION_PAUSE || action == ACTION_CANCEL || action == ACTION_STOP) {
                context.startService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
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
