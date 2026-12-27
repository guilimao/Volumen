package dev.volumen.android.update

import android.content.Context
import androidx.work.CoroutineWorker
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

class RuntimeUpdateWorker(
    context: Context,
    params: WorkerParameters,
    private val settings: SettingsRepository,
    private val runtimeManager: YtDlpRuntimeManager,
    private val galleryDlRuntimeManager: GalleryDlRuntimeManager,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            if (!settings.settings.first().automaticRuntimeUpdates) return Result.success()
            val ytDlpState = runtimeManager.checkForUpdate()
            if (ytDlpState is RuntimeUpdateState.Available) {
                runtimeManager.update(ytDlpState.release)
            }
            val galleryState = galleryDlRuntimeManager.checkForUpdate()
            if (galleryState is GalleryDlUpdateState.Available) {
                galleryDlRuntimeManager.update(galleryState.release)
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Expected Failed states are normal outcomes of the periodic run;
            // only unexpected exceptions ask WorkManager to retry.
            Result.retry()
        }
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
