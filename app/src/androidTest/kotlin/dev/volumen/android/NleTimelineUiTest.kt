package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleTimeline
import dev.volumen.android.ui.library.nleProjectForSource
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
        setTimeline(onSeek = { soughtMs = it })

        compose.onNodeWithTag("nle-ruler").performTouchInput { click(center) }

        // The virtualized ruler spans the viewport, so its center maps to the middle of the
        // visible 10s range rather than the middle of the old content-width ruler.
        compose.runOnIdle { assertTrue("Unexpected seek: $soughtMs", soughtMs in 7_000..8_500) }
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

    private fun setTimeline(
        onSeek: (Long) -> Unit = {},
        onMoveClips: (Set<String>, String, Long, String?) -> Unit = { _, _, _, _ -> },
        onSelectClip: (String) -> Unit = {},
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
        val project = nleProjectForSource(source)
        val state = MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf(project.clips.single().id),
            selectedTrackId = project.tracks.single().id,
            width = 320,
            height = 180,
        )
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    NleTimeline(
                        state = state,
                        enabled = true,
                        snappingEnabled = false,
                        pixelsPerMs = 0.02f,
                        onSelectClip = onSelectClip,
                        onSelectClipGroup = {},
                        onSelectTrack = {},
                        onMoveClips = onMoveClips,
                        onTrimClipStart = { _, _ -> },
                        onTrimClipEnd = { _, _ -> },
                        onSeek = onSeek,
                        onSelectCanvasItem = {},
                        onToggleTrackMuted = {},
                        onToggleTrackHidden = {},
                        onClearClipSelection = {},
                        onDuplicateSelected = {},
                        onUnlinkSelected = {},
                        onDeleteSelected = {},
                        onRequestSpeedPanel = {},
                        onRequestTrimPanel = {},
                        onAddVideoTrack = {},
                        onAddAudioTrack = {},
                        onRequestRenameTrack = {},
                        onRequestDeleteTrack = {},
                    )
                }
            }
        }
    }
}
