package dev.volumen.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import dev.volumen.android.ui.library.MediaTrimEditorState
import dev.volumen.android.ui.library.MediaTrimSource
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleDurationAdjustMode
import dev.volumen.android.ui.library.NleDurationAdjustPanel
import dev.volumen.android.ui.library.NleEditorMode
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NlePitchPanel
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleReversePanel
import dev.volumen.android.ui.library.NleSpeedPanel
import dev.volumen.android.ui.library.NleTimeline
import dev.volumen.android.ui.library.NleTimelineActions
import dev.volumen.android.ui.library.NleTimelineRestore
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.nleProjectForSource
import dev.volumen.android.ui.library.nleProjectForSourceWithAudio
import dev.volumen.model.DownloadOutput
import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Guards the split speed/reverse/pitch controls and the duration adjustment panel. */
class NleEditorControlsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun speedPanelOnlyControlsSpeedAndValidatesRange() {
        val state = audioVideoState()
        var applied: Float? = null
        compose.setContent {
            MaterialTheme {
                NleSpeedPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-speed-panel").assertExists()
        compose.onNodeWithTag("nle-speed-reverse").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-field").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-slider").assertDoesNotExist()

        compose.onNodeWithTag("nle-speed-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-speed-field").performTextInput("5.0")
        compose.onNodeWithTag("nle-speed-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertNull("Out-of-range speed must not apply", applied) }
        compose.onNodeWithText("速度范围仅支持 0.25× – 4×", useUnmergedTree = true)
            .assertExists()

        compose.onNodeWithTag("nle-speed-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-speed-field").performTextInput("1.5")
        compose.onNodeWithTag("nle-speed-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1.5f, applied) }
    }

    @Test
    fun speedPanelHidesReverseAndPitchForGif() {
        val state = gifState()
        var applied: Float? = null
        compose.setContent {
            MaterialTheme {
                NleSpeedPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-speed-panel").assertExists()
        compose.onNodeWithTag("nle-speed-reverse").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-field").assertDoesNotExist()
        compose.onNodeWithTag("nle-speed-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1f, applied) }
    }

    @Test
    fun reversePanelSupportsMixedSelectionAndAppliesDirection() {
        val project = nleProjectForSourceWithAudio(mediaSource(durationMs = 10_000L))
        val video = project.clips.single { it.videoEnabled }
        val audio = project.clips.single { it.audioEnabled }
        val state = audioVideoState(
            project = project.copy(
                clips = project.clips.map {
                    when (it.id) {
                        video.id -> it.copy(reversed = true)
                        audio.id -> it.copy(reversed = false)
                        else -> it
                    }
                },
            ),
        )
        var applied: Boolean? = null
        compose.setContent {
            MaterialTheme {
                NleReversePanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-reverse-panel").assertExists()
        compose.onNodeWithTag("nle-reverse-current")
            .assertTextContains("当前：混合（部分倒放、部分正向）", substring = true)
        compose.onNodeWithTag("nle-reverse-mixed-hint").assertExists()
        compose.onNodeWithTag("nle-reverse-apply").performScrollTo().assertIsNotEnabled()

        compose.onNodeWithTag("nle-reverse-reversed").performScrollTo().performClick()
        compose.onNodeWithTag("nle-reverse-apply").performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(true, applied) }
    }

    @Test
    fun reversePanelShowsAllForwardStateAndAppliesReverse() {
        val state = audioVideoState()
        var applied: Boolean? = null
        compose.setContent {
            MaterialTheme {
                NleReversePanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-reverse-current")
            .assertTextContains("当前：全部正向", substring = true)
        compose.onNodeWithTag("nle-reverse-apply").performScrollTo().assertIsNotEnabled()

        compose.onNodeWithTag("nle-reverse-reversed").performScrollTo().performClick()
        compose.onNodeWithTag("nle-reverse-apply").performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(true, applied) }
    }

    @Test
    fun reversePanelExplainsGifIsUnsupported() {
        val state = gifState()
        var applied: Boolean? = null
        compose.setContent {
            MaterialTheme {
                NleReversePanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-reverse-panel").assertExists()
        compose.onNodeWithTag("nle-reverse-current")
            .assertTextContains("GIF 编辑器不支持倒放", substring = true)
        compose.onNodeWithTag("nle-reverse-reversed").assertDoesNotExist()
        compose.onNodeWithTag("nle-reverse-normal").assertDoesNotExist()
        compose.onNodeWithTag("nle-reverse-apply").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { assertNull(applied) }
    }

    @Test
    fun pitchPanelValidatesAndAppliesWidenedRange() {
        val state = audioVideoState()
        var applied: Float? = null
        compose.setContent {
            MaterialTheme {
                NlePitchPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-pitch-panel").assertExists()
        compose.onNodeWithTag("nle-pitch-field").performScrollTo().assertExists()
        compose.onNodeWithTag("nle-pitch-slider").performScrollTo().assertExists()

        compose.onNodeWithTag("nle-pitch-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-pitch-field").performTextInput("5.0")
        compose.onNodeWithTag("nle-pitch-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertNull("Out-of-range pitch must not apply", applied) }
        compose.onNodeWithText("音调范围仅支持 0.25× – 4×", useUnmergedTree = true)
            .assertExists()

        compose.onNodeWithTag("nle-pitch-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-pitch-field").performTextInput("4.0")
        compose.onNodeWithTag("nle-pitch-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(4f, applied) }
    }

    @Test
    fun pitchPanelAcceptsTheWidenedLowExtreme() {
        val state = audioVideoState()
        var applied: Float? = null
        compose.setContent {
            MaterialTheme {
                NlePitchPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }

        compose.onNodeWithTag("nle-pitch-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-pitch-field").performTextInput("0.25")
        compose.onNodeWithTag("nle-pitch-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0.25f, applied) }
    }

    @Test
    fun pitchPanelShowsEmptyStateForVideoOnlySelection() {
        val state = videoOnlyState()
        compose.setContent {
            MaterialTheme {
                NlePitchPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = {},
                )
            }
        }

        compose.onNodeWithTag("nle-pitch-panel").assertExists()
        compose.onNodeWithTag("nle-pitch-empty").performScrollTo().assertExists()
        compose.onNodeWithTag("nle-pitch-field").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-slider").assertDoesNotExist()
        compose.onNodeWithTag("nle-pitch-apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun pitchPanelHintsWhenSelectedAudioClipsHaveDifferentPitches() {
        val source = mediaSource(durationMs = 10_000L)
        val project = nleProjectForSourceWithAudio(source)
        val audio = project.clips.single { it.audioEnabled }
        val projectWithExtraAudio = project.copy(
            tracks = project.tracks + NleTrack("track-audio-2", NleTrackType.AUDIO, "Audio 2"),
            clips = project.clips + audio.copy(
                id = "audio-2",
                trackId = "track-audio-2",
                linkGroupId = null,
                pitch = 2f,
            ),
        )
        val state = audioVideoState(project = projectWithExtraAudio)
        compose.setContent {
            MaterialTheme {
                NlePitchPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = {},
                )
            }
        }

        compose.onNodeWithText("已选音频片段音调不一致，将统一为所设值。", useUnmergedTree = true)
            .performScrollTo()
            .assertExists()
    }

    @Test
    fun durationPanelAlignsFieldsAndPreviewsTrim() {
        val state = durationState()
        var applied: Triple<Long, Long, NleDurationAdjustMode>? = null
        compose.setContent {
            MaterialTheme {
                NleDurationAdjustPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { start, end, mode -> applied = Triple(start, end, mode) },
                )
            }
        }

        compose.onNodeWithTag("nle-duration-panel").assertExists()
        compose.onNodeWithTag("nle-duration-start-field")
            .performScrollTo()
            .assertTextContains("3.00", substring = true)
        compose.onNodeWithTag("nle-duration-end-field")
            .performScrollTo()
            .assertTextContains("6.00", substring = true)
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 3.00 秒 · 速度 1× · 速度不变", substring = true)
        compose.onNodeWithTag("nle-duration-unchanged").performScrollTo().assertExists()
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()

        compose.onNodeWithTag("nle-duration-align-start-playhead").performScrollTo().performClick()
        compose.onNodeWithTag("nle-duration-start-field")
            .performScrollTo()
            .assertTextContains("4.50", substring = true)
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 1.50 秒 · 速度 1× · 速度不变", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsEnabled()

        compose.onNodeWithTag("nle-duration-align-start-prev").performScrollTo().performClick()
        compose.onNodeWithTag("nle-duration-start-field")
            .performScrollTo()
            .assertTextContains("2.00", substring = true)
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 4.00 秒 · 速度 1× · 速度不变", substring = true)

        // Clip a occupies 0–2 s, so aligning b's start to the timeline start overlaps it.
        compose.onNodeWithTag("nle-duration-align-start-zero").performScrollTo().performClick()
        compose.onNodeWithTag("nle-duration-start-field")
            .performScrollTo()
            .assertTextContains("0.00", substring = true)
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("目标区间与同轨其他片段重叠", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("nle-duration-align-start-prev").performScrollTo().performClick()

        compose.onNodeWithTag("nle-duration-align-end-playhead").performScrollTo().performClick()
        compose.onNodeWithTag("nle-duration-end-field")
            .performScrollTo()
            .assertTextContains("4.50", substring = true)
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 2.50 秒", substring = true)

        compose.onNodeWithTag("nle-duration-align-end-next").performScrollTo().performClick()
        compose.onNodeWithTag("nle-duration-end-field")
            .performScrollTo()
            .assertTextContains("7.00", substring = true)
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 5.00 秒", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(Triple(2_000L, 7_000L, NleDurationAdjustMode.TRIM), applied)
        }
    }

    @Test
    fun durationPanelSpeedModePreviewsAndValidatesSpeed() {
        val state = durationState()
        var applied: Triple<Long, Long, NleDurationAdjustMode>? = null
        compose.setContent {
            MaterialTheme {
                NleDurationAdjustPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { start, end, mode -> applied = Triple(start, end, mode) },
                )
            }
        }

        compose.onNodeWithTag("nle-duration-mode-speed").performScrollTo().performClick()
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 3.00 秒 · 速度 1× · 源区间不变", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()

        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("4.50")
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 1.50 秒 · 速度 2× · 源区间不变", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(Triple(3_000L, 4_500L, NleDurationAdjustMode.SPEED), applied)
        }

        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("3.50")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("目标时长对应速度 6.00×，超出 0.25× – 4× 范围", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun durationPanelRejectsOverlapAndInvalidRanges() {
        val state = durationState()
        compose.setContent {
            MaterialTheme {
                NleDurationAdjustPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { _, _, _ -> },
                )
            }
        }

        // Clip c starts at 7 s; ending at 8 s overlaps it.
        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("8.00")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("目标区间与同轨其他片段重叠", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()

        // Negative start.
        compose.onNodeWithTag("nle-duration-start-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-start-field").performTextInput("-1.00")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("起点不能早于时间轴起点（0 秒）", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()

        // 50 ms target is below the 100 ms minimum.
        compose.onNodeWithTag("nle-duration-start-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-start-field").performTextInput("5.95")
        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("6.00")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("片段时长至少需要 100 ms", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun durationPanelRejectsSourceBoundsBeyondRemainingMedia() {
        val state = durationState(includeNextClip = false)
        compose.setContent {
            MaterialTheme {
                NleDurationAdjustPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { _, _, _ -> },
                )
            }
        }

        // Clip b shows source 3–6 s; ending at 10.5 s would need source 3–10.5 s but the source is
        // only 10 s long.
        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("10.50")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("终点超出源媒体范围（剩余源时长不足）", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun durationPanelRejectsStartBeforeSourceBeginning() {
        val state = durationState(clipBSourceStartMs = 0L)
        compose.setContent {
            MaterialTheme {
                NleDurationAdjustPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { _, _, _ -> },
                )
            }
        }

        // Clip b starts at 3 s with source starting at 0; moving the start to 2 s would need source
        // at -1 s.
        compose.onNodeWithTag("nle-duration-start-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-start-field").performTextInput("2.00")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("起点超出源媒体开头（源起点不足）", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun durationPanelGifSupportsTrimOnly() {
        val state = gifDurationState()
        var applied: Triple<Long, Long, NleDurationAdjustMode>? = null
        compose.setContent {
            MaterialTheme {
                NleDurationAdjustPanel(
                    state = state,
                    enabled = true,
                    onDismiss = {},
                    onApply = { start, end, mode -> applied = Triple(start, end, mode) },
                )
            }
        }

        compose.onNodeWithTag("nle-duration-panel").assertExists()
        compose.onNodeWithTag("nle-duration-mode-speed").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("nle-duration-align-start-playhead").assertDoesNotExist()
        compose.onNodeWithTag("nle-duration-start-field")
            .performScrollTo()
            .assertTextContains("1.00", substring = true)
        compose.onNodeWithTag("nle-duration-end-field")
            .performScrollTo()
            .assertTextContains("3.00", substring = true)
        compose.onNodeWithTag("nle-duration-preview")
            .performScrollTo()
            .assertTextContains("结果：时长 2.00 秒 · 速度 1× · GIF 自动首尾相接", substring = true)

        compose.onNodeWithTag("nle-duration-start-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-start-field").performTextInput("0.50")
        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("2.50")
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(Triple(500L, 2_500L, NleDurationAdjustMode.TRIM), applied)
        }

        compose.onNodeWithTag("nle-duration-end-field").performScrollTo().performTextClearance()
        compose.onNodeWithTag("nle-duration-end-field").performTextInput("6.00")
        compose.onNodeWithTag("nle-duration-error")
            .performScrollTo()
            .assertTextContains("源区间需位于 0 – 5000 ms 内", substring = true)
        compose.onNodeWithTag("nle-duration-apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun clipMenuShowsSplitReversePitchAndDurationEntries() {
        val project = nleProjectForSourceWithAudio(mediaSource(durationMs = 10_000L))
        val state = audioVideoState(project = project)
        var speedRequested = false
        var reverseRequested = false
        var pitchRequested = false
        var durationRequested = false
        setTimeline(
            state = state,
            actions = NleTimelineActions(
                onRequestSpeedPanel = { speedRequested = true },
                onRequestReversePanel = { reverseRequested = true },
                onRequestPitchPanel = { pitchRequested = true },
                onRequestDurationPanel = { durationRequested = true },
            ),
        )

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("变速…").assertExists()
        compose.onNodeWithText("倒放…").assertExists()
        compose.onNodeWithText("音调…").assertExists()
        compose.onNodeWithText("时长调整…").assertExists()
        compose.onNodeWithText("精确裁剪…").assertDoesNotExist()
        compose.onNodeWithText("倒放…").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(reverseRequested) }

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("音调…").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(pitchRequested) }

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("时长调整…").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(durationRequested) }

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("变速…").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(speedRequested) }
    }

    @Test
    fun clipMenuHidesPitchForVideoOnlySelection() {
        val project = nleProjectForSource(mediaSource(durationMs = 10_000L, hasAudio = false))
        val state = videoOnlyState(project = project)
        setTimeline(state = state)

        compose.onNodeWithTag("nle-clip-clip-source").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("变速…").assertExists()
        compose.onNodeWithText("倒放…").assertExists()
        compose.onNodeWithText("时长调整…").assertExists()
        compose.onNodeWithText("音调…").assertDoesNotExist()
    }

    @Test
    fun clipMenuHidesReverseAndPitchForGif() {
        val state = gifState()
        val clipId = requireNotNull(state.project).clips.single().id
        setTimeline(state = state)

        compose.onNodeWithTag("nle-clip-$clipId").performTouchInput {
            swipe(start = center, end = center, durationMillis = 800)
        }
        compose.onNodeWithText("变速…").assertExists()
        compose.onNodeWithText("时长调整…").assertExists()
        compose.onNodeWithText("倒放…").assertDoesNotExist()
        compose.onNodeWithText("音调…").assertDoesNotExist()
        compose.onNodeWithText("精确裁剪…").assertDoesNotExist()
    }

    private fun setTimeline(
        state: MediaTrimEditorState,
        actions: NleTimelineActions = NleTimelineActions(),
    ) {
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    NleTimeline(
                        state = state,
                        enabled = true,
                        snappingEnabled = false,
                        pixelsPerMs = 0.02f,
                        actions = actions,
                        restore = NleTimelineRestore(),
                    )
                }
            }
        }
    }

    private fun mediaSource(
        id: String = "source",
        durationMs: Long = 10_000L,
        hasVideo: Boolean = true,
        hasAudio: Boolean = true,
    ): NleMediaSource = NleMediaSource(
        id = id,
        name = "$id.mp4",
        uri = "file:///$id.mp4",
        mime = "video/mp4",
        durationMs = durationMs,
        width = 320,
        height = 180,
        hasVideo = hasVideo,
        hasAudio = hasAudio,
        channelCount = if (hasAudio) 2 else 0,
    )

    private fun videoOnlyState(
        project: NleProject = nleProjectForSource(mediaSource(hasAudio = false)),
    ): MediaTrimEditorState {
        val clip = project.clips.single()
        return MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf(clip.id),
            selectedTrackId = clip.trackId,
            playheadTimelineMs = 1_000L,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
        )
    }

    private fun audioVideoState(
        project: NleProject = nleProjectForSourceWithAudio(mediaSource()),
    ): MediaTrimEditorState = MediaTrimEditorState(
        ready = true,
        project = project,
        selectedClipIds = project.clips.mapTo(mutableSetOf()) { it.id },
        selectedTrackId = project.tracks.first().id,
        playheadTimelineMs = 1_000L,
        width = 320,
        height = 180,
        editorMode = NleEditorMode.EDIT,
    )

    private fun gifState(): MediaTrimEditorState {
        val source = mediaSource(
            id = "gif",
            durationMs = 5_000L,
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

    /**
     * Video project with three clips: a 0–2 s, b 3–6 s (source 3–6 s), c 7–9 s. Clip b is selected
     * and the playhead sits at 4.5 s.
     */
    private fun durationState(
        includeNextClip: Boolean = true,
        clipBSourceStartMs: Long = 3_000L,
    ): MediaTrimEditorState {
        val source = mediaSource(durationMs = 10_000L, hasVideo = true, hasAudio = false)
        val track = NleTrack("track-video", NleTrackType.VIDEO, "Video")
        val clips = buildList {
            add(
                NleClip(
                    id = "clip-a",
                    sourceId = source.id,
                    trackId = track.id,
                    timelineStartMs = 0L,
                    sourceStartMs = 0L,
                    sourceEndMs = 2_000L,
                    videoEnabled = true,
                    audioEnabled = false,
                ),
            )
            add(
                NleClip(
                    id = "clip-b",
                    sourceId = source.id,
                    trackId = track.id,
                    timelineStartMs = 3_000L,
                    sourceStartMs = clipBSourceStartMs,
                    sourceEndMs = clipBSourceStartMs + 3_000L,
                    videoEnabled = true,
                    audioEnabled = false,
                ),
            )
            if (includeNextClip) {
                add(
                    NleClip(
                        id = "clip-c",
                        sourceId = source.id,
                        trackId = track.id,
                        timelineStartMs = 7_000L,
                        sourceStartMs = 0L,
                        sourceEndMs = 2_000L,
                        videoEnabled = true,
                        audioEnabled = false,
                    ),
                )
            }
        }
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = clips,
        )
        return MediaTrimEditorState(
            ready = true,
            project = project,
            selectedClipIds = setOf("clip-b"),
            selectedTrackId = track.id,
            playheadTimelineMs = 4_500L,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
        )
    }

    private fun gifDurationState(): MediaTrimEditorState {
        val source = mediaSource(
            id = "gif",
            durationMs = 5_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val track = NleTrack("track-video", NleTrackType.VIDEO, "Video")
        val clip = NleClip(
            id = "gif-clip",
            sourceId = source.id,
            trackId = track.id,
            timelineStartMs = 0L,
            sourceStartMs = 1_000L,
            sourceEndMs = 3_000L,
            videoEnabled = true,
            audioEnabled = false,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(track),
            clips = listOf(clip),
        )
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
            selectedClipIds = setOf(clip.id),
            selectedTrackId = track.id,
            playheadTimelineMs = 1_000L,
            width = 320,
            height = 180,
            editorMode = NleEditorMode.EDIT,
        )
    }
}
