package dev.volumen.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.volumen.android.ui.download.FormatSelectionSection
import dev.volumen.model.FormatCategory
import dev.volumen.model.FormatChoice
import dev.volumen.model.FormatGroup
import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormatSelectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<MediaDetailsTestActivity>()

    @Test
    fun audioSelectionDoesNotReplaceVideoSelection() {
        val video = FormatChoice(
            id = "format:v",
            category = FormatCategory.VIDEO,
            title = "720p MP4",
            subtitle = "无音轨",
            selector = "v",
            mediaKind = MediaKind.VIDEO,
            needsAudio = true,
        )
        val firstAudio = FormatChoice(
            id = "format:a1",
            category = FormatCategory.AUDIO,
            title = "M4A 音轨",
            subtitle = "128k",
            selector = "a1",
            mediaKind = MediaKind.AUDIO,
        )
        val secondAudio = firstAudio.copy(id = "format:a2", title = "WebM 音轨", selector = "a2")
        val groups = listOf(
            FormatGroup(FormatCategory.VIDEO, emptyList(), listOf(video)),
            FormatGroup(FormatCategory.AUDIO, emptyList(), listOf(firstAudio, secondAudio)),
        )
        compose.setContent {
            var selectedVideo by remember { mutableStateOf(video) }
            var selectedAudio by remember { mutableStateOf(firstAudio) }
            MaterialTheme {
                FormatSelectionSection(
                    groups = groups,
                    selectedFormat = selectedVideo,
                    selectedAudioFormat = selectedAudio,
                    selectedCategory = FormatCategory.VIDEO,
                    customExpanded = true,
                    onCategory = {},
                    onFormat = { selectedVideo = it },
                    onAudioFormat = { selectedAudio = it },
                    onToggleCustom = {},
                )
                androidx.compose.material3.Text("selected=${selectedVideo.id},${selectedAudio.id}")
            }
        }
        compose.onNodeWithText("WebM 音轨").performClick()
        compose.onNodeWithText("selected=format:v,format:a2").assertExists()
        assertEquals("format:v", video.id)
    }
}
