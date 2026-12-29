package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.volumen.android.ui.library.MediaCanvasDrawingLayer
import dev.volumen.android.ui.library.CanvasPoint
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasItemEditor
import dev.volumen.android.ui.library.MediaCanvasStyleCard
import dev.volumen.android.ui.library.MediaCanvasTool
import dev.volumen.android.ui.library.MediaCanvasType
import dev.volumen.android.ui.library.MediaTrimEditorState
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
}
