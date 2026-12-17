package dev.volumen.android

import android.app.Application
import androidx.work.Configuration
import androidx.work.WorkerFactory
import dagger.hilt.android.HiltAndroidApp
import dev.volumen.android.update.RuntimeUpdateEntryPoint
import dev.volumen.android.update.RuntimeUpdateWorker
import dev.volumen.android.update.VolumenWorkerFactory
import dev.volumen.android.update.RuntimeUpdateScheduler
import javax.inject.Inject

@HiltAndroidApp
class VolumenApplication : Application(), Configuration.Provider {
    @Inject lateinit var updateScheduler: RuntimeUpdateScheduler
    private val workerFactory: WorkerFactory = VolumenWorkerFactory()

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        if (applicationInfo.processName == packageName) updateScheduler.sync()
    }
}
