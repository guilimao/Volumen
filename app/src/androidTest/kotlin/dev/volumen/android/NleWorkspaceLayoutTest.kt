package dev.volumen.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleResponsiveWorkspace
import dev.volumen.android.ui.library.NleTimeline
import dev.volumen.android.ui.library.nleProjectForSource
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Guards the landscape reflow of the NLE workbench: the timeline must keep a usable height and
 * the preview, timeline and context pane must not overlap.
 */
class NleWorkspaceLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun landscapeUsesTwoPanesAndKeepsTimelineUsable() {
        setWorkspace(width = 1000.dp, height = 400.dp)

        compose.onNodeWithTag("nle-workspace-landscape").assertExists()
        val preview = compose.onNodeWithTag("nle-preview-pane").getUnclippedBoundsInRoot()
        val timeline = compose.onNodeWithTag("test-timeline").getUnclippedBoundsInRoot()
        val inspector = compose.onNodeWithTag("test-inspector").getUnclippedBoundsInRoot()
        val transport = compose.onNodeWithTag("test-transport").getUnclippedBoundsInRoot()
        val actions = compose.onNodeWithTag("test-actions").getUnclippedBoundsInRoot()

        assertTrue("Timeline height was ${timeline.height}", timeline.height >= 180.dp)
        assertTrue("Preview was too small: ${preview.height}", preview.height >= 100.dp)
        assertTrue("Preview and timeline overlap", preview.right <= timeline.left)
        assertTrue("Actions overlap preview", actions.top >= preview.bottom)
        assertTrue("Transport overlaps actions", transport.top >= actions.bottom)
        assertTrue("Inspector overlaps timeline", inspector.top >= timeline.bottom)
    }

    @Test
    fun portraitStacksPreviewAboveTimeline() {
        setWorkspace(width = 400.dp, height = 800.dp)

        compose.onNodeWithTag("nle-workspace-portrait").assertExists()
        val preview = compose.onNodeWithTag("nle-preview-pane").getUnclippedBoundsInRoot()
        val actions = compose.onNodeWithTag("test-actions").getUnclippedBoundsInRoot()
        val timeline = compose.onNodeWithTag("test-timeline").getUnclippedBoundsInRoot()
        val inspector = compose.onNodeWithTag("test-inspector").getUnclippedBoundsInRoot()

        assertTrue("Timeline height was ${timeline.height}", timeline.height >= 180.dp)
        assertTrue("Preview should sit above the timeline", preview.bottom <= timeline.top)
        assertTrue("Actions should sit below the preview", actions.top >= preview.bottom)
        assertTrue("Inspector overlaps timeline", inspector.top >= timeline.bottom)
    }

    @Test
    fun exportPanelReplacesInspectorWithoutStacking() {
        setWorkspace(
            width = 1000.dp,
            height = 400.dp,
            includeInspector = true,
            includeExport = true,
        )

        compose.onNodeWithTag("test-export").assertExists()
        compose.onNodeWithTag("test-inspector").assertDoesNotExist()
        val timeline = compose.onNodeWithTag("test-timeline").getUnclippedBoundsInRoot()
        val export = compose.onNodeWithTag("test-export").getUnclippedBoundsInRoot()
        assertTrue("Export panel overlaps timeline", export.top >= timeline.bottom)
    }

    @Test
    fun shortPortraitScrollsInsteadOfCollapsingContext() {
        setWorkspace(width = 320.dp, height = 480.dp)

        compose.onNodeWithTag("nle-workspace-short").assertExists()
        val timeline = compose.onNodeWithTag("test-timeline").getUnclippedBoundsInRoot()
        val inspector = compose.onNodeWithTag("test-inspector").getUnclippedBoundsInRoot()
        assertTrue("Timeline height was ${timeline.height}", timeline.height >= 180.dp)
        assertTrue("Inspector overlaps timeline", inspector.top >= timeline.bottom)
    }

    @Test
    fun landscapeWorkspaceRendersRealTimelineWithRoomForTracks() {
        val state = nleState()
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.requiredSize(1000.dp, 400.dp)) {
                    NleResponsiveWorkspace(
                        modifier = Modifier.fillMaxSize(),
                        preview = { modifier ->
                            Box(modifier = modifier.background(Color(0xFF0B0908)))
                        },
                        actions = {
                            Box(Modifier.fillMaxWidth().height(44.dp).testTag("test-actions"))
                        },
                        transport = {
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("test-transport"))
                        },
                        modeTabs = {
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("test-tabs"))
                        },
                        toolbar = { _, _ ->
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("test-toolbar"))
                        },
                        timeline = { modifier, compact ->
                            NleTimeline(
                                state = state,
                                enabled = true,
                                snappingEnabled = false,
                                pixelsPerMs = 0.02f,
                                onSelectClip = {},
                                onSelectClipGroup = {},
                                onSelectTrack = {},
                                onMoveClips = { _, _, _, _ -> },
                                onTrimClipStart = { _, _ -> },
                                onTrimClipEnd = { _, _ -> },
                                onSeek = {},
                                onSelectCanvasItem = {},
                                onToggleTrackMuted = {},
                                onToggleTrackHidden = {},
                                onClearClipSelection = {},
                                onDuplicateSelected = {},
                                onSeparateSelected = {},
                                onUnlinkSelected = {},
                                onDeleteSelected = {},
                                onRequestSpeedPanel = {},
                                onRequestTrimPanel = {},
                                onAddVideoTrack = {},
                                onAddAudioTrack = {},
                                onRequestRenameTrack = {},
                                onRequestDeleteTrack = {},
                                compact = compact,
                                modifier = modifier,
                            )
                        },
                    )
                }
            }
        }

        compose.onNodeWithTag("nle-workspace-landscape").assertExists()
        compose.onNodeWithTag("nle-clip-clip-source").assertExists()
        val timeline = compose.onNodeWithTag("nle-timeline").getUnclippedBoundsInRoot()
        assertTrue("Timeline height was ${timeline.height}", timeline.height >= 180.dp)
    }

    private fun setWorkspace(
        width: Dp,
        height: Dp,
        includeInspector: Boolean = true,
        includeExport: Boolean = false,
    ) {
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.requiredSize(width, height)) {
                    NleResponsiveWorkspace(
                        modifier = Modifier.fillMaxSize(),
                        preview = { modifier ->
                            Box(modifier = modifier.background(Color(0xFF0B0908)))
                        },
                        actions = {
                            Box(Modifier.fillMaxWidth().height(44.dp).testTag("test-actions"))
                        },
                        transport = {
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("test-transport"))
                        },
                        modeTabs = {
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("test-tabs"))
                        },
                        toolbar = { _, _ ->
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("test-toolbar"))
                        },
                        timeline = { modifier, _ ->
                            Box(modifier = modifier.background(Color.Black).testTag("test-timeline"))
                        },
                        inspector = if (includeInspector) {
                            {
                                Box(Modifier.fillMaxWidth().height(80.dp).testTag("test-inspector"))
                            }
                        } else {
                            null
                        },
                        exportPanel = if (includeExport) {
                            {
                                Box(Modifier.fillMaxWidth().height(60.dp).testTag("test-export"))
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }

    private fun nleState(): MediaTrimEditorState {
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
        return MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf(project.clips.single().id),
            selectedTrackId = project.tracks.single().id,
            width = 320,
            height = 180,
        )
    }
}
