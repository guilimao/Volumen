package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleTimeline
import dev.volumen.android.ui.library.NleTimelineActions
import dev.volumen.android.ui.library.NleTimelineRestore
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
        compose.onNodeWithText("精确裁剪…").assertExists()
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
        setTimeline(pixelsPerMs = 0.02f)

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
    fun canvasHeaderClickRequestsCanvasMode() {
        var requested = false
        setCanvasTimeline(
            canvasItems = listOf(canvasItem("rect", MediaCanvasType.RECTANGLE, 1_000L, 4_000L)),
            onSelectCanvasTrack = { requested = true },
        )

        compose.onNodeWithTag("nle-canvas-track-0").performTouchInput { click() }

        compose.runOnIdle { assertTrue(requested) }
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
            canvasItems = listOf(
                canvasItem("first", MediaCanvasType.RECTANGLE, 0L, 4_000L),
                canvasItem("second", MediaCanvasType.ELLIPSE, 1_000L, 5_000L),
            ),
        )

        compose.onNodeWithTag("nle-canvas-track-0").assertExists()
        compose.onNodeWithTag("nle-canvas-track-1").assertExists()
        compose.onNodeWithTag("nle-canvas-row-0").assertExists()
        compose.onNodeWithTag("nle-canvas-row-1").assertExists()
        compose.onNodeWithText("画布 1").assertExists()
        compose.onNodeWithText("画布 2").assertExists()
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

    private fun setTimeline(
        onSeek: (Long) -> Unit = {},
        onMoveClips: (Set<String>, String, Long, String?) -> Unit = { _, _, _, _ -> },
        onSelectClip: (String) -> Unit = {},
        playheadMs: Long = 0L,
        pixelsPerMs: Float = 0.02f,
        useUnitDensity: Boolean = false,
        selectedClipIds: Set<String>? = null,
        initialCenterMs: Long = 0L,
        restoreCenter: Boolean = false,
        onCenterChanged: (Long) -> Unit = {},
        twoVideoTracks: Boolean = false,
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
        val project = if (twoVideoTracks) {
            baseProject.copy(
                tracks = baseProject.tracks + NleTrack(
                    id = "track-video-2",
                    type = NleTrackType.VIDEO,
                    name = "Video 2",
                ),
            )
        } else {
            baseProject
        }
        val state = MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = selectedClipIds ?: setOf(project.clips.single().id),
            selectedTrackId = project.tracks.first().id,
            playheadTimelineMs = playheadMs,
            width = 320,
            height = 180,
        )
        compose.setContent {
            val content: @Composable () -> Unit = {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NleTimeline(
                            state = state,
                            enabled = true,
                            snappingEnabled = false,
                            pixelsPerMs = pixelsPerMs,
                            actions = NleTimelineActions(
                                onSelectClip = onSelectClip,
                                onMoveClips = onMoveClips,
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

    private fun setCanvasTimeline(
        canvasItems: List<MediaCanvasItem>,
        selectedCanvasItemId: String? = null,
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
        onSelectCanvasTrack: () -> Unit = {},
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
        val project = nleProjectForSourceWithAudio(source).copy(canvasItems = canvasItems)
        val state = MediaTrimEditorState(
            ready = true,
            project = project,
            editorMode = NleEditorMode.CANVAS,
            selectedCanvasItemId = selectedCanvasItemId,
            width = 320,
            height = 180,
            canvasItems = canvasItems,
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
                            onSelectCanvasTrack = onSelectCanvasTrack,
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
    )
}
