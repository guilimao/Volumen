package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasType
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.NleCanvasKeyframe
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleClipKeyframe
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleTimeline
import dev.volumen.android.ui.library.NleTimelineActions
import dev.volumen.android.ui.library.NleTimelineRestore
import dev.volumen.android.ui.library.NleTransform
import dev.volumen.android.ui.library.NleEditorMode
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.nleProjectForSource
import dev.volumen.android.ui.library.nleProjectForSourceWithAudio
import kotlin.math.abs
import kotlin.math.roundToLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NleTimelineUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun rulerTapSeeksToTimelinePosition() {
        var soughtMs = -1L
        setTimeline(
            onSeek = { soughtMs = it },
            pixelsPerMs = 0.2f,
            useUnitDensity = true,
        )

        val ruler = compose.onNodeWithTag("nle-ruler").getUnclippedBoundsInRoot()
        compose.onNodeWithTag("nle-ruler").performTouchInput { click(center) }

        // The virtualized ruler spans the viewport, so its center maps to the middle of the
        // visible range regardless of device orientation.
        compose.runOnIdle {
            val expectedMs = (ruler.width.value / 2f / 0.2f).roundToLong()
            assertTrue(
                "Unexpected seek: $soughtMs (expected around $expectedMs)",
                abs(soughtMs - expectedMs) <= 250L,
            )
        }
    }

    @Test
    fun clipBodySwipeCommitsMove() {
        var movedId: String? = null
        var movedDeltaMs = -1L
        setTimeline(onMoveClips = { _, primary, deltaMs, _ ->
            movedId = primary
            movedDeltaMs = deltaMs
        })

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(80f, 0f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals("clip-source", movedId)
            assertTrue("Unexpected move: $movedDeltaMs", movedDeltaMs > 0)
        }
    }

    @Test
    fun clipBodySwipeTracksPointerWithoutOscillating() {
        var movedDeltaMs = -1L
        setTimeline(
            pixelsPerMs = 0.02f,
            useUnitDensity = true,
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(80f, 0f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            // 80 px at 0.02 px/ms (unit density) must move the clip by 4000 ms. A moving
            // pointer-input node used to feed the block's own displacement back into the
            // gesture delta and leave the clip alternating around the finger.
            val expectedMs = 80f / 0.02f
            assertTrue(
                "Expected about ${expectedMs.toLong()} ms, got $movedDeltaMs",
                abs(movedDeltaMs - expectedMs) <= 10f,
            )
        }
    }

    @Test
    fun snappingDoesNotSnapClipBackToItsOwnEdges() {
        val pixelsPerMs = 0.02f
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            snappingEnabled = true,
            pixelsPerMs = pixelsPerMs,
            playheadMs = 9_000L,
            // Start away from timeline start 0: the clip's own 3000/13000 edges are the only
            // candidates near the pointer (0 and the playhead are both far away).
            clips = listOf(nleClip("clip-source", 3_000L, 10_000L)),
            selectedClipIds = setOf("clip-source"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )
        val density = compose.density.density
        // 6.5 dp is past the drag-start slop (5.2 dp) but inside the 8 dp snap radius. The
        // clip's own edges must not capture it.
        val dragPx = 6.5f * density
        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            down(center)
            moveBy(Offset(dragPx, 0f))
            up()
        }
        compose.waitForIdle()
        val expectedMs = (dragPx / (density * pixelsPerMs)).roundToLong()
        compose.runOnIdle {
            assertTrue(
                "Clip snapped back to its own edge: expected ~$expectedMs ms, got $movedDeltaMs",
                abs(movedDeltaMs - expectedMs) <= 5L,
            )
        }
    }

    @Test
    fun draggingClipButtsItsStartAgainstPreviousClipEnd() {
        val pixelsPerMs = 0.02f
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            snappingEnabled = true,
            pixelsPerMs = pixelsPerMs,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 7_000L, 3_000L),
            ),
            selectedClipIds = setOf("clip-b"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )
        val pxPerMs = pixelsPerMs * compose.density.density
        // Raw start 4050 -> 50 ms from clip-a's end, well inside the 400 ms threshold.
        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput {
            down(center)
            moveBy(Offset((4_050L - 7_000L) * pxPerMs, 0f))
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            // Snapped start is 4000; the committed move delta is 4000 - 7000.
            assertEquals(-3_000L, movedDeltaMs)
        }
    }

    @Test
    fun draggingClipButtsItsEndAgainstNextClipStart() {
        val pixelsPerMs = 0.02f
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            snappingEnabled = true,
            pixelsPerMs = pixelsPerMs,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 7_000L, 3_000L),
                nleClip("clip-c", 13_000L, 3_000L),
            ),
            selectedClipIds = setOf("clip-b"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )
        val pxPerMs = pixelsPerMs * compose.density.density
        // Raw end 12950 -> 50 ms from clip-c's start, well inside the 400 ms threshold.
        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput {
            down(center)
            moveBy(Offset((12_950L - 10_000L) * pxPerMs, 0f))
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            // Snapped end is 13000; the committed move delta is 13000 - 10000.
            assertEquals(3_000L, movedDeltaMs)
        }
    }

    @Test
    fun draggingNearCloseCandidatesKeepsTheSnapLockStable() {
        val pixelsPerMs = 0.02f
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            snappingEnabled = true,
            pixelsPerMs = pixelsPerMs,
            twoVideoTracks = true,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 7_000L, 3_000L),
                nleClip("clip-c", 4_020L, 1_000L, trackId = "track-video-2"),
            ),
            selectedClipIds = setOf("clip-b"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )
        val pxPerMs = pixelsPerMs * compose.density.density
        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput {
            down(center)
            // First contact at raw start 4180 locks clip-c's start at 4020 (160 ms away,
            // closer than clip-a's end at 4000). Then move to 4005, which is closer to 4000.
            moveBy(Offset((4_180L - 7_000L) * pxPerMs, 0f))
            moveBy(Offset((4_005L - 4_180L) * pxPerMs, 0f))
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            // Hysteresis keeps the first lock at 4020 instead of alternating to 4000.
            assertEquals(-2_980L, movedDeltaMs)
        }
    }

    @Test
    fun draggingClipNearTheEdgeAutoScrollsTheTimeline() {
        val pixelsPerMs = 0.2f
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            pixelsPerMs = pixelsPerMs,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 1_000L, 1_000L),
            ),
            selectedClipIds = setOf("clip-b"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )

        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput {
            down(center)
            // 50 px puts the pointer inside the 48 dp auto-scroll edge on the right.
            moveBy(Offset(50f, 0f))
        }
        // Hold the pointer there and advance frames so the auto-scroll loop runs.
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput { up() }
        compose.waitForIdle()

        compose.runOnIdle {
            // Without auto-scroll, 50 px would only move the clip about 95 ms.
            assertTrue(
                "Expected auto-scroll to extend the move, got $movedDeltaMs ms",
                movedDeltaMs > 200L,
            )
        }
    }

    @Test
    fun clipTapCallsSelectionToggle() {
        var toggledId: String? = null
        setTimeline(onSelectClip = { toggledId = it })

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput { click() }

        compose.runOnIdle { assertEquals("clip-source", toggledId) }
    }

    @Test
    fun clipLongPressOpensSelectionMenu() {
        setTimeline()

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }

        compose.onNodeWithText("已选 1 项").assertExists()
        compose.onNodeWithText("复制").assertExists()
        compose.onNodeWithText("时长调整…").assertExists()
    }

    @Test
    fun trackLongPressOpensTrackMenu() {
        setTimeline()

        compose.onNodeWithTag("nle-track-track-video").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }

        compose.onNodeWithText("新增视频轨").assertExists()
        compose.onNodeWithText("重命名轨道").assertExists()
    }

    @Test
    fun playheadHandleCenterMatchesTimelinePosition() {
        setTimeline(
            playheadMs = 5_000L,
            pixelsPerMs = 0.02f,
            useUnitDensity = true,
        )

        val ruler = compose.onNodeWithTag("nle-ruler").getUnclippedBoundsInRoot()
        val playhead = compose.onNodeWithTag("nle-playhead").getUnclippedBoundsInRoot()
        val expectedCenter = ruler.left + (5_000f * 0.02f).dp
        val actualCenter = playhead.left + playhead.width / 2

        assertTrue(
            "Playhead center was $actualCenter, expected $expectedCenter",
            abs((actualCenter - expectedCenter).value) < 2f,
        )
    }

    @Test
    fun playheadLineSpansAllTracks() {
        setTimeline(pixelsPerMs = 0.02f, twoVideoTracks = true)

        val playhead = compose.onNodeWithTag("nle-playhead").getUnclippedBoundsInRoot()

        // Regression guard: fillMaxHeight inside the vertically scrolling row collapsed the
        // playhead/guide line to the handle height, making the guide invisible outside drags.
        assertTrue("Playhead height was ${playhead.height}", playhead.height >= 120.dp)
    }

    @Test
    fun restoringTimelineCenterPutsThatTimeAtTheViewportCenter() {
        var reportedCenterMs = -1L
        setTimeline(
            pixelsPerMs = 0.1f,
            initialCenterMs = 5_000L,
            restoreCenter = true,
            onCenterChanged = { reportedCenterMs = it },
        )

        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(
                "Restored center was $reportedCenterMs",
                reportedCenterMs in 4_500L..5_500L,
            )
        }
    }

    @Test
    fun unselectedClipHasNoTrimHandles() {
        setTimeline(selectedClipIds = emptySet(), pixelsPerMs = 0.02f)
        compose.onNodeWithTag("nle-clip-trim-start-clip-source").assertDoesNotExist()
        compose.onNodeWithTag("nle-clip-trim-end-clip-source").assertDoesNotExist()
    }

    @Test
    fun selectedClipShowsBothTrimHandlesWhenEdgesAreVisible() {
        setTimeline(selectedClipIds = setOf("clip-source"), pixelsPerMs = 0.02f)
        compose.onNodeWithTag("nle-clip-trim-start-clip-source").assertExists()
        compose.onNodeWithTag("nle-clip-trim-end-clip-source").assertExists()
    }

    @Test
    fun tappingASelectedClipHandleStillTogglesSelection() {
        var toggledId: String? = null
        setTimeline(
            onSelectClip = { toggledId = it },
            selectedClipIds = setOf("clip-source"),
            pixelsPerMs = 0.02f,
        )

        compose.onNodeWithTag("nle-clip-trim-start-clip-source").performTouchInput { click() }

        compose.runOnIdle { assertEquals("clip-source", toggledId) }
    }

    @Test
    fun longPressingASelectedClipHandleStillOpensMenu() {
        setTimeline(selectedClipIds = setOf("clip-source"), pixelsPerMs = 0.02f)

        compose.onNodeWithTag("nle-clip-trim-start-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }

        compose.onNodeWithText("已选 1 项").assertExists()
        compose.onNodeWithText("复制").assertExists()
    }

    @Test
    fun verticalDragFromClipEdgeMovesToAnotherTrack() {
        var movedId: String? = null
        var targetTrackId: String? = null
        setTimeline(
            twoVideoTracks = true,
            onMoveClips = { _, primary, _, target ->
                movedId = primary
                targetTrackId = target
            },
        )

        compose.onNodeWithTag("nle-clip-trim-start-clip-source").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(0f, 200f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals("clip-source", movedId)
            assertEquals("track-video-2", targetTrackId)
        }
    }

    @Test
    fun zoomingKeepsPlayheadStableInTheViewport() {
        val source = NleMediaSource(
            id = "source",
            name = "sample.mp4",
            uri = "file:///sample.mp4",
            mime = "video/mp4",
            durationMs = 10_000,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = false,
        )
        val project = nleProjectForSource(source)
        val state = MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf(project.clips.single().id),
            playheadTimelineMs = 400L,
            width = 320,
            height = 180,
        )
        val pixelsPerMs = mutableStateOf(0.5f)
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    NleTimeline(
                        state = state,
                        enabled = true,
                        snappingEnabled = false,
                        pixelsPerMs = pixelsPerMs.value,
                        actions = NleTimelineActions(),
                        restore = NleTimelineRestore(),
                    )
                }
            }
        }

        val before = compose.onNodeWithTag("nle-playhead").getUnclippedBoundsInRoot()
            .let { it.left + it.width / 2 }
        compose.runOnIdle { pixelsPerMs.value = 0.8f }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("nle-playhead").getUnclippedBoundsInRoot()
            .let { it.left + it.width / 2 }

        assertTrue(
            "Playhead moved from $before to $after while zooming",
            abs((after - before).value) < 1.5f,
        )
    }

    @Test
    fun timelineWheelPansFromAnyPointOnTheBar() {
        var centerMs = -1L
        setTimeline(
            pixelsPerMs = 0.2f,
            onCenterChanged = { centerMs = it },
        )
        compose.waitForIdle()
        val initialCenter = centerMs
        assertTrue("Expected a scrollable timeline, center was $initialCenter", initialCenter > 0L)

        compose.onNodeWithTag("nle-timeline-wheel").performTouchInput {
            swipe(
                start = Offset(width * 0.2f, center.y),
                end = Offset(width * 0.2f - 120f, center.y),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()

        compose.runOnIdle {
            assertTrue(
                "Wheel drag should advance the timeline: $initialCenter -> $centerMs",
                centerMs > initialCenter + 100L,
            )
        }
    }

    @Test
    fun timelineWheelIsThinAndHasNoCenterLabel() {
        setTimeline(pixelsPerMs = 0.2f)
        compose.waitForIdle()
        val wheel = compose.onNodeWithTag("nle-timeline-wheel")
        val height = wheel.getUnclippedBoundsInRoot().height
        assertTrue("Timeline wheel should be thinner than the old bar, was $height", height <= 22.dp)
        assertTrue("Timeline wheel should keep a usable drag strip, was $height", height >= 16.dp)
        wheel.assertContentDescriptionEquals("时间轴滚轮")
        wheel.assertTextEquals()
        compose.onNodeWithText("滑动时间轴").assertDoesNotExist()
        compose.onNodeWithText("时间轴已适配").assertDoesNotExist()
    }

    @Test
    fun timelineWheelPansWhenDraggedFromTheFarRight() {
        var centerMs = -1L
        setTimeline(
            pixelsPerMs = 0.2f,
            onCenterChanged = { centerMs = it },
        )
        compose.waitForIdle()
        val initialCenter = centerMs
        assertTrue("Expected a scrollable timeline, center was $initialCenter", initialCenter > 0L)

        compose.onNodeWithTag("nle-timeline-wheel").performTouchInput {
            swipe(
                start = Offset(width - 6f, center.y),
                end = Offset(width - 126f, center.y),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()

        compose.runOnIdle {
            assertTrue(
                "Wheel drag from the far right should advance the timeline: $initialCenter -> $centerMs",
                centerMs > initialCenter + 100L,
            )
        }
    }

    @Test
    fun canvasHeaderSelectsCanvasTrack() {
        var selectedTrack: String? = null
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            onSelectTrack = { selectedTrack = it },
        )

        compose.onNodeWithTag("nle-track-track-canvas").performTouchInput { click() }

        compose.runOnIdle { assertEquals("track-canvas", selectedTrack) }
    }

    @Test
    fun videoTrackHeaderStaysSelectableInCanvasMode() {
        var selectedTrack: String? = null
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            onSelectTrack = { selectedTrack = it },
        )

        compose.onNodeWithTag("nle-track-track-video").performTouchInput { click() }

        compose.runOnIdle { assertEquals("track-video", selectedTrack) }
    }

    @Test
    fun canvasModeShowsZoomControlsAndIsolatesClips() {
        var clipSelected: String? = null
        var canvasSelected: String? = null
        var soughtMs = -1L
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("text-1", MediaCanvasType.TEXT, 1_000L, 4_000L)),
            onSelectClip = { clipSelected = it },
            onSelectCanvasItem = { canvasSelected = it },
            onSeek = { soughtMs = it },
        )

        compose.onNodeWithTag("nle-canvas-zoom").assertExists()
        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput { click() }
        compose.onNodeWithTag("nle-canvas-text-1").performTouchInput { click() }

        compose.runOnIdle {
            assertEquals(null, clipSelected)
            assertEquals("text-1", canvasSelected)
            assertEquals(1_000L, soughtMs)
        }
    }

    @Test
    fun overlappingCanvasItemsRenderSeparateTracks() {
        setCanvasTimeline(
            canvasTracks = listOf(
                NleTrack("track-canvas-1", NleTrackType.CANVAS, "画布"),
                NleTrack("track-canvas-2", NleTrackType.CANVAS, "画布 2"),
            ),
            canvasItems = listOf(
                canvasItem(
                    "first",
                    MediaCanvasType.RECTANGLE,
                    0L,
                    4_000L,
                    trackId = "track-canvas-1",
                ),
                canvasItem(
                    "second",
                    MediaCanvasType.ELLIPSE,
                    1_000L,
                    5_000L,
                    trackId = "track-canvas-2",
                ),
            ),
        )

        compose.onNodeWithTag("nle-track-track-canvas-1").assertExists()
        compose.onNodeWithTag("nle-track-track-canvas-2").assertExists()
        compose.onNodeWithTag("nle-canvas-row-track-canvas-1").assertExists()
        compose.onNodeWithTag("nle-canvas-row-track-canvas-2").assertExists()
        compose.onNodeWithText("画布 2").assertExists()
    }

    @Test
    fun emptyCanvasTrackStillRendersAndIsNotRemovedAutomatically() {
        setCanvasTimeline(canvasItems = emptyList())

        compose.onNodeWithTag("nle-track-track-canvas").assertExists()
        compose.onNodeWithTag("nle-canvas-row-track-canvas").assertExists()
    }

    @Test
    fun canvasTrackMenuOffersAddMuteHideRenameAndDelete() {
        var added = false
        var mutedTrack: String? = null
        var hiddenTrack: String? = null
        var renamedTrack: String? = null
        var deletedTrack: String? = null
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            onAddCanvasTrack = { added = true },
            onToggleTrackMuted = { mutedTrack = it },
            onToggleTrackHidden = { hiddenTrack = it },
            onRequestRenameTrack = { renamedTrack = it },
            onRequestDeleteTrack = { deletedTrack = it },
        )
        fun openCanvasTrackMenu() {
            compose.onNodeWithTag("nle-track-track-canvas").performTouchInput {
                swipe(start = center, end = center, durationMillis = 800)
            }
            compose.waitForIdle()
        }

        openCanvasTrackMenu()
        compose.onNodeWithText("新增画布轨").assertExists().performClick()
        openCanvasTrackMenu()
        compose.onNodeWithText("静音轨道").assertExists().performClick()
        openCanvasTrackMenu()
        compose.onNodeWithText("隐藏轨道").assertExists().performClick()
        openCanvasTrackMenu()
        compose.onNodeWithText("重命名轨道").assertExists().performClick()
        openCanvasTrackMenu()
        // Deleting the last canvas track is allowed; empty tracks are never auto-deleted.
        compose.onNodeWithText("删除轨道").assertIsEnabled().performClick()

        compose.runOnIdle {
            assertTrue("新增画布轨 should call the add action", added)
            assertEquals("track-canvas", mutedTrack)
            assertEquals("track-canvas", hiddenTrack)
            assertEquals("track-canvas", renamedTrack)
            assertEquals("track-canvas", deletedTrack)
        }
    }

    @Test
    fun videoTrackMenuOffersAddingACanvasTrack() {
        var added = false
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            onAddCanvasTrack = { added = true },
        )

        compose.onNodeWithTag("nle-track-track-video").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("新增画布轨").assertExists().performClick()

        compose.runOnIdle { assertTrue(added) }
    }

    @Test
    fun clipKeyframesRenderMarkerOverlay() {
        setTimeline(
            pixelsPerMs = 0.02f,
            clips = listOf(
                nleClip(
                    id = "clip-k",
                    startMs = 0L,
                    durationMs = 4_000L,
                    keyframes = listOf(
                        NleClipKeyframe(500L, NleTransform()),
                        NleClipKeyframe(2_000L, NleTransform()),
                    ),
                ),
            ),
            selectedClipIds = setOf("clip-k"),
        )

        compose.onNodeWithTag("nle-clip-keyframes-clip-k").assertExists()
    }

    @Test
    fun canvasKeyframesRenderMarkerOverlay() {
        setCanvasTimeline(
            canvasItems = listOf(
                canvasItem(
                    id = "rect",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 1_000L,
                    endMs = 4_000L,
                    keyframes = listOf(NleCanvasKeyframe(500L, NleTransform())),
                ),
            ),
        )

        compose.onNodeWithTag("nle-canvas-keyframes-rect").assertExists()
    }

    @Test
    fun unlinkMenuIsDisabledForUnlinkedSelection() {
        setTimeline(selectedClipIds = setOf("clip-source"), pixelsPerMs = 0.02f)

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }

        compose.onNodeWithText("取消链接").assertIsNotEnabled()
    }

    @Test
    fun unlinkMenuIsEnabledForLinkedGroup() {
        setTimeline(
            pixelsPerMs = 0.02f,
            withAudioTrack = true,
            clips = listOf(
                nleClip(
                    "clip-v",
                    0L,
                    4_000L,
                    trackId = "track-video",
                    linkGroupId = "link-1",
                ),
                nleClip(
                    "clip-a",
                    0L,
                    4_000L,
                    trackId = "track-audio",
                    audio = true,
                    linkGroupId = "link-1",
                ),
            ),
            selectedClipIds = setOf("clip-v"),
        )

        compose.onNodeWithTag("nle-clip-clip-v").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }

        compose.onNodeWithText("取消链接").assertIsEnabled()
    }

    @Test
    fun canvasItemSwipeMovesItsStartTime() {
        var movedId: String? = null
        var movedStartMs = -1L
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            onMoveCanvasItem = { id, startMs ->
                movedId = id
                movedStartMs = startMs
            },
        )

        compose.onNodeWithTag("nle-canvas-rect").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(80f, 0f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals("rect", movedId)
            assertTrue("Expected a later start, got $movedStartMs", movedStartMs > 1_000L)
        }
    }

    @Test
    fun canvasTrimHandleResizesStartAndEnd() {
        var trimmedStartId: String? = null
        var trimmedEndId: String? = null
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            selectedCanvasItemId = "rect",
            onTrimCanvasItemStart = { id, _ -> trimmedStartId = id },
            onTrimCanvasItemEnd = { id, _ -> trimmedEndId = id },
        )

        compose.onNodeWithTag("nle-canvas-trim-start-rect").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(40f, 0f),
                durationMillis = 300,
            )
        }
        compose.onNodeWithTag("nle-canvas-trim-end-rect").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(-40f, 0f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals("rect", trimmedStartId)
            assertEquals("rect", trimmedEndId)
        }
    }

    @Test
    fun canvasLongPressOpensMenuAndRequestsCards() {
        var requestedDurationId: String? = null
        var requestedStyleId: String? = null
        var requestedTextId: String? = null
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("text-1", MediaCanvasType.TEXT, 1_000L, 4_000L)),
            onRequestCanvasDurationPanel = { requestedDurationId = it },
            onRequestCanvasStylePanel = { requestedStyleId = it },
            onRequestCanvasTextEdit = { requestedTextId = it },
        )

        compose.onNodeWithTag("nle-canvas-text-1").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("精确调整时长").assertExists()
        compose.onNodeWithText("编辑文字").assertExists()
        compose.onNodeWithText("调整样式").assertExists()
        compose.onNodeWithText("删除").assertExists()
        compose.onNodeWithText("精确调整时长").performClick()

        compose.runOnIdle {
            assertEquals("text-1", requestedDurationId)
            assertEquals(null, requestedStyleId)
            assertEquals(null, requestedTextId)
        }
    }

    @Test
    fun draggingClipMovesTheRealBlockWithTheFingerAndShowsNoGhost() {
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            pixelsPerMs = 0.2f,
            useUnitDensity = true,
            snappingEnabled = false,
            clips = listOf(
                nleClip(
                    "clip-source",
                    startMs = 1_000L,
                    durationMs = 2_000L,
                    keyframes = listOf(NleClipKeyframe(500L, NleTransform())),
                ),
            ),
            selectedClipIds = setOf("clip-source"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )
        compose.waitForIdle()
        val contentLeft = compose.onNodeWithTag("nle-timeline-pinch").getUnclippedBoundsInRoot().left
        val before = compose.onNodeWithTag("nle-clip-clip-source").getUnclippedBoundsInRoot()

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            down(center)
            moveBy(Offset(100f, 0f))
        }
        compose.waitForIdle()

        compose.onNodeWithTag("nle-drag-ghost").assertDoesNotExist()
        val during = compose.onNodeWithTag("nle-clip-clip-source").getUnclippedBoundsInRoot()
        // The real clip block follows the finger 1:1; there is no clamped proxy overlay.
        val shift = (during.left - before.left).value
        assertTrue("Clip block should follow the pointer by 100 px, shifted $shift", abs(shift - 100f) <= 3f)
        assertTrue("Dragged block should stay in the content viewport", during.left >= contentLeft)
        // The dragged block keeps normal rendering: trim handles, keyframe markers and length text.
        compose.onNodeWithTag("nle-clip-trim-start-clip-source").assertExists()
        compose.onNodeWithTag("nle-clip-trim-end-clip-source").assertExists()
        compose.onNodeWithTag("nle-clip-keyframes-clip-source").assertExists()
        compose.onNodeWithText("00:02.0 · 1×").assertExists()

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput { up() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(500L, movedDeltaMs) }
    }

    @Test
    fun crossTrackDragHighlightsTargetTrackAndDropsOnThatTrack() {
        var movedTargetTrack: String? = null
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            twoVideoTracks = true,
            snappingEnabled = false,
            onMoveClips = { _, _, deltaMs, target ->
                movedDeltaMs = deltaMs
                movedTargetTrack = target
            },
        )
        compose.waitForIdle()
        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            down(center)
            moveBy(Offset(0f, 200f))
        }
        compose.waitForIdle()

        compose.onNodeWithTag("nle-drag-ghost").assertDoesNotExist()
        // The target row is highlighted while the real block stays on its source row.
        compose.onNodeWithTag("nle-track-drop-target").assertExists()
        compose.onNodeWithTag("nle-clip-clip-source").assertExists()
        compose.onNodeWithTag("nle-track-row-track-video").assertExists()
        compose.onNodeWithTag("nle-track-row-track-video-2").assertDoesNotExist()

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput { up() }
        compose.waitForIdle()

        compose.onNodeWithTag("nle-track-drop-target").assertDoesNotExist()
        compose.onNodeWithTag("nle-track-row-track-video-2").assertExists()
        compose.runOnIdle {
            assertEquals("track-video-2", movedTargetTrack)
            assertEquals(0L, movedDeltaMs)
        }
    }

    @Test
    fun draggingClipShowsSnapGuideAtSnappedTarget() {
        var movedDeltaMs = Long.MIN_VALUE
        setTimeline(
            pixelsPerMs = 0.02f,
            useUnitDensity = true,
            snappingEnabled = true,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 7_000L, 3_000L),
            ),
            selectedClipIds = setOf("clip-b"),
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
        )
        compose.waitForIdle()
        val contentLeft = compose.onNodeWithTag("nle-timeline-pinch").getUnclippedBoundsInRoot().left
        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput {
            down(center)
            // Raw start 4050 -> 50 ms from clip-a's end, well inside the 400 ms snap radius.
            moveBy(Offset((4_050L - 7_000L) * 0.02f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-drag-guide").assertExists()
        val duringLeft = (
            compose.onNodeWithTag("nle-clip-clip-b").getUnclippedBoundsInRoot().left -
                contentLeft
            ).value
        assertTrue(
            "Snapped block should align with clip-a's end at 80 px, got $duringLeft",
            abs(duringLeft - 80f) <= 2f,
        )
        compose.onNodeWithTag("nle-clip-clip-b").performTouchInput { up() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(-3_000L, movedDeltaMs) }
    }

    @Test
    fun playheadDragSnapsToClipEndpointAndShowsGuide() {
        var soughtMs = -1L
        setTimeline(
            playheadMs = 1_000L,
            pixelsPerMs = 0.2f,
            useUnitDensity = true,
            snappingEnabled = true,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 7_000L, 3_000L),
            ),
            onSeek = { soughtMs = it },
        )
        compose.waitForIdle()
        compose.onNodeWithTag("nle-playhead-handle").performTouchInput {
            down(center)
            // Raw playhead 4020 -> 20 ms from clip-a's end, inside the 40 ms snap radius.
            moveBy(Offset(604f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-drag-guide").assertExists()
        compose.runOnIdle { assertEquals(4_000L, soughtMs) }

        compose.onNodeWithTag("nle-playhead-handle").performTouchInput { up() }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-drag-guide").assertDoesNotExist()
        compose.runOnIdle { assertEquals(4_000L, soughtMs) }
    }

    @Test
    fun trimmingClipStartSnapsToPreviousClipEnd() {
        var trimmedStartMs = -1L
        setTimeline(
            pixelsPerMs = 0.05f,
            useUnitDensity = true,
            snappingEnabled = true,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-b", 7_000L, 3_000L),
            ),
            selectedClipIds = setOf("clip-b"),
            onTrimClipStart = { _, startMs -> trimmedStartMs = startMs },
        )
        compose.waitForIdle()
        compose.onNodeWithTag("nle-clip-trim-start-clip-b").performTouchInput {
            down(center)
            // Raw start 4050 -> 50 ms from clip-a's end, inside the 160 ms snap radius.
            moveBy(Offset((4_050L - 7_000L) * 0.05f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-clip-trim-start-clip-b").performTouchInput { up() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(4_000L, trimmedStartMs) }
    }

    @Test
    fun playheadDragSnapsToTimelineStart() {
        var soughtMs = -1L
        setTimeline(
            playheadMs = 1_000L,
            pixelsPerMs = 0.2f,
            useUnitDensity = true,
            snappingEnabled = true,
            onSeek = { soughtMs = it },
        )
        compose.waitForIdle()
        compose.onNodeWithTag("nle-playhead-handle").performTouchInput {
            down(center)
            // Raw playhead 20 -> 20 ms from timeline start 0.
            moveBy(Offset(-196f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nle-drag-guide").assertExists()
        compose.runOnIdle { assertEquals(0L, soughtMs) }
        compose.onNodeWithTag("nle-playhead-handle").performTouchInput { up() }
        compose.waitForIdle()
    }

    @Test
    fun playheadDragSnapsToAudioClipEndpoint() {
        var soughtMs = -1L
        setTimeline(
            playheadMs = 1_000L,
            pixelsPerMs = 0.2f,
            useUnitDensity = true,
            snappingEnabled = true,
            withAudioTrack = true,
            clips = listOf(
                nleClip("clip-v", 0L, 2_000L, trackId = "track-video"),
                nleClip("clip-a", 5_000L, 2_000L, trackId = "track-audio", audio = true),
            ),
            onSeek = { soughtMs = it },
        )
        compose.waitForIdle()
        compose.onNodeWithTag("nle-playhead-handle").performTouchInput {
            down(center)
            // Raw playhead 5020 -> 20 ms from the audio clip's start.
            moveBy(Offset((5_020L - 1_000L) * 0.2f, 0f))
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(5_000L, soughtMs) }
        compose.onNodeWithTag("nle-playhead-handle").performTouchInput { up() }
        compose.waitForIdle()
    }

    @Test
    fun playheadDragKeepsTheSnapLockAcrossJitter() {
        var soughtMs = -1L
        setTimeline(
            playheadMs = 1_000L,
            pixelsPerMs = 0.2f,
            useUnitDensity = true,
            snappingEnabled = true,
            twoVideoTracks = true,
            clips = listOf(
                nleClip("clip-a", 0L, 4_000L),
                nleClip("clip-c", 4_020L, 1_000L, trackId = "track-video-2"),
            ),
            onSeek = { soughtMs = it },
        )
        compose.waitForIdle()
        compose.onNodeWithTag("nle-playhead-handle").performTouchInput {
            down(center)
            // Raw 4015 locks onto 4020 (5 ms away, closer than clip-a's end at 4000).
            moveBy(Offset((4_015L - 1_000L) * 0.2f, 0f))
            // Raw 4005 is closer to 4000, but the sticky lock keeps 4020.
            moveBy(Offset((4_005L - 4_015L) * 0.2f, 0f))
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(4_020L, soughtMs) }
    }

    @Test
    fun pinchingTimelineZoomsAroundThePinchCentroid() {
        val zoomChanges = mutableListOf<Float>()
        var selectedClip: String? = null
        var movedDeltaMs: Long? = null
        var clearedSelection = false
        var soughtMs = -1L
        setTimeline(
            pixelsPerMs = 0.2f,
            zoomMin = 0.05f,
            zoomMax = 0.8f,
            useUnitDensity = true,
            clips = listOf(nleClip("clip-source", 1_000L, 3_000L)),
            selectedClipIds = setOf("clip-source"),
            onZoomChange = { zoomChanges += it },
            onSelectClip = { selectedClip = it },
            onSelectClipGroup = { selectedClip = it },
            onClearClipSelection = { clearedSelection = true },
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
            onSeek = { soughtMs = it },
        )
        compose.waitForIdle()
        val content = compose.onNodeWithTag("nle-timeline-pinch").getUnclippedBoundsInRoot()
        val centroidX = content.width.value * 0.3f
        compose.onNodeWithTag("nle-timeline-pinch").performTouchInput {
            pinch(
                start0 = Offset(centroidX - 80f, 56f),
                end0 = Offset(centroidX - 240f, 56f),
                start1 = Offset(centroidX + 80f, 56f),
                end1 = Offset(centroidX + 240f, 56f),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()

        assertTrue("Expected continuous zoom changes, got $zoomChanges", zoomChanges.size >= 2)
        val actualZoom = zoomChanges.last()
        assertTrue("Pinch should zoom in: $zoomChanges", actualZoom > 0.2f)
        assertTrue("Zoom must stay in range: $actualZoom", actualZoom <= 0.8f)
        // The content time under the pinch centroid must stay under the centroid.
        val anchorMs = centroidX / 0.2f
        val maxScroll = (10_000f * actualZoom - content.width.value).coerceAtLeast(0f)
        val expectedScroll = (anchorMs * actualZoom - centroidX).coerceIn(0f, maxScroll)
        val expectedClipLeft = 1_000f * actualZoom - expectedScroll
        val clipAfter = compose.onNodeWithTag("nle-clip-clip-source").getUnclippedBoundsInRoot()
        val actualClipLeft = (clipAfter.left - content.left).value
        assertTrue(
            "Clip left should stay anchored to the centroid: expected $expectedClipLeft, " +
                "got $actualClipLeft",
            abs(actualClipLeft - expectedClipLeft) <= 8f,
        )
        compose.runOnIdle {
            assertEquals(null, selectedClip)
            assertEquals(null, movedDeltaMs)
            assertEquals(false, clearedSelection)
            assertEquals(-1L, soughtMs)
        }
    }

    @Test
    fun pinchingEmptyTrackBackgroundZoomsWithoutClearingSelection() {
        val zoomChanges = mutableListOf<Float>()
        var selectedClip: String? = null
        var movedDeltaMs: Long? = null
        var clearedSelection = false
        var soughtMs = -1L
        setTimeline(
            pixelsPerMs = 0.2f,
            zoomMin = 0.05f,
            zoomMax = 0.8f,
            useUnitDensity = true,
            clips = listOf(nleClip("clip-source", 2_500L, 500L)),
            selectedClipIds = setOf("clip-source"),
            onZoomChange = { zoomChanges += it },
            onSelectClip = { selectedClip = it },
            onSelectClipGroup = { selectedClip = it },
            onClearClipSelection = { clearedSelection = true },
            onMoveClips = { _, _, deltaMs, _ -> movedDeltaMs = deltaMs },
            onSeek = { soughtMs = it },
        )
        compose.waitForIdle()
        val content = compose.onNodeWithTag("nle-timeline-pinch").getUnclippedBoundsInRoot()
        val centroidX = content.width.value * 0.3f
        compose.onNodeWithTag("nle-timeline-pinch").performTouchInput {
            pinch(
                start0 = Offset(centroidX - 60f, 56f),
                end0 = Offset(centroidX - 30f, 56f),
                start1 = Offset(centroidX + 60f, 56f),
                end1 = Offset(centroidX + 30f, 56f),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()

        assertTrue("Expected continuous zoom changes, got $zoomChanges", zoomChanges.size >= 2)
        val actualZoom = zoomChanges.last()
        assertTrue("Pinch should zoom out: $zoomChanges", actualZoom < 0.2f)
        assertTrue("Zoom must stay in range: $actualZoom", actualZoom >= 0.05f)
        val anchorMs = centroidX / 0.2f
        val maxScroll = (10_000f * actualZoom - content.width.value).coerceAtLeast(0f)
        val expectedScroll = (anchorMs * actualZoom - centroidX).coerceIn(0f, maxScroll)
        val expectedClipLeft = 2_500f * actualZoom - expectedScroll
        val clipAfter = compose.onNodeWithTag("nle-clip-clip-source").getUnclippedBoundsInRoot()
        val actualClipLeft = (clipAfter.left - content.left).value
        assertTrue(
            "Expected clip left $expectedClipLeft after zoom-out, got $actualClipLeft",
            abs(actualClipLeft - expectedClipLeft) <= 8f,
        )
        compose.runOnIdle {
            assertEquals(null, selectedClip)
            assertEquals(null, movedDeltaMs)
            assertEquals(false, clearedSelection)
            assertEquals(-1L, soughtMs)
        }
    }

    @Test
    fun pinchingRulerZoomsWithoutSeekingOrClearingSelection() {
        val zoomChanges = mutableListOf<Float>()
        var soughtMs = -1L
        var clearedSelection = false
        var selectedClip: String? = null
        setTimeline(
            pixelsPerMs = 0.2f,
            zoomMin = 0.05f,
            zoomMax = 0.8f,
            useUnitDensity = true,
            playheadMs = 1_000L,
            selectedClipIds = setOf("clip-source"),
            onZoomChange = { zoomChanges += it },
            onSeek = { soughtMs = it },
            onSelectClip = { selectedClip = it },
            onSelectClipGroup = { selectedClip = it },
            onClearClipSelection = { clearedSelection = true },
        )
        compose.waitForIdle()
        val content = compose.onNodeWithTag("nle-timeline-pinch").getUnclippedBoundsInRoot()
        val ruler = compose.onNodeWithTag("nle-ruler").getUnclippedBoundsInRoot()
        val centroidX = (ruler.left - content.left).value + ruler.width.value * 0.3f
        compose.onNodeWithTag("nle-timeline-pinch").performTouchInput {
            pinch(
                start0 = Offset(centroidX - 80f, 12f),
                end0 = Offset(centroidX - 240f, 12f),
                start1 = Offset(centroidX + 80f, 12f),
                end1 = Offset(centroidX + 240f, 12f),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()
        assertTrue("Expected continuous zoom changes on the ruler, got $zoomChanges", zoomChanges.size >= 2)
        assertTrue("Pinch on the ruler should zoom in: $zoomChanges", zoomChanges.last() > 0.2f)
        compose.runOnIdle {
            assertEquals(-1L, soughtMs)
            assertEquals(null, selectedClip)
            assertEquals(false, clearedSelection)
        }
    }

    @Test
    fun pinchZoomRespectsTheViewModelZoomRange() {
        val zoomChanges = mutableListOf<Float>()
        setTimeline(
            pixelsPerMs = 0.2f,
            zoomMin = 0.12f,
            zoomMax = 0.3f,
            useUnitDensity = true,
            onZoomChange = { zoomChanges += it },
        )
        compose.waitForIdle()
        val content = compose.onNodeWithTag("nle-timeline-pinch").getUnclippedBoundsInRoot()
        val centerX = content.width.value / 2f
        compose.onNodeWithTag("nle-timeline-pinch").performTouchInput {
            pinch(
                start0 = Offset(centerX - 80f, 56f),
                end0 = Offset(centerX - 240f, 56f),
                start1 = Offset(centerX + 80f, 56f),
                end1 = Offset(centerX + 240f, 56f),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()
        assertTrue("Expected pinch zoom-in changes, got $zoomChanges", zoomChanges.isNotEmpty())
        assertTrue("Zoom must not exceed zoomMax 0.3: $zoomChanges", zoomChanges.all { it <= 0.3001f })
        assertTrue("Pinch-in should reach zoomMax: $zoomChanges", zoomChanges.last() in 0.295f..0.3001f)

        compose.onNodeWithTag("nle-timeline-pinch").performTouchInput {
            pinch(
                start0 = Offset(centerX - 150f, 56f),
                end0 = Offset(centerX - 15f, 56f),
                start1 = Offset(centerX + 150f, 56f),
                end1 = Offset(centerX + 15f, 56f),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()
        assertTrue("Zoom must not fall below zoomMin 0.12: $zoomChanges", zoomChanges.all { it >= 0.1199f })
        assertTrue("Pinch-out should reach zoomMin: $zoomChanges", zoomChanges.last() in 0.1199f..0.125f)
    }

    private fun setTimeline(
        onSeek: (Long) -> Unit = {},
        onMoveClips: (Set<String>, String, Long, String?) -> Unit = { _, _, _, _ -> },
        onTrimClipStart: (String, Long) -> Unit = { _, _ -> },
        onTrimClipEnd: (String, Long) -> Unit = { _, _ -> },
        onSelectClip: (String) -> Unit = {},
        onSelectClipGroup: (String) -> Unit = {},
        onClearClipSelection: () -> Unit = {},
        onAddCanvasTrack: () -> Unit = {},
        playheadMs: Long = 0L,
        pixelsPerMs: Float = 0.02f,
        zoomMin: Float = 0.00001f,
        zoomMax: Float = 1f,
        onZoomChange: (Float) -> Unit = {},
        snappingEnabled: Boolean = false,
        useUnitDensity: Boolean = false,
        selectedClipIds: Set<String>? = null,
        clips: List<NleClip>? = null,
        initialCenterMs: Long = 0L,
        restoreCenter: Boolean = false,
        onCenterChanged: (Long) -> Unit = {},
        twoVideoTracks: Boolean = false,
        withAudioTrack: Boolean = false,
    ) {
        val source = NleMediaSource(
            id = "source",
            name = "sample.mp4",
            uri = "file:///sample.mp4",
            mime = "video/mp4",
            durationMs = 10_000,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = false,
        )
        val baseProject = nleProjectForSource(source)
        val extraTracks = buildList {
            if (twoVideoTracks) add(
                NleTrack(
                    id = "track-video-2",
                    type = NleTrackType.VIDEO,
                    name = "Video 2",
                ),
            )
            if (withAudioTrack) add(
                NleTrack(
                    id = "track-audio",
                    type = NleTrackType.AUDIO,
                    name = "Audio",
                ),
            )
        }
        val project = baseProject.copy(
            tracks = baseProject.tracks + extraTracks,
            clips = clips ?: baseProject.clips,
        )
        val state = MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = selectedClipIds ?: setOf(project.clips.first().id),
            selectedTrackId = project.tracks.first().id,
            playheadTimelineMs = playheadMs,
            width = 320,
            height = 180,
        )
        compose.setContent {
            val zoomState = remember { mutableStateOf(pixelsPerMs) }
            val content: @Composable () -> Unit = {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NleTimeline(
                            state = state,
                            enabled = true,
                            snappingEnabled = snappingEnabled,
                            pixelsPerMs = zoomState.value,
                            zoomMin = zoomMin,
                            zoomMax = zoomMax,
                            onZoomChange = { zoom ->
                                zoomState.value = zoom
                                onZoomChange(zoom)
                            },
                            actions = NleTimelineActions(
                                onSelectClip = onSelectClip,
                                onSelectClipGroup = onSelectClipGroup,
                                onClearClipSelection = onClearClipSelection,
                                onMoveClips = onMoveClips,
                                onTrimClipStart = onTrimClipStart,
                                onTrimClipEnd = onTrimClipEnd,
                                onAddCanvasTrack = onAddCanvasTrack,
                                onSeek = onSeek,
                            ),
                            restore = NleTimelineRestore(
                                centerMs = initialCenterMs,
                                restoreCenter = restoreCenter,
                            ),
                            onCenterChanged = onCenterChanged,
                        )
                    }
                }
            }
            if (useUnitDensity) {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    content()
                }
            } else {
                content()
            }
        }
    }

    private fun nleClip(
        id: String,
        startMs: Long,
        durationMs: Long,
        trackId: String = "track-video",
        audio: Boolean = false,
        linkGroupId: String? = null,
        keyframes: List<NleClipKeyframe> = emptyList(),
    ) = NleClip(
        id = id,
        sourceId = "source",
        trackId = trackId,
        timelineStartMs = startMs,
        sourceStartMs = 0L,
        sourceEndMs = durationMs,
        videoEnabled = !audio,
        audioEnabled = audio,
        linkGroupId = linkGroupId,
        keyframes = keyframes,
    )

    private fun setCanvasTimeline(
        canvasItems: List<MediaCanvasItem>,
        canvasTracks: List<NleTrack> = listOf(
            NleTrack("track-canvas", NleTrackType.CANVAS, "画布"),
        ),
        selectedCanvasItemId: String? = null,
        selectedTrackId: String? = canvasTracks.firstOrNull()?.id,
        onSelectClip: (String) -> Unit = {},
        onSelectCanvasItem: (String) -> Unit = {},
        onSeek: (Long) -> Unit = {},
        onMoveCanvasItem: (String, Long) -> Unit = { _, _ -> },
        onTrimCanvasItemStart: (String, Long) -> Unit = { _, _ -> },
        onTrimCanvasItemEnd: (String, Long) -> Unit = { _, _ -> },
        onRequestCanvasDurationPanel: (String) -> Unit = {},
        onRequestCanvasStylePanel: (String) -> Unit = {},
        onRequestCanvasTextEdit: (String) -> Unit = {},
        onSelectTrack: (String) -> Unit = {},
        onAddCanvasTrack: () -> Unit = {},
        onToggleTrackMuted: (String) -> Unit = {},
        onToggleTrackHidden: (String) -> Unit = {},
        onRequestRenameTrack: (String) -> Unit = {},
        onRequestDeleteTrack: (String) -> Unit = {},
    ) {
        val source = NleMediaSource(
            id = "source",
            name = "sample.mp4",
            uri = "file:///sample.mp4",
            mime = "video/mp4",
            durationMs = 10_000,
            width = 320,
            height = 180,
            hasVideo = true,
            hasAudio = true,
        )
        val defaultCanvasTrackId = canvasTracks.firstOrNull()?.id
        val normalizedItems = canvasItems.map { item ->
            if (item.trackId == null) item.copy(trackId = defaultCanvasTrackId) else item
        }
        val baseProject = nleProjectForSourceWithAudio(source)
        val project = baseProject.copy(
            tracks = baseProject.tracks + canvasTracks,
            canvasItems = normalizedItems,
        )
        val state = MediaTrimEditorState(
            ready = true,
            project = project,
            editorMode = NleEditorMode.CANVAS,
            selectedCanvasItemId = selectedCanvasItemId,
            selectedTrackId = selectedTrackId,
            width = 320,
            height = 180,
            canvasItems = normalizedItems,
        )
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    NleTimeline(
                        state = state,
                        enabled = true,
                        snappingEnabled = false,
                        pixelsPerMs = 0.02f,
                        actions = NleTimelineActions(
                            onSelectClip = onSelectClip,
                            onSelectTrack = onSelectTrack,
                            onAddCanvasTrack = onAddCanvasTrack,
                            onToggleTrackMuted = onToggleTrackMuted,
                            onToggleTrackHidden = onToggleTrackHidden,
                            onRequestRenameTrack = onRequestRenameTrack,
                            onRequestDeleteTrack = onRequestDeleteTrack,
                            onSeek = onSeek,
                            onSelectCanvasItem = onSelectCanvasItem,
                            onMoveCanvasItem = onMoveCanvasItem,
                            onTrimCanvasItemStart = onTrimCanvasItemStart,
                            onTrimCanvasItemEnd = onTrimCanvasItemEnd,
                            onRequestCanvasDurationPanel = onRequestCanvasDurationPanel,
                            onRequestCanvasStylePanel = onRequestCanvasStylePanel,
                            onRequestCanvasTextEdit = onRequestCanvasTextEdit,
                        ),
                    )
                }
            }
        }
    }

    private fun canvasItem(
        id: String,
        type: MediaCanvasType,
        startMs: Long,
        endMs: Long,
        trackId: String? = null,
        keyframes: List<NleCanvasKeyframe> = emptyList(),
    ) = MediaCanvasItem(
        id = id,
        type = type,
        startMs = startMs,
        endMs = endMs,
        x = 0.1f,
        y = 0.1f,
        width = 0.4f,
        height = 0.2f,
        text = if (type == MediaCanvasType.TEXT) "Hello" else "",
        trackId = trackId,
        keyframes = keyframes,
    )
}
