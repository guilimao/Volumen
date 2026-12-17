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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun downloadsAndPublishesLocalMedia() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        val entryPoint = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)

        ActivityScenario.launch(MainActivity::class.java).use {
            LocalMediaServer(instrumentation.context.assets.open("sample.mp4").use { it.readBytes() }).use { server ->
                val info = withTimeout(30_000) { entryPoint.engineGateway().inspect(server.url) }
                assertTrue(info.title.contains("sample", ignoreCase = true))

                val task = entryPoint.downloadRepository().enqueue(
                    DownloadRequest(
                        url = server.url,
                        formatSelector = "best",
                        formatLabel = "Local test",
                        title = info.title,
                    ),
                )
                DownloadService.start(context, DownloadService.ACTION_ENQUEUE, task.id)
                val finished = withTimeout(90_000) {
                    entryPoint.downloadRepository().observeTasks()
                        .map { tasks ->
                            tasks.firstOrNull { candidate ->
                                candidate.id == task.id && candidate.status in setOf(
                                    DownloadStatus.COMPLETED,
                                    DownloadStatus.FAILED,
                                    DownloadStatus.CANCELLED,
                                )
                            }
                        }
                        .filterNotNull()
                        .first()
                }
                assertEquals(finished.error, DownloadStatus.COMPLETED, finished.status)
                assertNotNull(finished.outputUri)
                finished.outputUri?.let { context.contentResolver.delete(android.net.Uri.parse(it), null, null) }
                entryPoint.downloadRepository().delete(task.id)
            }
        }
    }
}
