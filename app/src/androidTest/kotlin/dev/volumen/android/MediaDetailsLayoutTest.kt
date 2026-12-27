package dev.volumen.android

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.LibraryMediaInfo
import dev.volumen.android.ui.library.ConversionAction
import dev.volumen.android.ui.library.ConversionConfig
import dev.volumen.android.ui.library.ConversionConfigDialog
import dev.volumen.android.ui.library.GifConversionConfig
import dev.volumen.android.ui.library.MEDIA_DETAILS_SCROLL_TAG
import dev.volumen.android.ui.library.MEDIA_DETAILS_SHEET_TAG
import dev.volumen.android.ui.library.MediaDetailsSheet
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadProgress
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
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

    @Test
    fun trimActionPassesTheResolvedOutputToTheEditor() {
        val output = DownloadOutput("trim.mp4", "")
        val task = testTask("trim", output)
        var trimmed by mutableStateOf<DownloadOutput?>(null)

        showContent {
            MediaDetailsSheet(
                task = task,
                output = output,
                onDismiss = {},
                onConvert = { _, _ -> },
                onTrim = { trimmed = it },
                mediaLoader = { _, selectedOutput ->
                    LibraryMediaInfo(selectedOutput, MediaKind.VIDEO, exists = true)
                },
            )
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("裁剪").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("media-trim-action").performClick()
        compose.runOnIdle { assertEquals(output, trimmed) }
    }

    @Test
    fun gifConfigDefaultsToNativeOptions() {
        var started by mutableStateOf<ConversionConfig?>(null)
        showContent {
            ConversionConfigDialog(
                action = ConversionAction.MAKE_GIF,
                kind = MediaKind.VIDEO,
                onDismiss = {},
                onStart = { started = it },
            )
        }

        compose.onNodeWithText("原生分辨率").assertExists()
        compose.onNodeWithText("原生帧率（回退 15 fps）").assertExists()
        compose.onNodeWithText("开始").performClick()
        compose.runOnIdle {
            assertTrue(requireNotNull(started).gifNativeResolution)
            assertTrue(requireNotNull(started).gifNativeFrameRate)
        }
    }

    @Test
    fun gifConfigAllowsPresetOverrides() {
        var started by mutableStateOf<ConversionConfig?>(null)
        showContent {
            ConversionConfigDialog(
                action = ConversionAction.MAKE_GIF,
                kind = MediaKind.VIDEO,
                onDismiss = {},
                onStart = { started = it },
            )
        }
        compose.onNodeWithTag("gif-size-options").performScrollToNode(hasText("720p"))
        compose.onNodeWithText("720p").performClick()
        // Selecting a fixed size reveals the width/height fields, pushing the frame-rate row
        // further down the dialog's vertical scroll.
        compose.onNodeWithTag("gif-fps-options").performScrollTo()
        compose.onNodeWithTag("gif-fps-options").performScrollToNode(hasText("30 fps"))
        compose.onNodeWithText("30 fps").performClick()
        compose.onNodeWithText("开始").performClick()
        compose.runOnIdle {
            val config = requireNotNull(started)
            assertEquals(false, config.gifNativeResolution)
            assertEquals(false, config.gifNativeFrameRate)
            assertEquals(720, config.gifWidth)
            assertEquals(30, config.gifFps)
        }
    }

    @Test
    fun gifAdvancedSettingsStayInlineAndPreserveSequenceOrder() {
        val outputs = (1..3).map { DownloadOutput("$it.png", "content://gallery/$it.png") }
        val task = testTask("gallery", outputs.first(), MediaKind.IMAGE).copy(outputs = outputs)
        var started by mutableStateOf<Pair<GifConversionConfig, List<DownloadOutput>>?>(null)

        showContent {
            MediaDetailsSheet(
                task = task,
                output = outputs.first(),
                onDismiss = {},
                onConvert = { _, _ -> },
                mediaLoader = { _, selectedOutput ->
                    LibraryMediaInfo(selectedOutput, MediaKind.IMAGE, exists = true)
                },
                onStartGif = { config, orderedOutputs -> started = config to orderedOutputs },
            )
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("制作动图").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText("制作动图").performScrollTo().performClick()
        compose.onNodeWithTag(MEDIA_DETAILS_SCROLL_TAG).performScrollToNode(hasText("动图高级设置"))
        compose.onNodeWithText("完整渲染").assertIsDisplayed()
        compose.onNodeWithTag(MEDIA_DETAILS_SCROLL_TAG).performScrollToNode(hasText("2.png"))
        compose.onAllNodesWithText("下移")[1].performClick()
        compose.onNodeWithTag(MEDIA_DETAILS_SCROLL_TAG).performScrollToNode(hasText("开始制作"))
        compose.onNodeWithText("开始制作").performClick()

        compose.runOnIdle {
            val result = requireNotNull(started)
            assertTrue(result.first.fullRange)
            assertTrue(result.first.nativeFrameRate)
            assertEquals(dev.volumen.converter.AnimationLoopMode.INFINITE, result.first.loopMode)
            assertEquals(listOf(outputs[0], outputs[2], outputs[1]), result.second)
        }
    }

    @Test
    fun firstOpenStaysExpandedWhenMetadataArrives() {
        val output = DownloadOutput("first-open.mp4", "")
        val task = testTask("first-open", output)
        val metadata = CompletableDeferred<LibraryMediaInfo?>()

        showContent(fontScale = 2f) {
            MediaDetailsSheet(
                task = task,
                output = output,
                onDismiss = {},
                onConvert = { _, _ -> },
                mediaLoader = { _, _ -> metadata.await() },
            )
        }
        compose.waitForIdle()

        val loadingBounds = assertExpanded()
        compose.onNodeWithText(output.name).assertIsDisplayed()

        metadata.complete(LibraryMediaInfo(output, MediaKind.VIDEO, exists = true))
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("制作动图").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        assertSameBounds(loadingBounds, assertExpanded())
        compose.onNodeWithText("制作动图").performScrollTo().assertIsDisplayed()
        assertSameBounds(loadingBounds, assertExpanded())
    }

    @Test
    fun switchingMediaResetsContentAndScrollWithoutMovingSheet() {
        val firstOutput = DownloadOutput("first.mp4", "")
        val secondOutput = DownloadOutput("second.m4a", "")
        val firstTask = testTask("first", firstOutput)
        val secondTask = testTask("second", secondOutput, MediaKind.AUDIO)
        val firstMetadata = CompletableDeferred<LibraryMediaInfo?>()
        val secondMetadata = CompletableDeferred<LibraryMediaInfo?>()
        firstMetadata.complete(LibraryMediaInfo(firstOutput, MediaKind.VIDEO, exists = true))
        var selectedTask by mutableStateOf(firstTask)
        var selectedOutput by mutableStateOf(firstOutput)

        showContent(fontScale = 3f) {
            MediaDetailsSheet(
                task = selectedTask,
                output = selectedOutput,
                onDismiss = {},
                onConvert = { _, _ -> },
                mediaLoader = { _, output ->
                    when (output.name) {
                        firstOutput.name -> firstMetadata.await()
                        else -> secondMetadata.await()
                    }
                },
            )
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("制作动图").fetchSemanticsNodes().isNotEmpty()
        }
        val expandedBounds = assertExpanded()

        compose.runOnIdle {
            selectedTask = secondTask
            selectedOutput = secondOutput
        }
        compose.waitForIdle()

        compose.onNodeWithText(secondOutput.name).assertIsDisplayed()
        compose.onNodeWithText(firstOutput.name).assertDoesNotExist()
        compose.onNodeWithText("压缩").assertDoesNotExist()
        assertEquals(0f, scrollOffset(), 0f)
        assertSameBounds(expandedBounds, assertExpanded())

        secondMetadata.complete(LibraryMediaInfo(secondOutput, MediaKind.AUDIO, exists = true))
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("调整音频").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        compose.onNodeWithText("制作动图").assertDoesNotExist()
        assertEquals(0f, scrollOffset(), 0f)
        assertSameBounds(expandedBounds, assertExpanded())
    }

    @Test
    fun contentSwipeDoesNotDismissExpandedSheet() {
        val output = DownloadOutput("scroll.mp4", "")
        val task = testTask("scroll", output)
        var dismissals = 0

        showContent(fontScale = 3f) {
            MediaDetailsSheet(
                task = task,
                output = output,
                onDismiss = { dismissals++ },
                onConvert = { _, _ -> },
                mediaLoader = { _, selectedOutput ->
                    LibraryMediaInfo(selectedOutput, MediaKind.VIDEO, exists = true)
                },
            )
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("制作动图").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val expandedBounds = assertExpanded()

        compose.onNodeWithTag(MEDIA_DETAILS_SCROLL_TAG).performTouchInput { swipeUp() }
        compose.waitForIdle()

        // A short reverse swipe stays inside the content instead of turning into a
        // sheet-dismiss gesture at the top edge.
        compose.onNodeWithTag(MEDIA_DETAILS_SCROLL_TAG).performTouchInput {
            swipeDown(startY = height * 0.2f, endY = height * 0.5f)
        }
        compose.waitForIdle()

        compose.onNodeWithTag(MEDIA_DETAILS_SHEET_TAG).assertIsDisplayed()
        assertEquals(0, dismissals)
        assertSameBounds(expandedBounds, assertExpanded())
    }

    private fun showContent(
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                MaterialTheme {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("media_details_test_host"),
                    ) {
                        content()
                    }
                }
            }
        }
    }

    private fun assertExpanded(): Rect {
        val host = compose.onNodeWithTag("media_details_test_host").fetchSemanticsNode().boundsInRoot
        val sheet = compose.onNodeWithTag(MEDIA_DETAILS_SHEET_TAG).fetchSemanticsNode().boundsInRoot
        // ModalBottomSheet measures against the window's content constraints, which exclude
        // system bars. The fixed 90% fill therefore lands around 83% of the full host height.
        assertTrue(
            "Sheet should fill most of the available content height: ${sheet.height}",
            sheet.height >= host.height * 0.8f && sheet.height <= host.height * 0.92f,
        )
        assertTrue("Sheet should be anchored near the top", sheet.top <= host.height * 0.2f)
        assertTrue("Sheet should stay anchored to the bottom", sheet.bottom >= host.height * 0.95f)
        return sheet
    }

    private fun assertSameBounds(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 1f)
        assertEquals(expected.top, actual.top, 1f)
        assertEquals(expected.right, actual.right, 1f)
        assertEquals(expected.bottom, actual.bottom, 1f)
    }

    private fun scrollOffset(): Float =
        compose.onNodeWithTag(MEDIA_DETAILS_SCROLL_TAG).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun testTask(
        id: String,
        output: DownloadOutput,
        kind: MediaKind = MediaKind.VIDEO,
    ) = DownloadTask(
        id = id,
        request = DownloadRequest(
            url = "https://example.com/$id",
            formatSelector = "best",
            formatLabel = "MP4",
            title = id,
            mediaKind = kind,
        ),
        status = DownloadStatus.COMPLETED,
        progress = DownloadProgress(id, totalBytes = 1_048_576),
        outputName = output.name,
        outputUri = output.uri,
        outputs = listOf(output),
        createdAtEpochMs = 0,
    )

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
