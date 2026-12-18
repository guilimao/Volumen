package dev.volumen.android.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.GalleryDlUpdateState
import dev.volumen.model.RuntimeUpdateState
import dev.volumen.ytdlp.GalleryDlRuntimeManager
import dev.volumen.ytdlp.RuntimeProbe
import dev.volumen.ytdlp.YtDlpRuntimeManager
import kotlinx.coroutines.flow.first

class RuntimeUpdateWorker(
    context: Context,
    params: WorkerParameters,
    private val settings: SettingsRepository,
    private val runtimeManager: YtDlpRuntimeManager,
    private val galleryDlRuntimeManager: GalleryDlRuntimeManager,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!settings.settings.first().automaticRuntimeUpdates) return Result.success()
        val ytDlpState = runtimeManager.checkForUpdate()
        if (ytDlpState is RuntimeUpdateState.Available) {
            setForeground(createForegroundInfo("正在更新 yt-dlp"))
            runtimeManager.update(ytDlpState.release)
        }
        val galleryState = galleryDlRuntimeManager.checkForUpdate()
        if (galleryState is GalleryDlUpdateState.Available) {
            setForeground(createForegroundInfo("正在更新 gallery-dl"))
            galleryDlRuntimeManager.update(galleryState.release)
        }
        return Result.success()
    }

    private fun createForegroundInfo(title: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "运行时更新", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText("验证并安装官方运行时")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "runtime-updates"
        private const val NOTIFICATION_ID = 1002
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface RuntimeUpdateEntryPoint {
    fun settingsRepository(): SettingsRepository
    fun runtimeManager(): YtDlpRuntimeManager
    fun runtimeProbe(): RuntimeProbe
    fun galleryDlRuntimeManager(): GalleryDlRuntimeManager
}
