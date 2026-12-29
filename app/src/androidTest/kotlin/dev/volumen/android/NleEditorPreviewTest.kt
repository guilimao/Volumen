package dev.volumen.android

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasType
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.MediaTrimSource
import dev.volumen.android.ui.library.NleAspectRatioOption
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleClipKeyframe
import dev.volumen.android.ui.library.NleEditorMode
import dev.volumen.android.ui.library.NleKeyframeToggleButton
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleSpeedPanel
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.NleTransform
import dev.volumen.android.ui.library.NleTransformSnapGuide
import dev.volumen.android.ui.library.NleTransformSnapTargets
import dev.volumen.android.ui.library.NleVideoTransformOverlay
import dev.volumen.android.ui.library.nleProjectForSource
import dev.volumen.android.ui.library.nleSnapTransformPosition
import dev.volumen.android.ui.library.nleSnapTransformResize
import dev.volumen.android.ui.library.nleTransformForAspectRatio
import dev.volumen.android.ui.library.nleTransformSnapTargets
import dev.volumen.android.ui.library.nleVideoTransformHitTest
import dev.volumen.android.ui.library.NleVideoTransformHit
import dev.volumen.model.DownloadOutput
import dev.volumen.model.MediaKind
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Guards the preview video-transform overlay (reliable drag/resize, snapping, long-press clip
 * menu, size panel, aspect presets and reset), the keyframe button and the speed panel.
 */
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
            OverlayHost(
                state = state,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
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
    fun videoTransformHandleHasComfortableTouchTargetAndStartsResizeOutsideVisual() {
        val state = videoState()
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            OverlayHost(
                state = state,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
        }

        val density = compose.density.density
        val bounds = compose.onNodeWithTag("nle-video-transform-handle")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Handle touch target should be at least 44dp wide, was ${bounds.width / density}dp",
            bounds.width / density >= 44f,
        )
        assertTrue(
            "Handle touch target should be at least 44dp tall, was ${bounds.height / density}dp",
            bounds.height / density >= 44f,
        )

        // 28dp from the handle center: outside the 15dp visual circle, inside the 30dp hit target.
        compose.onNodeWithTag("nle-video-transform-handle").performTouchInput {
            val start = center + Offset(28.dp.toPx(), 0f)
            swipe(
                start = start,
                end = start + Offset(24.dp.toPx(), 8.dp.toPx()),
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
        }
    }

    @Test
    fun videoTransformOverlayMovesSmallRectFromInside() {
        val state = videoState(transform = NleTransform(x = 0.35f, y = 0.35f, width = 0.2f, height = 0.2f))
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            OverlayHost(
                state = state,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
        }

        // A 48dp square still has a move area at its center: the handle hit target (30dp radius)
        // only covers the bottom-right corner.
        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput {
            val start = Offset(pxAt(0.45f), pxAt(0.45f))
            swipe(
                start = start,
                end = start + Offset(20.dp.toPx(), 10.dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, begins)
            assertEquals(1, ends)
            val moved = updates.last()
            assertTrue("Expected x to increase, got ${moved.x}", moved.x > 0.35f)
            assertTrue("Expected y to increase, got ${moved.y}", moved.y > 0.35f)
            assertEquals(0.2f, moved.width, 0.001f)
            assertEquals(0.2f, moved.height, 0.001f)
        }
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
    }

    @Test
    fun videoTransformOverlayResizesSmallRectFromAroundHandle() {
        val state = videoState(transform = NleTransform(x = 0.35f, y = 0.25f, width = 0.12f, height = 0.12f))
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            OverlayHost(
                state = state,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
        }

        // Small 29dp rectangle: press 18dp to the right of the handle center (outside the visible
        // 15dp radius) and drag to grow it.
        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput {
            val start = Offset(pxAt(0.47f) + 18.dp.toPx(), pxAt(0.37f))
            swipe(
                start = start,
                end = start + Offset(24.dp.toPx(), 12.dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, begins)
            assertEquals(1, ends)
            val resized = updates.last()
            assertTrue("Expected width to grow, got ${resized.width}", resized.width > 0.12f)
            assertTrue("Expected height to grow, got ${resized.height}", resized.height > 0.12f)
            assertEquals(0.35f, resized.x, 0.001f)
            assertEquals(0.25f, resized.y, 0.001f)
        }
    }

    @Test
    fun videoTransformOverlayResizesWhenRectTouchesRightAndBottomEdges() {
        val state = videoState(transform = NleTransform(x = 0.6f, y = 0.6f, width = 0.4f, height = 0.4f))
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            OverlayHost(
                state = state,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
        }

        // Press right at the bottom-right frame corner; the clamped visual handle sits 15dp inside.
        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput {
            val start = Offset(239.dp.toPx(), 239.dp.toPx())
            swipe(
                start = start,
                end = start + Offset((-30).dp.toPx(), (-20).dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, begins)
            assertEquals(1, ends)
            val resized = updates.last()
            assertEquals(0.275f, resized.width, 0.001f)
            assertEquals(0.4f - 20f / 240f, resized.height, 0.001f)
            assertEquals(0.6f, resized.x, 0.001f)
            assertEquals(0.6f, resized.y, 0.001f)
            assertTrue(resized.x + resized.width <= 1f + 0.0001f)
            assertTrue(resized.y + resized.height <= 1f + 0.0001f)
        }
    }

    @Test
    fun videoTransformOverlayResizesFullFrameTransform() {
        val state = videoState(transform = NleTransform(x = 0f, y = 0f, width = 1f, height = 1f))
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            OverlayHost(
                state = state,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
        }

        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput {
            val start = Offset(239.dp.toPx(), 239.dp.toPx())
            swipe(
                start = start,
                end = start + Offset((-30).dp.toPx(), (-30).dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        // Even at the frame edge the clipped 60dp target leaves >=44dp inside the preview.
        val density = compose.density.density
        val handleBounds = compose.onNodeWithTag("nle-video-transform-handle")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Edge handle target should still be >=44dp wide, was ${handleBounds.width / density}dp",
            handleBounds.width / density >= 44f,
        )
        assertTrue(
            "Edge handle target should still be >=44dp tall, was ${handleBounds.height / density}dp",
            handleBounds.height / density >= 44f,
        )
        compose.runOnIdle {
            assertEquals(1, begins)
            assertEquals(1, ends)
            val resized = updates.last()
            assertEquals(1f - 30f / 240f, resized.width, 0.001f)
            assertEquals(1f - 30f / 240f, resized.height, 0.001f)
            assertEquals(0f, resized.x, 0.001f)
            assertEquals(0f, resized.y, 0.001f)
            assertTrue(resized.x + resized.width <= 1f + 0.0001f)
            assertTrue(resized.y + resized.height <= 1f + 0.0001f)
        }
    }

    @Test
    fun longPressOpensMenuWhileTapAndShortDragStillWork() {
        val harness = OverlayHarness(videoState())
        compose.setContent { HarnessHost(harness) }

        // A plain tap must not open the menu or start an edit.
        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, harness.begins)
            assertEquals(0, harness.ends)
            assertTrue(harness.events.isEmpty())
        }

        // A short drag still moves the video object and must not open the menu.
        compose.onNodeWithTag("nle-video-transform-box").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(20.dp.toPx(), 10.dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, harness.begins)
            assertEquals(1, harness.ends)
            assertEquals("begin", harness.events.first())
            assertEquals("end", harness.events.last())
            assertTrue(harness.updates.isNotEmpty())
        }

        // Holding still on the video object opens the clip menu with all required actions.
        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertExists()
        compose.onNodeWithTag("nle-video-menu-size").assertExists()
        compose.onNodeWithTag("nle-video-menu-aspect").assertExists()
        compose.onNodeWithTag("nle-video-menu-reset").assertExists()
        compose.runOnIdle {
            assertEquals(1, harness.begins)
            assertEquals(1, harness.ends)
        }
    }

    @Test
    fun longPressMenuResetRestoresDefaultTransformAndClearsKeyframes() {
        val keyframes = listOf(
            NleClipKeyframe(0L, NleTransform(x = 0.1f, y = 0.1f, width = 0.3f, height = 0.3f)),
            NleClipKeyframe(2_000L, NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f)),
        )
        val harness = OverlayHarness(
            videoState(
                transform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
                keyframes = keyframes,
            ),
        )
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-menu-reset").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, harness.resets)
            assertEquals(listOf("reset"), harness.events)
            val clip = harness.state.project?.clips?.first { it.id == "clip-source" }
            assertTrue("Reset must use the ViewModel reset (no base transform)", clip?.videoTransform == null)
            assertTrue("Reset must clear keyframes", clip?.keyframes.isNullOrEmpty())
            assertEquals(0, harness.begins)
            assertEquals(0, harness.ends)
        }
    }

    @Test
    fun longPressMenuAspectRatioAppliesThroughTransformApis() {
        val harness = OverlayHarness(videoState())
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-menu-aspect").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-aspect-menu").assertExists()
        compose.onNodeWithTag("nle-video-aspect-1-1").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf("begin", "update", "end"), harness.events)
            assertEquals(1, harness.begins)
            assertEquals(1, harness.ends)
            val applied = harness.updates.single()
            // 320x180 project: a 1:1 object keeps its 0.5 width and becomes 0.5 * 16/9 tall.
            assertEquals(0.5f, applied.width, 0.001f)
            assertEquals(0.5f * 16f / 9f, applied.height, 0.001f)
            // Center (0.45, 0.45) is preserved where it fits inside the frame.
            assertEquals(0.45f, applied.x + applied.width / 2f, 0.001f)
            assertEquals(0.45f, applied.y + applied.height / 2f, 0.001f)
            assertTrue(applied.x >= 0f && applied.y >= 0f)
            assertTrue(applied.x + applied.width <= 1f + 0.0001f)
            assertTrue(applied.y + applied.height <= 1f + 0.0001f)
            val clip = harness.state.project?.clips?.first { it.id == "clip-source" }
            assertEquals(applied, clip?.videoTransform)
        }
    }

    @Test
    fun longPressMenuAspectRatioOriginalRestoresSourceAspect() {
        val harness = OverlayHarness(
            videoState(transform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.8f)),
        )
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-menu-aspect").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-aspect-original").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            val applied = harness.updates.single()
            // Source is 320x180 (16:9), so the 0.5x0.8 object becomes 0.5x0.5 around its center.
            assertEquals(0.5f, applied.width, 0.001f)
            assertEquals(0.5f, applied.height, 0.001f)
            assertEquals(0.2f, applied.x, 0.001f)
            assertEquals(0.35f, applied.y, 0.001f)
            val pixelRatio = (applied.width * 320f) / (applied.height * 180f)
            assertEquals(320f / 180f, pixelRatio, 0.001f)
        }
    }

    @Test
    fun longPressMenuAspectRatioIsKeyframeAware() {
        val keyframes = listOf(
            NleClipKeyframe(0L, NleTransform(x = 0.1f, y = 0.1f, width = 0.4f, height = 0.4f)),
            NleClipKeyframe(2_000L, NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f)),
        )
        val harness = OverlayHarness(
            videoState(
                transform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
                keyframes = keyframes,
            ),
        )
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-menu-aspect").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-aspect-16-9").performClick()
        compose.waitForIdle()

        compose.runOnIdle {
            assertEquals(listOf("begin", "update", "end"), harness.events)
            val applied = harness.updates.single()
            val clip = harness.state.project?.clips?.first { it.id == "clip-source" }
            assertTrue("Aspect edit must keep the existing keyframes", (clip?.keyframes?.size ?: 0) == 3)
            val keyframe = clip?.videoKeyframeAt(1_000L)
            assertEquals("Aspect edit must upsert a keyframe at the playhead", applied, keyframe?.transform)
            assertTrue(clip?.keyframes?.any { it.timeMs == 0L } == true)
            assertTrue(clip?.keyframes?.any { it.timeMs == 2_000L } == true)
        }
    }

    @Test
    fun sizePanelAppliesTransformSnapsToOtherLayersAndShowsGuides() {
        val harness = OverlayHarness(
            multiVideoState(
                selectedTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.3f, height = 0.3f),
                otherTransform = NleTransform(x = 0.6f, y = 0.3f, width = 0.3f, height = 0.4f),
            ),
        )
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-menu-size").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-size-panel").assertExists()

        // Requested right edge 0.59 is within 8dp of the other layer's left edge at 0.6.
        compose.onNodeWithTag("nle-video-size-width")
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(0.39f) }
        compose.waitForIdle()
        compose.runOnIdle {
            val snapped = harness.updates.last()
            assertEquals(0.4f, snapped.width, 0.001f)
            assertEquals(0.2f, snapped.x, 0.001f)
            assertEquals(1, harness.begins)
            assertEquals(0, harness.ends)
        }
        compose.onNodeWithTag("nle-video-snap-guides").assertExists()

        // 0.34 height leaves the bottom edge at 0.54, far enough from every target to stay unsnapped.
        compose.onNodeWithTag("nle-video-size-height")
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(0.34f) }
        compose.waitForIdle()
        compose.runOnIdle {
            val resized = harness.updates.last()
            assertEquals(0.34f, resized.height, 0.001f)
        }
        compose.onNodeWithTag("nle-video-snap-guides").assertDoesNotExist()

        // Moving the left edge from 0.18 to 0.20 aligns the right edge with the other layer's 0.6.
        compose.onNodeWithTag("nle-video-position-x")
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(0.18f) }
        compose.waitForIdle()
        compose.runOnIdle {
            val positioned = harness.updates.last()
            assertEquals(0.2f, positioned.x, 0.001f)
            assertEquals(0.4f, positioned.width, 0.001f)
            assertEquals(0.34f, positioned.height, 0.001f)
        }
        compose.onNodeWithTag("nle-video-snap-guides").assertExists()

        compose.onNodeWithTag("nle-video-size-apply").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-size-panel").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-snap-guides").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, harness.begins)
            assertEquals(1, harness.ends)
            assertEquals("end", harness.events.last())
            val clip = harness.state.project?.clips?.first { it.id == "clip-a" }
            val finalTransform = harness.updates.last()
            assertEquals(finalTransform, clip?.videoTransform)
            assertTrue(finalTransform.x >= 0f && finalTransform.y >= 0f)
            assertTrue(finalTransform.x + finalTransform.width <= 1f + 0.0001f)
            assertTrue(finalTransform.y + finalTransform.height <= 1f + 0.0001f)
        }
    }

    @Test
    fun handleResizeSnapsToOtherLayerEdge() {
        val harness = OverlayHarness(
            multiVideoState(
                selectedTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
                otherTransform = NleTransform(x = 0.6f, y = 0.3f, width = 0.3f, height = 0.4f),
            ),
        )
        compose.setContent { HarnessHost(harness) }

        // Drag the handle right by 44dp: requested right edge is 0.8833, snapping to 0.9.
        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput {
            val start = Offset(pxAt(0.7f), pxAt(0.7f))
            swipe(
                start = start,
                end = start + Offset(44.dp.toPx(), 0f),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-snap-guides").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, harness.ends)
            assertEquals(1, harness.begins)
            val snapped = harness.updates.last()
            assertEquals(0.7f, snapped.width, 0.001f)
            assertEquals(0.2f, snapped.x, 0.001f)
            assertEquals(0.5f, snapped.height, 0.001f)
            assertEquals(0.2f, snapped.y, 0.001f)
        }
    }

    @Test
    fun longPressMenuDismissesOnOutsideTap() {
        val harness = OverlayHarness(videoState())
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertExists()

        // A real outside tap goes through the window manager so the modal popup receives
        // ACTION_OUTSIDE; Compose's direct test injection would bypass the popup window.
        tapScreen(1000f, 2000f)
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue("Outside tap must not edit the transform", harness.events.isEmpty())
        }
    }

    @Test
    fun longPressMenuDoesNotOpenWhenDisabled() {
        val state = videoState()
        var begins = 0
        var ends = 0
        val updates = mutableListOf<NleTransform>()
        compose.setContent {
            OverlayHost(
                state = state,
                enabled = false,
                onBeginEdit = { begins++ },
                onUpdateTransform = { updates += it },
                onEndEdit = { ends++ },
            )
        }

        compose.onNodeWithTag("nle-video-transform-box").assertExists()
        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-overlay").performTouchInput {
            swipe(
                start = Offset(pxAt(0.45f), pxAt(0.45f)),
                end = Offset(pxAt(0.45f) + 30.dp.toPx(), pxAt(0.45f)),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, begins)
            assertEquals(0, ends)
            assertTrue(updates.isEmpty())
        }
    }

    @Test
    fun videoTransformOverlayWorksForMultiVideoTracksWhilePaused() {
        val harness = OverlayHarness(
            multiVideoState(
                selectedTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
                otherActive = false,
            ),
        )
        compose.setContent { HarnessHost(harness) }

        compose.onNodeWithTag("nle-video-transform-box").assertExists()
        compose.onNodeWithTag("nle-video-transform-handle").assertExists()

        compose.onNodeWithTag("nle-video-transform-box").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(20.dp.toPx(), 10.dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(harness.updates.isNotEmpty())
            val moved = harness.updates.last()
            assertTrue(moved.x > 0.2f)
            assertTrue(moved.y > 0.2f)
            assertEquals(0.5f, moved.width, 0.001f)
        }
        compose.onNodeWithTag("nle-video-transform-handle").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(20.dp.toPx(), 10.dp.toPx()),
                durationMillis = 250,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val resized = harness.updates.last()
            assertTrue(resized.width > 0.5f)
            assertTrue(resized.height > 0.5f)
        }
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
    }

    @Test
    fun videoTransformOverlayHidesWhenPlayheadLeavesClip() {
        // One millisecond past the clip end: selectedVideoClip intentionally still resolves the
        // clip on its exact end boundary for boundary keyframes, so step just beyond it.
        val state = videoState(playheadMs = 10_001L)
        compose.setContent { OverlayHost(state = state) }

        compose.onNodeWithTag("nle-video-transform-box").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-handle").assertDoesNotExist()
        compose.onNodeWithTag("nle-preview-test-root").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
    }

    @Test
    fun videoTransformOverlayHidesWithoutSelectedClip() {
        val state = videoState(selected = false)
        compose.setContent { OverlayHost(state = state) }

        compose.onNodeWithTag("nle-video-transform-box").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-handle").assertDoesNotExist()
        compose.onNodeWithTag("nle-preview-test-root").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
    }

    @Test
    fun videoTransformOverlayHidesForGifProjects() {
        val state = gifState()
        compose.setContent { OverlayHost(state = state) }

        compose.onNodeWithTag("nle-video-transform-box").assertDoesNotExist()
        compose.onNodeWithTag("nle-video-transform-handle").assertDoesNotExist()
        compose.onNodeWithTag("nle-preview-test-root").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-video-context-menu").assertDoesNotExist()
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
    fun speedPanelValidatesManualSpeedAndAppliesSpeed() {
        val state = videoState()
        var applied: Float? = null
        compose.setContent {
            MaterialTheme {
                NleSpeedPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { speed -> applied = speed },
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
        compose.onNodeWithTag("nle-speed-apply").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1.5f, applied) }
    }

    // ---- Pure helper coverage -------------------------------------------------------------

    @Test
    fun hitTestPrefersHandleTargetAndAllowsMoveInsideBox() {
        val transform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f)
        val layer = 240f

        // Handle center is the bottom-right corner: (0.7, 0.7) * 240 = 168dp.
        assertEquals(
            NleVideoTransformHit.RESIZE,
            nleVideoTransformHitTest(
                touch = Offset(190f, 168f),
                transform = transform,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
        assertEquals(
            NleVideoTransformHit.NONE,
            nleVideoTransformHitTest(
                touch = Offset(200f, 168f),
                transform = transform,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
        assertEquals(
            NleVideoTransformHit.MOVE,
            nleVideoTransformHitTest(
                touch = Offset(108f, 108f),
                transform = transform,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
        // 3dp outside the rectangle is still inside the move slop; 6dp is not.
        assertEquals(
            NleVideoTransformHit.MOVE,
            nleVideoTransformHitTest(
                touch = Offset(171f, 108f),
                transform = transform,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
        assertEquals(
            NleVideoTransformHit.NONE,
            nleVideoTransformHitTest(
                touch = Offset(174f, 108f),
                transform = transform,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
        // A 29dp rectangle still starts a move from its top-left corner (far from the handle),
        // while its center is covered by the 30dp handle target.
        val tiny = NleTransform(x = 0.35f, y = 0.25f, width = 0.12f, height = 0.12f)
        assertEquals(
            NleVideoTransformHit.RESIZE,
            nleVideoTransformHitTest(
                touch = Offset(98.4f, 74.4f),
                transform = tiny,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
        assertEquals(
            NleVideoTransformHit.MOVE,
            nleVideoTransformHitTest(
                touch = Offset(86f, 62f),
                transform = tiny,
                layerWidth = layer,
                layerHeight = layer,
                handleVisualSizePx = 30f,
                handleHitRadiusPx = 30f,
                boxSlopPx = 4f,
            ),
        )
    }

    @Test
    fun snapResizeHelperSnapsClampsAndKeepsOrigin() {
        val targets = NleTransformSnapTargets(
            x = listOf(0f, 0.5f, 1f, 0.6f, 0.9f),
            y = listOf(0f, 0.5f, 1f, 0.3f, 0.7f),
        )
        val start = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f)
        val threshold = 8f / 240f

        // Right edge 0.59 -> 0.6, bottom edge 0.51 -> 0.5.
        val snapped = nleSnapTransformResize(
            start = start,
            requestedWidth = 0.39f,
            requestedHeight = 0.31f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.4f, snapped.transform.width, 0.0001f)
        assertEquals(0.3f, snapped.transform.height, 0.0001f)
        assertEquals(0.2f, snapped.transform.x, 0.0001f)
        assertEquals(0.2f, snapped.transform.y, 0.0001f)
        assertEquals(
            listOf(NleTransformSnapGuide(vertical = true, position = 0.6f), NleTransformSnapGuide(vertical = false, position = 0.5f)),
            snapped.guides,
        )

        // Outside the snap distance: no change and no guides.
        val free = nleSnapTransformResize(
            start = start,
            requestedWidth = 0.45f,
            requestedHeight = 0.4f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.45f, free.transform.width, 0.0001f)
        assertEquals(0.4f, free.transform.height, 0.0001f)
        assertTrue(free.guides.isEmpty())

        // Requested size beyond the frame clamps to the frame and snaps the frame edge.
        val clamped = nleSnapTransformResize(
            start = start,
            requestedWidth = 5f,
            requestedHeight = 5f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.8f, clamped.transform.width, 0.0001f)
        assertEquals(0.8f, clamped.transform.height, 0.0001f)
        assertEquals(1f, clamped.transform.x + clamped.transform.width, 0.0001f)
        assertEquals(1f, clamped.transform.y + clamped.transform.height, 0.0001f)

        // Minimum size is enforced when shrinking.
        val shrunk = nleSnapTransformResize(
            start = start,
            requestedWidth = 0.001f,
            requestedHeight = 0.001f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.05f, shrunk.transform.width, 0.0001f)
        assertEquals(0.05f, shrunk.transform.height, 0.0001f)

        // Width-only / height-only snaps leave the other axis untouched.
        val widthOnly = nleSnapTransformResize(
            start = start,
            requestedWidth = 0.39f,
            requestedHeight = 0.5f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
            snapHeight = false,
        )
        assertEquals(0.4f, widthOnly.transform.width, 0.0001f)
        assertEquals(0.5f, widthOnly.transform.height, 0.0001f)
    }

    @Test
    fun snapPositionHelperSnapsEitherEdgeAndClamps() {
        val targets = NleTransformSnapTargets(
            x = listOf(0f, 0.5f, 0.6f, 0.9f, 1f),
            y = listOf(0f, 0.3f, 0.5f, 0.7f, 1f),
        )
        val start = NleTransform(x = 0.2f, y = 0.2f, width = 0.3f, height = 0.3f)
        val threshold = 8f / 240f

        // Leading edge snaps to 0.6 on X; trailing edge snaps to 0.5 on Y.
        val snapped = nleSnapTransformPosition(
            start = start,
            requestedX = 0.28f,
            requestedY = 0.28f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.3f, snapped.transform.x, 0.0001f)
        assertEquals(0.3f, snapped.transform.y, 0.0001f)
        assertEquals(0.3f, snapped.transform.width, 0.0001f)
        assertEquals(0.3f, snapped.transform.height, 0.0001f)
        assertEquals(
            listOf(NleTransformSnapGuide(vertical = true, position = 0.6f), NleTransformSnapGuide(vertical = false, position = 0.3f)),
            snapped.guides,
        )

        // 0.42/0.35 are far from every target edge.
        val free = nleSnapTransformPosition(
            start = start,
            requestedX = 0.42f,
            requestedY = 0.35f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.42f, free.transform.x, 0.0001f)
        assertEquals(0.35f, free.transform.y, 0.0001f)
        assertTrue(free.guides.isEmpty())

        // Clamp inside the frame and snap the trailing edge to 1.
        val clamped = nleSnapTransformPosition(
            start = start,
            requestedX = 5f,
            requestedY = 5f,
            targets = targets,
            thresholdX = threshold,
            thresholdY = threshold,
        )
        assertEquals(0.7f, clamped.transform.x, 0.0001f)
        assertEquals(0.7f, clamped.transform.y, 0.0001f)
        assertEquals(1f, clamped.transform.x + clamped.transform.width, 0.0001f)
        assertEquals(1f, clamped.transform.y + clamped.transform.height, 0.0001f)
    }

    @Test
    fun snapTargetsIncludeFrameOtherLayersAndCanvasAtPlayhead() {
        val canvasItem = MediaCanvasItem(
            id = "canvas-1",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0L,
            endMs = 10_000L,
            x = 0.05f,
            y = 0.05f,
            width = 0.1f,
            height = 0.1f,
        )
        val state = multiVideoState(
            selectedTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
            otherTransform = NleTransform(x = 0.6f, y = 0.3f, width = 0.3f, height = 0.4f),
            otherActive = false,
            canvasItems = listOf(canvasItem),
        )
        // Move the inactive other clip to an unmistakable spot.
        val inactiveTransform = NleTransform(x = 0.42f, y = 0.42f, width = 0.1f, height = 0.1f)
        val project = state.project!!.copy(
            clips = state.project.clips.map { clip ->
                if (clip.id == "clip-b") clip.copy(videoTransform = inactiveTransform) else clip
            },
        )
        val targets = nleTransformSnapTargets(
            state = state.copy(project = project),
            excludeClipId = "clip-a",
        )

        // Frame boundaries and center lines.
        assertTrue(targets.x.containsAll(listOf(0f, 0.5f, 1f)))
        assertTrue(targets.y.containsAll(listOf(0f, 0.5f, 1f)))
        // Canvas layer edges and center at the playhead.
        assertTrue(targets.x.any { abs(it - 0.05f) < 0.0001f })
        assertTrue(targets.x.any { abs(it - 0.15f) < 0.0001f })
        assertTrue(targets.x.any { abs(it - 0.10f) < 0.0001f })
        assertTrue(targets.y.any { abs(it - 0.05f) < 0.0001f })
        assertTrue(targets.y.any { abs(it - 0.15f) < 0.0001f })
        // Selected clip's own edges are excluded.
        assertFalse(targets.x.any { abs(it - 0.2f) < 0.0001f })
        assertFalse(targets.x.any { abs(it - 0.7f) < 0.0001f })
        assertFalse(targets.y.any { abs(it - 0.2f) < 0.0001f })
        assertFalse(targets.y.any { abs(it - 0.7f) < 0.0001f })
        // Inactive video layer at the playhead is excluded.
        assertFalse(targets.x.any { abs(it - 0.42f) < 0.0001f })
        assertFalse(targets.x.any { abs(it - 0.52f) < 0.0001f })
        assertFalse(targets.y.any { abs(it - 0.42f) < 0.0001f })
    }

    @Test
    fun snapTargetsIncludeActiveOtherVideoLayersAtPlayhead() {
        val state = multiVideoState(
            selectedTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
            otherTransform = NleTransform(x = 0.6f, y = 0.3f, width = 0.3f, height = 0.4f),
            otherActive = true,
        )
        val targets = nleTransformSnapTargets(state = state, excludeClipId = "clip-a")
        assertTrue(targets.x.any { abs(it - 0.6f) < 0.0001f })
        assertTrue(targets.x.any { abs(it - 0.9f) < 0.0001f })
        assertTrue(targets.x.any { abs(it - 0.75f) < 0.0001f })
        assertTrue(targets.y.any { abs(it - 0.3f) < 0.0001f })
        assertTrue(targets.y.any { abs(it - 0.7f) < 0.0001f })
    }

    @Test
    fun aspectRatioHelperCoversAllPresetsPreservingCenterAndFrame() {
        val projectWidth = 320
        val projectHeight = 180
        val sourceWidth = 320
        val sourceHeight = 180
        val current = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f)
        val centerX = current.x + current.width / 2f
        val centerY = current.y + current.height / 2f
        for (option in NleAspectRatioOption.entries) {
            val result = nleTransformForAspectRatio(
                current = current,
                option = option,
                projectWidth = projectWidth,
                projectHeight = projectHeight,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
            )
            val expectedRatio = option.ratio ?: (sourceWidth.toFloat() / sourceHeight.toFloat())
            val pixelRatio = (result.width * projectWidth) / (result.height * projectHeight)
            assertEquals(
                "Unexpected aspect ratio for ${option.label}",
                expectedRatio,
                pixelRatio,
                0.002f,
            )
            assertTrue("${option.label} x inside frame", result.x >= 0f)
            assertTrue("${option.label} y inside frame", result.y >= 0f)
            assertTrue(
                "${option.label} right inside frame",
                result.x + result.width <= 1f + 0.0001f,
            )
            assertTrue(
                "${option.label} bottom inside frame",
                result.y + result.height <= 1f + 0.0001f,
            )
            if (result.width < 1f - 0.0001f) {
                assertEquals(
                    "Center X should be preserved where it fits for ${option.label}",
                    centerX,
                    result.x + result.width / 2f,
                    0.001f,
                )
            }
            if (result.height < 1f - 0.0001f) {
                assertEquals(
                    "Center Y should be preserved where it fits for ${option.label}",
                    centerY,
                    result.y + result.height / 2f,
                    0.001f,
                )
            }
        }
    }

    @Test
    fun aspectRatioHelperFitsPortraitSourceAndClampsNearFrameEdge() {
        // Source is landscape 16:9 but the project is portrait 9:16.
        val portraitProject = nleTransformForAspectRatio(
            current = NleTransform(x = 0f, y = 0.34f, width = 1f, height = 0.32f),
            option = NleAspectRatioOption.ORIGINAL,
            projectWidth = 180,
            projectHeight = 320,
            sourceWidth = 320,
            sourceHeight = 180,
        )
        val portraitRatio = (portraitProject.width * 180f) / (portraitProject.height * 320f)
        assertEquals(320f / 180f, portraitRatio, 0.002f)
        assertTrue(portraitProject.x + portraitProject.width <= 1f + 0.0001f)
        assertTrue(portraitProject.y + portraitProject.height <= 1f + 0.0001f)

        // An object at the bottom-right corner cannot keep its center after a 1:1 reshape.
        val nearEdge = nleTransformForAspectRatio(
            current = NleTransform(x = 0.9f, y = 0.9f, width = 0.1f, height = 0.1f),
            option = NleAspectRatioOption.SQUARE,
            projectWidth = 320,
            projectHeight = 180,
            sourceWidth = 320,
            sourceHeight = 180,
        )
        assertEquals(0.1f, nearEdge.width, 0.001f)
        assertEquals(0.1f * 16f / 9f, nearEdge.height, 0.001f)
        assertTrue(nearEdge.x + nearEdge.width <= 1f + 0.0001f)
        assertTrue(nearEdge.y + nearEdge.height <= 1f + 0.0001f)
        assertTrue(nearEdge.x >= 0f && nearEdge.y >= 0f)
    }

    // ---- Helpers --------------------------------------------------------------------------

    @Composable
    private fun OverlayHost(
        state: MediaTrimEditorState,
        enabled: Boolean = true,
        onBeginEdit: () -> Unit = {},
        onUpdateTransform: (NleTransform) -> Unit = {},
        onEndEdit: () -> Unit = {},
        onResetTransform: () -> Unit = {},
    ) {
        MaterialTheme {
            Box(
                modifier = Modifier
                    .size(TEST_BOX_SIZE)
                    .testTag("nle-preview-test-root"),
            ) {
                NleVideoTransformOverlay(
                    state = state,
                    enabled = enabled,
                    onBeginEdit = onBeginEdit,
                    onUpdateTransform = onUpdateTransform,
                    onEndEdit = onEndEdit,
                    onResetTransform = onResetTransform,
                )
            }
        }
    }

    @Composable
    private fun HarnessHost(harness: OverlayHarness) {
        OverlayHost(
            state = harness.state,
            onBeginEdit = harness.onBeginEdit,
            onUpdateTransform = harness.onUpdateTransform,
            onEndEdit = harness.onEndEdit,
            onResetTransform = harness.onResetTransform,
        )
    }

    /** Simulates the ViewModel's transform/keyframe/reset behaviour for overlay tests. */
    private class OverlayHarness(initialState: MediaTrimEditorState) {
        var state by mutableStateOf(initialState)
        var begins = 0
        var ends = 0
        var resets = 0
        val updates = mutableListOf<NleTransform>()
        val events = mutableListOf<String>()
        var snapshot: NleProject? = null

        val onBeginEdit: () -> Unit = {
            begins++
            events += "begin"
            if (snapshot == null) snapshot = state.project
        }

        val onUpdateTransform: (NleTransform) -> Unit = { transform ->
            updates += transform
            events += "update"
            val project = state.project
            val clip = state.selectedVideoClip
            if (project != null && clip != null) {
                val localMs = (state.playheadTimelineMs - clip.timelineStartMs).coerceAtLeast(0L)
                val updated = if (clip.keyframes.isNotEmpty()) {
                    clip.upsertVideoKeyframe(localMs, transform)
                } else {
                    clip.copy(videoTransform = transform)
                }
                state = state.copy(
                    project = project.copy(
                        clips = project.clips.map { if (it.id == clip.id) updated else it },
                    ),
                )
            }
        }

        val onEndEdit: () -> Unit = {
            ends++
            events += "end"
            snapshot = null
        }

        val onResetTransform: () -> Unit = {
            resets++
            events += "reset"
            val project = state.project
            val clip = state.selectedVideoClip
            if (project != null && clip != null) {
                val updated = clip.copy(videoTransform = null, keyframes = emptyList())
                state = state.copy(
                    project = project.copy(
                        clips = project.clips.map { if (it.id == clip.id) updated else it },
                    ),
                )
            }
        }
    }

    private fun TouchInjectionScope.pxAt(normalized: Float): Float =
        (normalized * TEST_BOX_DP).dp.toPx()

    private fun tapScreen(x: Float, y: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 40L, MotionEvent.ACTION_UP, x, y, 0)
        try {
            instrumentation.uiAutomation.injectInputEvent(down, true)
            instrumentation.uiAutomation.injectInputEvent(up, true)
        } finally {
            down.recycle()
            up.recycle()
        }
        instrumentation.waitForIdleSync()
    }

    private fun videoSource(
        id: String = "source",
        name: String = "sample.mp4",
    ): NleMediaSource = NleMediaSource(
        id = id,
        name = name,
        uri = "file:///$name",
        mime = "video/mp4",
        durationMs = 10_000L,
        width = 320,
        height = 180,
        hasVideo = true,
        hasAudio = false,
    )

    private fun videoState(
        playheadMs: Long = 1_000L,
        selected: Boolean = true,
        transform: NleTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
        keyframes: List<NleClipKeyframe> = emptyList(),
    ): MediaTrimEditorState {
        val source = videoSource()
        val base = nleProjectForSource(source)
        val clip = base.clips.single().copy(
            videoTransform = transform,
            keyframes = keyframes,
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

    private fun multiVideoState(
        selectedTransform: NleTransform = NleTransform(x = 0.2f, y = 0.2f, width = 0.5f, height = 0.5f),
        otherTransform: NleTransform = NleTransform(x = 0.6f, y = 0.3f, width = 0.3f, height = 0.4f),
        otherActive: Boolean = true,
        selectedKeyframes: List<NleClipKeyframe> = emptyList(),
        canvasItems: List<MediaCanvasItem> = emptyList(),
        playheadMs: Long = 1_000L,
    ): MediaTrimEditorState {
        val sourceA = videoSource(id = "source-a", name = "a.mp4")
        val sourceB = videoSource(id = "source-b", name = "b.mp4")
        val videoTrack = NleTrack(id = "track-video", type = NleTrackType.VIDEO, name = "Video 1")
        val videoTrack2 = NleTrack(id = "track-video-2", type = NleTrackType.VIDEO, name = "Video 2")
        val selectedClip = NleClip(
            id = "clip-a",
            sourceId = sourceA.id,
            trackId = videoTrack.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 10_000L,
            videoEnabled = true,
            videoTransform = selectedTransform,
            keyframes = selectedKeyframes,
        )
        val otherClip = NleClip(
            id = "clip-b",
            sourceId = sourceB.id,
            trackId = videoTrack2.id,
            timelineStartMs = if (otherActive) 0L else 5_000L,
            sourceStartMs = 0L,
            sourceEndMs = 10_000L,
            videoEnabled = true,
            videoTransform = otherTransform,
        )
        val project = NleProject(
            sources = listOf(sourceA, sourceB),
            tracks = listOf(videoTrack, videoTrack2),
            clips = listOf(selectedClip, otherClip),
            canvasItems = canvasItems,
            width = 320,
            height = 180,
        )
        return MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf(selectedClip.id),
            selectedTrackId = videoTrack.id,
            playheadTimelineMs = playheadMs,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
            canvasItems = canvasItems,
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

    private companion object {
        const val TEST_BOX_DP = 240f
        val TEST_BOX_SIZE = 240.dp
    }
}
