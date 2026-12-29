package dev.volumen.android

import android.app.Application
import android.os.Build
import androidx.work.Configuration
import androidx.work.WorkerFactory
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.VideoFrameDecoder
import dagger.hilt.android.HiltAndroidApp
import dev.volumen.android.update.RuntimeUpdateEntryPoint
import dev.volumen.android.update.RuntimeUpdateWorker
import dev.volumen.android.update.VolumenWorkerFactory
import dev.volumen.android.update.RuntimeUpdateScheduler
import javax.inject.Inject

@HiltAndroidApp
class VolumenApplication : Application(), ImageLoaderFactory, Configuration.Provider {
    @Inject lateinit var updateScheduler: RuntimeUpdateScheduler
    private val workerFactory: WorkerFactory = VolumenWorkerFactory()

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(applicationContext)
            .components {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(VideoFrameDecoder.Factory())
            }
            .build()

    override fun onCreate() {
        super.onCreate()
        if (applicationInfo.processName == packageName) updateScheduler.sync()
    }
}
