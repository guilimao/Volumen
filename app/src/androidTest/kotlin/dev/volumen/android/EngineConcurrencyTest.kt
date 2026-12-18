package dev.volumen.android

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.downloader.DownloadService
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.MediaKind
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EngineConcurrencyTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun inspectCompletesWhileDownloadIsRunning() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalMediaServer(
                instrumentation.context.assets.open("sample.mp4").use { it.readBytes() },
                responseDelayMillis = 5_000,
            ).use { mediaServer ->
                LocalImageServer(
                    instrumentation.context.assets.open("test1.png").use { it.readBytes() },
                    instrumentation.context.assets.open("test2.png").use { it.readBytes() },
                    instrumentation.context.assets.open("test.gif").use { it.readBytes() },
                ).use { imageServer ->
                    val task = entryPoint.downloadRepository().enqueue(
                        DownloadRequest(
                            url = mediaServer.url,
                            formatSelector = "best",
                            formatLabel = "Concurrency test",
                            title = "Slow download",
                        ),
                    )
                    DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                    withTimeout(10_000) {
                        entryPoint.downloadRepository().observeTasks()
                            .map { tasks -> tasks.firstOrNull { it.id == task.id && it.status == DownloadStatus.RUNNING } }
                            .filterNotNull()
                            .first()
                    }
                    val info = withTimeout(3_000) { entryPoint.engineGateway().inspect(imageServer.imageUrl) }
                    assertEquals(MediaKind.IMAGE, info.kind)
                    val current = entryPoint.downloadRepository().observeTasks()
                        .map { tasks -> tasks.firstOrNull { it.id == task.id } }
                        .filterNotNull()
                        .first()
                    assertTrue(current.status == DownloadStatus.RUNNING || current.status == DownloadStatus.QUEUED)
                    DownloadService.start(context, DownloadService.ACTION_CANCEL, task.id)
                    entryPoint.downloadRepository().delete(task.id)
                }
            }
        }
    }
}
