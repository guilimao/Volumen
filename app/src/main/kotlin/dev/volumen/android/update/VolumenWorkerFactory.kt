package dev.volumen.android.update

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import dagger.hilt.android.EntryPointAccessors

/** Small custom factory avoids coupling Hilt annotation processing to WorkManager metadata. */
class VolumenWorkerFactory : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? {
        if (workerClassName != RuntimeUpdateWorker::class.java.name) return null
        val entryPoint = EntryPointAccessors.fromApplication(
            appContext,
            RuntimeUpdateEntryPoint::class.java,
        )
        return RuntimeUpdateWorker(
            appContext,
            workerParameters,
            entryPoint.settingsRepository(),
            entryPoint.runtimeManager(),
            entryPoint.galleryDlRuntimeManager(),
        )
    }
}
