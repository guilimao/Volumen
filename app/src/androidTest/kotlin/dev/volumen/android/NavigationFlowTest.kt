package dev.volumen.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val taskTitle = "导航回归 ${UUID.randomUUID()}"
    private var taskId: String? = null

    @After
    fun deleteNavigationTask() {
        taskId?.let { id ->
            runBlocking { repository().delete(id) }
        }
    }

    @Test
    fun downloadTaskLibraryCanReturnToDownloadTab() {
        seedCompletedTask()

        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText(taskTitle).fetchSemanticsNodes().isNotEmpty()
            }
            val draftUrl = "https://example.com/navigation-draft"
            compose.onNode(hasSetTextAction()).performTextInput(draftUrl)

            compose.onNodeWithText(taskTitle).performScrollTo().performClick()
            compose.onNodeWithText("媒体库").assertIsSelected()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("分享").fetchSemanticsNodes().isNotEmpty()
            }
            // Other instrumented tests may leave completed library records behind. Navigation only
            // needs a visible share action, not an ambiguous global text match.
            compose.onAllNodesWithText("分享")[0].performScrollTo().assertIsDisplayed()

            compose.onNodeWithText("下载").performClick()

            compose.onNodeWithText("下载").assertIsSelected()
            compose.onNodeWithText("粘贴媒体链接").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertTextContains(draftUrl)
        }
    }

    @Test
    fun bottomTabsCanBeRevisitedWithoutLosingDownloadDraft() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val draftUrl = "https://example.com/revisited-draft"
            compose.onNode(hasSetTextAction()).performTextInput(draftUrl)

            repeat(2) {
                compose.onNodeWithText("媒体库").performClick().assertIsSelected()
                compose.onNodeWithText("下载").performClick().assertIsSelected()
                compose.onNodeWithText("粘贴媒体链接").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).assertTextContains(draftUrl)

                compose.onNodeWithText("设置").performClick().assertIsSelected()
                compose.onNodeWithText("yt-dlp 运行时").assertIsDisplayed()
                compose.onNodeWithText("下载").performClick().assertIsSelected()
                compose.onNodeWithText("粘贴媒体链接").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).assertTextContains(draftUrl)
            }
        }
    }

    private fun seedCompletedTask() = runBlocking {
        val downloads = repository()
        val task = downloads.enqueue(
            DownloadRequest(
                url = "https://example.com/navigation-task",
                formatSelector = "best",
                formatLabel = "MP4",
                title = taskTitle,
            ),
        )
        taskId = task.id
        downloads.complete(
            task.id,
            listOf(DownloadOutput(name = "$taskTitle.mp4", uri = "content://dev.volumen.android.navigation/${task.id}")),
        )
    }

    private fun repository() = EntryPointAccessors.fromApplication(
        InstrumentationRegistry.getInstrumentation().targetContext,
        EngineEntryPoint::class.java,
    ).downloadRepository()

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
