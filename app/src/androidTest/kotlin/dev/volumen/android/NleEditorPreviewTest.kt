package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.MediaTrimSource
import dev.volumen.android.ui.library.NleEditorMode
import dev.volumen.android.ui.library.NleKeyframeToggleButton
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleSpeedPanel
import dev.volumen.android.ui.library.NleTransform
import dev.volumen.android.ui.library.NleVideoTransformOverlay
import dev.volumen.android.ui.library.nleProjectForSource
import dev.volumen.android.ui.library.nleProjectForSourceWithAudio
import dev.volumen.model.DownloadOutput
import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Guards the preview video-transform overlay, keyframe button and extended speed panel. */
class NleEditorPreviewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun videoTransformOverlayMovesAndResizesSelectedClip() {
        val state = videoState()
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    NleVideoTransformOverlay(
                        state = state,
                        enabled = true,
                        onBeginEdit = { begins++ },
                        onUpdateTransform = { updates += it },
                        onEndEdit = { ends++ },
                    )
                }
            }
        }

        compose.onNodeWithTag("nle-video-transform-box").assertExists()
        compose.onNodeWithTag("nle-video-transform-handle").assertExists()
        compose.onNodeWithContentDescription("选中视频片段，拖动可移动，拖动右下角手柄可缩放")
            .assertExists()
        compose.onNodeWithContentDescription("拖动调整视频片段大小").assertExists()

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(60f, 30f),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, begins)
            assertEquals(1, ends)
            assertTrue("Expected move updates", updates.isNotEmpty())
            val moved = updates.last()
            assertTrue("Expected x to increase, got ${moved.x}", moved.x > 0.2f)
            assertTrue("Expected y to increase, got ${moved.y}", moved.y > 0.2f)
            assertEquals(0.5f, moved.width, 0.001f)
            assertEquals(0.5f, moved.height, 0.001f)
            assertTrue("Move must stay inside the frame", moved.x <= 0.5f + 0.001f)
            assertTrue("Move must stay inside the frame", moved.y <= 0.5f + 0.001f)
        }

        updates.clear()
        begins = 0
        ends = 0
        compose.onNodeWithTag("nle-video-transform-handle").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(60f, 30f),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, begins)
            assertEquals(1, ends)
            assertTrue("Expected resize updates", updates.isNotEmpty())
            val resized = updates.last()
            assertTrue("Expected width to grow, got ${resized.width}", resized.width > 0.5f)
            assertTrue("Expected height to grow, got ${resized.height}", resized.height > 0.5f)
            assertEquals(0.2f, resized.x, 0.001f)
            assertEquals(0.2f, resized.y, 0.001f)
            assertTrue("Resize must stay inside the frame", resized.width <= 0.8f + 0.001f)
            assertTrue("Resize must stay inside the frame", resized.height <= 0.8f + 0.001f)
        }
    }

    @Test
    fun videoTransformOverlayHidesWhenPlayheadLeavesClip() {
        val state = videoState(playheadMs = 10_000L)
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    NleVideoTransformOverlay(
                        state = state,
                        enabled = true,
                        onBeginEdit = {},
                        onUpdateTransform = {},
                        onEndEdit = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("nle-video-transform-box").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-handle").assertDoesNotExist()
    }

    @Test
    fun videoTransformOverlayHidesWithoutSelectedClip() {
        val state = videoState(selected = false)
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    NleVideoTransformOverlay(
                        state = state,
                        enabled = true,
                        onBeginEdit = {},
                        onUpdateTransform = {},
                        onEndEdit = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("nle-video-transform-box").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-handle").assertDoesNotExist()
    }

    @Test
    fun videoTransformOverlayHidesForGifProjects() {
        val state = gifState()
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    NleVideoTransformOverlay(
                        state = state,
                        enabled = true,
                        onBeginEdit = {},
                        onUpdateTransform = {},
                        onEndEdit = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("nle-video-transform-box").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-handle").assertDoesNotExist()
    }

    @Test
    fun keyframeToggleButtonIsAccessibleAndClickable() {
        var clicks = 0
        compose.setContent {
            MaterialTheme {
                NleKeyframeToggleButton(
                    enabled = true,
                    hasKeyframe = true,
                    onClick = { clicks++ },
                )
            }
        }

        compose.onNodeWithTag("nle-keyframe-toggle").assertExists()
        compose.onNodeWithContentDescription("在播放头添加或删除关键点").assertExists()
        compose.onNodeWithTag("nle-keyframe-toggle").performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun keyframeToggleButtonDisablesWhenUnavailable() {
        var clicks = 0
        compose.setContent {
            MaterialTheme {
                NleKeyframeToggleButton(
                    enabled = false,
                    hasKeyframe = false,
                    onClick = { clicks++ },
                )
            }
        }

        compose.onNodeWithTag("nle-keyframe-toggle").assertIsNotEnabled()
        compose.onNodeWithTag("nle-keyframe-toggle").performClick()
        compose.runOnIdle { assertEquals(0, clicks) }
    }

    @Test
    fun speedPanelValidatesManualSpeedAndAppliesSpeedReverseAndPitch() {
        val state = audioVideoState()
        var applied: Triple<Float, Float?, Boolean>? = null
        compose.setContent {
            MaterialTheme {
                NleSpeedPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { speed, pitch, reversed ->
                        applied = Triple(speed, pitch, reversed)
                    },
                )
            }
        }

        compose.onNodeWithTag("nle-speed-panel").assertExists()
        compose.onNodeWithTag("nle-speed-field").performTextClearance()
        compose.onNodeWithTag("nle-speed-field").performTextInput("5.0")
        compose.onNodeWithTag("nle-speed-apply").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertNull("Out-of-range speed must not apply", applied) }
        compose.onNodeWithText("速度范围仅支持 0.25× – 4×", useUnmergedTree = true)
            .assertExists()

        compose.onNodeWithTag("nle-speed-field").performTextClearance()
        compose.onNodeWithTag("nle-speed-field").performTextInput("1.5")
        compose.onNodeWithTag("nle-speed-reverse").performClick()
        compose.onNodeWithTag("nle-pitch-field").performTextClearance()
        compose.onNodeWithTag("nle-pitch-field").performTextInput("1.25")
        compose.onNodeWithTag("nle-speed-apply").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(Triple(1.5f, 1.25f, true), applied) }
    }

    @Test
    fun speedPanelHidesPitchForVideoOnlySelection() {
        val state = videoState()
        compose.setContent {
            MaterialTheme {
                NleSpeedPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { _, _, _ -> },
                )
            }
        }

        compose.onNodeWithTag("nle-speed-panel").assertExists()
        compose.onNodeWithTag("nle-speed-reverse").assertExists()
        compose.onNodeWithTag("nle-pitch-field").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-slider").assertDoesNotExist()
    }

    @Test
    fun speedPanelHidesReverseAndPitchForGif() {
        val state = gifState()
        compose.setContent {
            MaterialTheme {
                NleSpeedPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { _, _, _ -> },
                )
            }
        }

        compose.onNodeWithTag("nle-speed-panel").assertExists()
        compose.onNodeWithTag("nle-speed-reverse").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-field").assertDoesNotExist()
    }

    private fun videoState(
        playheadMs: Long = 1_000L,
        selected: Boolean = true,
    ): MediaTrimEditorState {
        val source = NleMediaSource(
            id = "source",
            name = "sample.mp4",
            uri = "file:///sample.mp4",
            mime = "video/mp4",
            durationMs = 10_000L,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = false,
        )
        val base = nleProjectForSource(source)
        val clip = base.clips.single().copy(
            videoTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
        )
        val project = base.copy(clips = listOf(clip))
        return MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = if (selected) setOf(clip.id) else emptySet(),
            selectedTrackId = project.tracks.single().id,
            playheadTimelineMs = playheadMs,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
        )
    }

    private fun audioVideoState(): MediaTrimEditorState {
        val source = NleMediaSource(
            id = "source",
            name = "sample.mp4",
            uri = "file:///sample.mp4",
            mime = "video/mp4",
            durationMs = 10_000L,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = true,
            channelCount = 2,
        )
        val project = nleProjectForSourceWithAudio(source)
        return MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = project.clips.mapTo(mutableSetOf()) { it.id },
            selectedTrackId = project.tracks.first().id,
            playheadTimelineMs = 1_000L,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
        )
    }

    private fun gifState(): MediaTrimEditorState {
        val source = NleMediaSource(
            id = "gif",
            name = "sample.gif",
            uri = "file:///sample.gif",
            mime = "image/gif",
            durationMs = 5_000L,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = false,
        )
        val project = nleProjectForSource(source)
        return MediaTrimEditorState(
            ready = true,
            source = MediaTrimSource(
                output = DownloadOutput("sample.gif", "file:///sample.gif"),
                kind = MediaKind.GIF,
                durationMs = 5_000L,
                width = 320,
                height = 180,
                hasAudio = false,
            ),
            project = project,
            selectedClipIds = setOf(project.clips.single().id),
            selectedTrackId = project.tracks.single().id,
            playheadTimelineMs = 1_000L,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
        )
    }
}
