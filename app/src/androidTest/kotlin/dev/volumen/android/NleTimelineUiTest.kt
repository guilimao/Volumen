package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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

        compose.runOnIdle { assertTrue("Unexpected seek: $soughtMs", soughtMs in 4_000..6_000) }
    }

    @Test
    fun clipBodySwipeCommitsMove() {
        var movedId: String? = null
        var movedStartMs = -1L
        setTimeline(onMoveClip = { id, startMs -> movedId = id; movedStartMs = startMs })

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(
                start = center,
                end = center + Offset(80f, 0f),
                durationMillis = 300,
            )
        }

        compose.runOnIdle {
            assertEquals("clip-source", movedId)
            assertTrue("Unexpected move: $movedStartMs", movedStartMs > 0)
        }
    }

    private fun setTimeline(
        onSeek: (Long) -> Unit = {},
        onMoveClip: (String, Long) -> Unit = { _, _ -> },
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
            selectedClipId = project.clips.single().id,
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
                        onSelectClip = {},
                        onSelectTrack = {},
                        onMoveClip = onMoveClip,
                        onTrimClipStart = { _, _ -> },
                        onTrimClipEnd = { _, _ -> },
                        onSeek = onSeek,
                        onSelectCanvasItem = {},
                        onToggleTrackMuted = {},
                        onToggleTrackHidden = {},
                    )
                }
            }
        }
    }
}
