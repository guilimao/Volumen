package dev.volumen.android

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.MediaDetailsSheet
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import java.io.File
import org.junit.Rule
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaDetailsLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<MediaDetailsTestActivity>()

    @Test
    fun videoActionsRemainReachableWithoutThumbnail() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "vertical.mp4")
        instrumentation.context.assets.open("sample.mp4").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val output = DownloadOutput(file.name, Uri.fromFile(file).toString())
        val task = DownloadTask(
            id = "legacy-video",
            request = DownloadRequest(
                url = "https://example.com/video",
                formatSelector = "best",
                formatLabel = "MP4",
                title = "竖屏视频",
            ),
            status = DownloadStatus.COMPLETED,
            progress = DownloadProgress("legacy-video"),
            outputName = output.name,
            outputUri = output.uri,
            createdAtEpochMs = System.currentTimeMillis(),
        )
        try {
            compose.setContent {
                MaterialTheme {
                    MediaDetailsSheet(task = task, output = output, onDismiss = {}, onConvert = { _, _ -> })
                }
            }
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("压缩").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("压缩").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("制作动图").performScrollTo().assertIsDisplayed()
        } finally {
            file.delete()
        }
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun grantNotificationPermission() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.executeShellCommand(
                "pm grant ${instrumentation.targetContext.packageName} android.permission.POST_NOTIFICATIONS",
            ).close()
        }
    }
}
