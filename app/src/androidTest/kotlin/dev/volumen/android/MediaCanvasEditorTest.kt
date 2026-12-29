package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.volumen.android.ui.library.MediaCanvasDrawingLayer
import dev.volumen.android.ui.library.CanvasPoint
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasItemEditor
import dev.volumen.android.ui.library.MediaCanvasShape
import dev.volumen.android.ui.library.MediaCanvasStyleCard
import dev.volumen.android.ui.library.MediaCanvasTool
import dev.volumen.android.ui.library.MediaCanvasToolBar
import dev.volumen.android.ui.library.MediaCanvasType
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.NleTransform
import dev.volumen.android.ui.library.TrimSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaCanvasEditorTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun penSwipeAddsOneTimedStrokeAtTheCurrentPlayhead() {
        val added = mutableListOf<MediaCanvasItem>()
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            playheadTimelineMs = 100,
            width = 320,
            height = 180,
            canvasTool = MediaCanvasTool.PEN,
        )
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    MediaCanvasDrawingLayer(
                        state = state,
                        enabled = true,
                        onAddItem = { added += it },
                        onSelectItem = {},
                        onDeleteItem = {},
                        onBeginEdit = {},
                        onUpdateDraft = {},
                        onEndEdit = {},
                        onAddTextAt = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(20f, 20f),
                end = androidx.compose.ui.geometry.Offset(180f, 140f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals(1, added.size)
            assertEquals(MediaCanvasType.STROKE, added.single().type)
            assertEquals(100L, added.single().startMs)
            assertEquals(1_000L, added.single().endMs)
            assertTrue(added.single().points.size >= 2)
        }
    }

    @Test
    fun eraserTapDeletesTheTimedLayerUnderTheFinger() {
        val layer = MediaCanvasItem(
            id = "rectangle",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.2f,
            y = 0.2f,
            width = 0.6f,
            height = 0.6f,
        )
        var deletedId: String? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            canvasTool = MediaCanvasTool.ERASER,
        )
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    MediaCanvasDrawingLayer(
                        state = state,
                        enabled = true,
                        onAddItem = {},
                        onSelectItem = {},
                        onDeleteItem = { deletedId = it },
                        onBeginEdit = {},
                        onUpdateDraft = {},
                        onEndEdit = {},
                        onAddTextAt = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput { click(center) }

        compose.runOnIdle { assertEquals(layer.id, deletedId) }
    }

    @Test
    fun textTapRequestsNormalizedCanvasPosition() {
        var requested: CanvasPoint? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasTool = MediaCanvasTool.TEXT,
        )
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    MediaCanvasDrawingLayer(
                        state = state,
                        enabled = true,
                        onAddItem = {},
                        onSelectItem = {},
                        onDeleteItem = {},
                        onBeginEdit = {},
                        onUpdateDraft = {},
                        onEndEdit = {},
                        onAddTextAt = { requested = it },
                    )
                }
            }
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput { click(center) }

        compose.runOnIdle {
            val point = requireNotNull(requested)
            assertEquals(0.5f, point.x, 0.02f)
            assertEquals(0.5f, point.y, 0.02f)
        }
    }

    @Test
    fun resizeHandleDragUpdatesSelectedLayerSize() {
        val layer = MediaCanvasItem(
            id = "rectangle",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.2f,
            y = 0.2f,
            width = 0.4f,
            height = 0.4f,
        )
        var resized: MediaCanvasItem? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            selectedCanvasItemId = layer.id,
            canvasTool = MediaCanvasTool.SELECT,
        )
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(240.dp)) {
                    MediaCanvasDrawingLayer(
                        state = state,
                        enabled = true,
                        onAddItem = {},
                        onSelectItem = {},
                        onDeleteItem = {},
                        onBeginEdit = {},
                        onUpdateDraft = { resized = it },
                        onEndEdit = {},
                        onAddTextAt = {},
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("拖动调整画布元素大小").performTouchInput {
            swipe(
                start = center,
                end = androidx.compose.ui.geometry.Offset(center.x + 40f, center.y + 40f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            val updated = requireNotNull(resized)
            assertTrue(updated.width > layer.width)
            assertTrue(updated.height > layer.height)
        }
    }

    @Test
    fun durationCardExposesACloseButton() {
        val layer = MediaCanvasItem(
            id = "rectangle",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.2f,
            y = 0.2f,
            width = 0.4f,
            height = 0.4f,
        )
        var closed = false
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            selectedCanvasItemId = layer.id,
        )
        compose.setContent {
            MaterialTheme {
                MediaCanvasItemEditor(
                    state = state,
                    enabled = true,
                    onBeginEdit = {},
                    onUpdateDraft = {},
                    onEndEdit = {},
                    onDelete = {},
                    onEditText = {},
                    title = "精确调整时长",
                    onClose = { closed = true },
                    showTextAction = false,
                    showDeleteAction = false,
                )
            }
        }

        compose.onNodeWithContentDescription("关闭卡片").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun styleCardReportsColorChangesAndClose() {
        val layer = MediaCanvasItem(
            id = "rectangle",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.2f,
            y = 0.2f,
            width = 0.4f,
            height = 0.4f,
        )
        var chosenColor: Int? = null
        var closed = false
        val red = Color(0xFFFF3B30)
        compose.setContent {
            MaterialTheme {
                MediaCanvasStyleCard(
                    item = layer,
                    enabled = true,
                    onColorChange = { chosenColor = it },
                    onBeginEdit = {},
                    onUpdateDraft = {},
                    onEndEdit = {},
                    onClose = { closed = true },
                )
            }
        }

        compose.onNodeWithTag("nle-canvas-style-color-${red.toArgb()}").performClick()
        compose.onNodeWithContentDescription("关闭样式卡片").performClick()
        compose.runOnIdle {
            assertEquals(red.toArgb(), chosenColor)
            assertTrue(closed)
        }
    }

    @Test
    fun selectHitTestsKeyframedGeometryAtPlayhead() {
        val layer = keyframedRectangle()
        val selections = mutableListOf<String?>()
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 2_000,
            segments = listOf(TrimSegment("source", 0, 2_000)),
            playheadTimelineMs = 1_000,
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            canvasTool = MediaCanvasTool.SELECT,
        )
        compose.setContent {
            CanvasLayerHost(state = state, onSelectItem = { selections += it })
        }

        // At the playhead the keyframed rectangle has moved to 0.6..0.9, so the base position
        // around the canvas center (0.2..0.6) must no longer be selectable.
        compose.onNodeWithTag("media-canvas-layer").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(listOf<String?>(null), selections) }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            click(Offset(width * 0.75f, height * 0.75f))
        }
        compose.runOnIdle { assertEquals(listOf<String?>(null, layer.id), selections) }
    }

    @Test
    fun dragKeyframedShapeStartsFromResolvedGeometry() {
        val layer = keyframedRectangle()
        var draft: MediaCanvasItem? = null
        var beginEdits = 0
        var endEdits = 0
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 2_000,
            segments = listOf(TrimSegment("source", 0, 2_000)),
            playheadTimelineMs = 1_000,
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            selectedCanvasItemId = layer.id,
            canvasTool = MediaCanvasTool.SELECT,
        )
        compose.setContent {
            CanvasLayerHost(
                state = state,
                onBeginEdit = { beginEdits++ },
                onUpdateDraft = { draft = it },
                onEndEdit = { endEdits++ },
            )
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = Offset(width * 0.75f, height * 0.75f),
                end = Offset(width * 0.65f, height * 0.65f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            val moved = requireNotNull(draft)
            assertEquals(0.5f, moved.x, 0.03f)
            assertEquals(0.5f, moved.y, 0.03f)
            assertEquals(0.3f, moved.width, 0.001f)
            assertEquals(0.3f, moved.height, 0.001f)
            assertTrue("drag drafts must not carry keyframes", moved.keyframes.isEmpty())
            assertEquals(1, beginEdits)
            assertEquals(1, endEdits)
        }
    }

    @Test
    fun resizeHandleFollowsResolvedBoundsForKeyframedShape() {
        val layer = keyframedRectangle()
        var resized: MediaCanvasItem? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 2_000,
            segments = listOf(TrimSegment("source", 0, 2_000)),
            playheadTimelineMs = 1_000,
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            selectedCanvasItemId = layer.id,
            canvasTool = MediaCanvasTool.SELECT,
        )
        compose.setContent {
            CanvasLayerHost(state = state, onUpdateDraft = { resized = it })
        }

        val layerBounds = compose.onNodeWithTag("media-canvas-layer")
            .fetchSemanticsNode().boundsInRoot
        val handleBounds = compose.onNodeWithContentDescription("拖动调整画布元素大小")
            .fetchSemanticsNode().boundsInRoot
        val handleCenterX = (handleBounds.center.x - layerBounds.left) / layerBounds.width
        val handleCenterY = (handleBounds.center.y - layerBounds.top) / layerBounds.height
        assertEquals("resize handle should sit on the resolved right edge", 0.9f, handleCenterX, 0.02f)
        assertEquals("resize handle should sit on the resolved bottom edge", 0.9f, handleCenterY, 0.02f)

        compose.onNodeWithContentDescription("拖动调整画布元素大小").performTouchInput {
            swipe(
                start = center,
                end = Offset(center.x + 40f, center.y + 40f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            val updated = requireNotNull(resized)
            assertEquals(0.6f, updated.x, 0.001f)
            assertEquals(0.6f, updated.y, 0.001f)
            assertTrue("resize should grow the resolved width", updated.width > 0.3f)
            assertTrue("resize should grow the resolved height", updated.height > 0.3f)
            assertTrue("resize drafts must not carry keyframes", updated.keyframes.isEmpty())
        }
    }

    @Test
    fun eraserHitsAdditionalStrokePathOfMergedStroke() {
        val layer = MediaCanvasItem(
            id = "merged-stroke",
            type = MediaCanvasType.STROKE,
            startMs = 0,
            endMs = 1_000,
            strokeWidth = 0.02f,
            points = listOf(CanvasPoint(0.1f, 0.2f), CanvasPoint(0.2f, 0.2f)),
            additionalStrokes = listOf(
                listOf(CanvasPoint(0.7f, 0.8f), CanvasPoint(0.8f, 0.8f)),
            ),
        )
        var deletedId: String? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            canvasTool = MediaCanvasTool.ERASER,
        )
        compose.setContent {
            CanvasLayerHost(state = state, onDeleteItem = { deletedId = it })
        }

        // The tap lands on the merged clip's second sub-path; the first path's bounds alone would
        // miss it, so the combined stroke bounds must drive hit testing.
        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            click(Offset(width * 0.75f, height * 0.8f))
        }

        compose.runOnIdle { assertEquals(layer.id, deletedId) }
    }

    @Test
    fun dragKeyframedMergedStrokeMovesResolvedSubPaths() {
        val layer = MediaCanvasItem(
            id = "animated-stroke",
            type = MediaCanvasType.STROKE,
            startMs = 0,
            endMs = 2_000,
            strokeWidth = 0.02f,
            points = listOf(CanvasPoint(0.1f, 0.2f), CanvasPoint(0.3f, 0.4f)),
            additionalStrokes = listOf(
                listOf(CanvasPoint(0.5f, 0.6f), CanvasPoint(0.7f, 0.8f)),
            ),
        ).upsertCanvasKeyframe(0L, NleTransform(0.1f, 0.2f, 0.6f, 0.6f))
            .upsertCanvasKeyframe(1_000L, NleTransform(0.2f, 0.3f, 0.5f, 0.5f))
        var draft: MediaCanvasItem? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 2_000,
            segments = listOf(TrimSegment("source", 0, 2_000)),
            playheadTimelineMs = 1_000,
            width = 320,
            height = 180,
            canvasItems = listOf(layer),
            selectedCanvasItemId = layer.id,
            canvasTool = MediaCanvasTool.SELECT,
        )
        compose.setContent {
            CanvasLayerHost(state = state, onUpdateDraft = { draft = it })
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = Offset(width * 0.45f, height * 0.55f),
                end = Offset(width * 0.40f, height * 0.50f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            val moved = requireNotNull(draft)
            assertEquals(2, moved.strokePaths.size)
            // The resolved stroke at the playhead spans 0.2..0.7 x 0.3..0.8; dragging by
            // (-0.05, -0.05) moves every sub-path point of the resolved snapshot.
            assertEquals(0.15f, moved.points[0].x, 0.02f)
            assertEquals(0.25f, moved.points[0].y, 0.02f)
            assertEquals(0.3167f, moved.points[1].x, 0.02f)
            assertEquals(0.4167f, moved.points[1].y, 0.02f)
            assertEquals(0.4833f, moved.additionalStrokes.single()[0].x, 0.02f)
            assertEquals(0.5833f, moved.additionalStrokes.single()[0].y, 0.02f)
            assertEquals(0.65f, moved.additionalStrokes.single()[1].x, 0.02f)
            assertEquals(0.75f, moved.additionalStrokes.single()[1].y, 0.02f)
            assertTrue("drag drafts must not carry keyframes", moved.keyframes.isEmpty())
        }
    }

    @Test
    fun shapeToolbarCompactShowsShapeChipsAndReportsSelection() {
        var chosenShape: MediaCanvasShape? = null
        var chosenTool: MediaCanvasTool? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasTool = MediaCanvasTool.SHAPE,
            canvasShape = MediaCanvasShape.RECTANGLE,
        )
        compose.setContent {
            MaterialTheme {
                MediaCanvasToolBar(
                    state = state,
                    enabled = true,
                    onToolChange = { chosenTool = it },
                    onColorChange = {},
                    onStrokeWidthChange = {},
                    onShapeChange = { chosenShape = it },
                    onUndo = {},
                    onRedo = {},
                    compact = true,
                )
            }
        }

        MediaCanvasShape.entries.forEach { shape ->
            compose.onNodeWithTag("nle-canvas-shape-${shape.name}")
                .performScrollTo()
                .fetchSemanticsNode()
        }
        compose.onNodeWithTag("nle-canvas-shape-ARROW").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(MediaCanvasShape.ARROW, chosenShape) }

        compose.onNodeWithTag("nle-canvas-tool-PEN").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(MediaCanvasTool.PEN, chosenTool) }
    }

    @Test
    fun shapeToolbarNormalShowsShapeChipsAndReportsSelection() {
        var chosenShape: MediaCanvasShape? = null
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            canvasTool = MediaCanvasTool.SHAPE,
            canvasShape = MediaCanvasShape.ELLIPSE,
        )
        compose.setContent {
            MaterialTheme {
                MediaCanvasToolBar(
                    state = state,
                    enabled = true,
                    onToolChange = {},
                    onColorChange = {},
                    onStrokeWidthChange = {},
                    onShapeChange = { chosenShape = it },
                    onUndo = {},
                    onRedo = {},
                    compact = false,
                )
            }
        }

        MediaCanvasShape.entries.forEach { shape ->
            compose.onNodeWithTag("nle-canvas-shape-${shape.name}")
                .performScrollTo()
                .fetchSemanticsNode()
        }
        compose.onNodeWithTag("nle-canvas-shape-CURVE").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(MediaCanvasShape.CURVE, chosenShape) }
    }

    @Test
    fun shapeToolDragCreatesItemsMatchingSelectedShape() {
        val added = mutableListOf<MediaCanvasItem>()
        var shape by mutableStateOf(MediaCanvasShape.RECTANGLE)
        val baseState = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            playheadTimelineMs = 100,
            width = 320,
            height = 180,
            canvasTool = MediaCanvasTool.SHAPE,
        )
        compose.setContent {
            CanvasLayerHost(
                state = baseState.copy(canvasShape = shape),
                onAddItem = { added += it },
            )
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = Offset(20f, 20f),
                end = Offset(110f, 100f),
                durationMillis = 300,
            )
        }
        compose.runOnIdle { shape = MediaCanvasShape.ARROW }
        compose.waitForIdle()
        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = Offset(120f, 60f),
                end = Offset(210f, 140f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals(2, added.size)
            assertEquals(MediaCanvasType.RECTANGLE, added[0].type)
            assertEquals(MediaCanvasType.ARROW, added[1].type)
            added.forEach { item ->
                assertEquals(100L, item.startMs)
                assertEquals(1_000L, item.endMs)
                assertTrue(
                    "shape draft should use the drag rect",
                    item.width >= 0.005f && item.height >= 0.005f,
                )
            }
        }
    }

    @Test
    fun newCanvasItemsUseSelectedCanvasTrackOrFirstCanvasTrack() {
        val added = mutableListOf<MediaCanvasItem>()
        var selectedTrackId by mutableStateOf("canvas-2")
        val project = NleProject(
            sources = listOf(
                NleMediaSource(
                    id = "src",
                    name = "a.mp4",
                    uri = "content://a",
                    mime = "video/mp4",
                    durationMs = 1_000,
                    width = 320,
                    height = 180,
                    hasVideo = true,
                    hasAudio = false,
                ),
            ),
            tracks = listOf(
                NleTrack("video", NleTrackType.VIDEO, "视频"),
                NleTrack("canvas-1", NleTrackType.CANVAS, "画布"),
                NleTrack("canvas-2", NleTrackType.CANVAS, "画布 2"),
            ),
            clips = listOf(
                NleClip(
                    id = "clip",
                    sourceId = "src",
                    trackId = "video",
                    timelineStartMs = 0,
                    sourceStartMs = 0,
                    sourceEndMs = 1_000,
                    videoEnabled = true,
                    audioEnabled = false,
                ),
            ),
            width = 320,
            height = 180,
        )
        val baseState = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            playheadTimelineMs = 100,
            width = 320,
            height = 180,
            project = project,
            canvasTool = MediaCanvasTool.SHAPE,
            canvasShape = MediaCanvasShape.CURVE,
        )
        compose.setContent {
            CanvasLayerHost(
                state = baseState.copy(selectedTrackId = selectedTrackId),
                onAddItem = { added += it },
            )
        }

        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = Offset(20f, 20f),
                end = Offset(100f, 100f),
                durationMillis = 300,
            )
        }
        compose.runOnIdle { selectedTrackId = "video" }
        compose.waitForIdle()
        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            swipe(
                start = Offset(120f, 60f),
                end = Offset(200f, 140f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals(2, added.size)
            assertEquals("canvas-2", added[0].trackId)
            assertEquals("canvas-1", added[1].trackId)
            assertEquals(MediaCanvasType.CURVE, added[0].type)
        }
    }

    @Test
    fun hiddenAndMutedCanvasTracksAreNotHitTestedOrSelected() {
        val visibleLayer = MediaCanvasItem(
            id = "visible-rect",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 1_000,
            x = 0.1f,
            y = 0.1f,
            width = 0.3f,
            height = 0.3f,
            trackId = "canvas-1",
        )
        val hiddenLayer = visibleLayer.copy(id = "hidden-rect", x = 0.6f, y = 0.6f, trackId = "canvas-2")
        val mutedLayer = visibleLayer.copy(id = "muted-rect", x = 0.1f, y = 0.6f, trackId = "canvas-3")
        val project = NleProject(
            sources = emptyList(),
            tracks = listOf(
                NleTrack("canvas-1", NleTrackType.CANVAS, "画布"),
                NleTrack("canvas-2", NleTrackType.CANVAS, "隐藏画布", hidden = true),
                NleTrack("canvas-3", NleTrackType.CANVAS, "静音画布", muted = true),
            ),
            clips = emptyList(),
            width = 320,
            height = 180,
        )
        val selections = mutableListOf<String?>()
        val state = MediaTrimEditorState(
            ready = true,
            durationMs = 1_000,
            segments = listOf(TrimSegment("source", 0, 1_000)),
            width = 320,
            height = 180,
            project = project,
            canvasItems = listOf(visibleLayer, hiddenLayer, mutedLayer),
            selectedCanvasItemId = hiddenLayer.id,
            canvasTool = MediaCanvasTool.SELECT,
        )
        compose.setContent {
            CanvasLayerHost(state = state, onSelectItem = { selections += it })
        }

        // A hidden layer cannot show a selection frame or resize handle.
        assertTrue(
            "hidden selected layer must not show a resize handle",
            compose.onAllNodesWithContentDescription("拖动调整画布元素大小")
                .fetchSemanticsNodes().isEmpty(),
        )

        // Tapping a hidden layer clears the selection instead of selecting the invisible item.
        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            click(Offset(width * 0.75f, height * 0.75f))
        }
        compose.runOnIdle { assertEquals(listOf<String?>(null), selections) }

        // Tapping a muted layer is ignored for the same reason.
        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            click(Offset(width * 0.25f, height * 0.75f))
        }
        compose.runOnIdle { assertEquals(listOf<String?>(null, null), selections) }

        // The layer on the visible canvas track is still selectable.
        compose.onNodeWithTag("media-canvas-layer").performTouchInput {
            click(Offset(width * 0.25f, height * 0.25f))
        }
        compose.runOnIdle { assertEquals(listOf<String?>(null, null, visibleLayer.id), selections) }
    }

    private fun keyframedRectangle(): MediaCanvasItem {
        val base = MediaCanvasItem(
            id = "moving-rect",
            type = MediaCanvasType.RECTANGLE,
            startMs = 0,
            endMs = 2_000,
            x = 0.2f,
            y = 0.2f,
            width = 0.4f,
            height = 0.4f,
        )
        return base
            .upsertCanvasKeyframe(0L, base.geometryTransform())
            .upsertCanvasKeyframe(1_000L, NleTransform(0.6f, 0.6f, 0.3f, 0.3f))
    }
}

@Composable
private fun CanvasLayerHost(
    state: MediaTrimEditorState,
    onAddItem: (MediaCanvasItem) -> Unit = {},
    onSelectItem: (String?) -> Unit = {},
    onDeleteItem: (String) -> Unit = {},
    onBeginEdit: () -> Unit = {},
    onUpdateDraft: (MediaCanvasItem) -> Unit = {},
    onEndEdit: () -> Unit = {},
    onAddTextAt: (CanvasPoint) -> Unit = {},
) {
    MaterialTheme {
        Box(modifier = Modifier.size(240.dp)) {
            MediaCanvasDrawingLayer(
                state = state,
                enabled = true,
                onAddItem = onAddItem,
                onSelectItem = onSelectItem,
                onDeleteItem = onDeleteItem,
                onBeginEdit = onBeginEdit,
                onUpdateDraft = onUpdateDraft,
                onEndEdit = onEndEdit,
                onAddTextAt = onAddTextAt,
            )
        }
    }
}
