package dev.volumen.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.volumen.android.ui.download.FormatSelectionSection
import dev.volumen.model.FormatCategory
import dev.volumen.model.FormatChoice
import dev.volumen.model.FormatGroup
import dev.volumen.model.MediaItem
import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        compose.onNodeWithTag("audio-track:format:a2").performScrollTo().performClick()
        compose.onNodeWithText("selected=format:v,format:a2").assertExists()
        assertEquals("format:v", video.id)
    }

    @Test
    fun imageSelectionSupportsMultipleItemsAndSelectAll() {
        val first = imageChoice("1")
        val second = imageChoice("2")
        val allIds = setOf(first.id, second.id)
        compose.setContent {
            var selectedIds by remember { mutableStateOf(allIds) }
            MaterialTheme {
                FormatSelectionSection(
                    groups = listOf(FormatGroup(FormatCategory.IMAGE, listOf(first, second))),
                    selectedFormat = first,
                    selectedAudioFormat = null,
                    selectedCategory = FormatCategory.IMAGE,
                    customExpanded = false,
                    selectedImageIds = selectedIds,
                    imageItems = listOf(
                        MediaItem("1", "https://example.com/1.jpg", "jpg"),
                        MediaItem("2", "https://example.com/2.jpg", "jpg"),
                    ),
                    onCategory = {},
                    onFormat = {},
                    onAudioFormat = {},
                    onToggleCustom = {},
                    onImageSelected = { choice, selected ->
                        selectedIds = if (selected) selectedIds + choice.id else selectedIds - choice.id
                    },
                    onSelectAllImages = { selected -> selectedIds = if (selected) allIds else emptySet() },
                )
                androidx.compose.material3.Text("selected=${selectedIds.size}")
            }
        }

        compose.onNodeWithText("已选 2 / 2 项").assertExists()
        compose.onNodeWithTag("image-choice:image:1").performClick()
        compose.onNodeWithText("已选 1 / 2 项").assertExists()
        compose.onNodeWithText("selected=1").assertExists()

        compose.onNodeWithText("全选").performClick()
        compose.onNodeWithText("已选 2 / 2 项").assertExists()
        compose.onNodeWithText("取消全选").performClick()
        compose.onNodeWithText("已选 0 / 2 项").assertExists()
        compose.onNodeWithText("selected=0").assertExists()
    }

    @Test
    fun formatCategoriesCanBeSwipedAndSelectedFromTabs() {
        val image = imageChoice("1")
        val video = FormatChoice(
            id = "managed:best",
            category = FormatCategory.VIDEO,
            title = "最佳画质",
            subtitle = "自动",
            selector = "managed:best",
            mediaKind = MediaKind.VIDEO,
        )
        val audio = FormatChoice(
            id = "managed:audio-original",
            category = FormatCategory.AUDIO,
            title = "原始音频",
            subtitle = "不转码",
            selector = "managed:audio-original",
            mediaKind = MediaKind.AUDIO,
        )
        val groups = listOf(
            FormatGroup(FormatCategory.IMAGE, listOf(image)),
            FormatGroup(FormatCategory.VIDEO, listOf(video)),
            FormatGroup(FormatCategory.AUDIO, listOf(audio)),
        )
        compose.setContent {
            var selectedCategory by remember { mutableStateOf(FormatCategory.VIDEO) }
            MaterialTheme {
                FormatSelectionSection(
                    groups = groups,
                    selectedFormat = video,
                    selectedAudioFormat = null,
                    selectedCategory = selectedCategory,
                    customExpanded = false,
                    selectedImageIds = setOf(image.id),
                    onCategory = { selectedCategory = it },
                    onFormat = {},
                    onAudioFormat = {},
                    onToggleCustom = {},
                )
                androidx.compose.material3.Text("category=${selectedCategory.label}")
            }
        }

        compose.onNodeWithText("category=视频").assertExists()
        compose.onNodeWithTag("format-pager").performTouchInput { swipeLeft() }
        compose.onNodeWithText("category=音频").assertExists()
        compose.onNodeWithText("图像 (1)").performClick()
        compose.onNodeWithText("category=图像").assertExists()
    }

    @Test
    fun shortFormatListsDoNotReserveTheMaximumPagerHeight() {
        val video = FormatChoice(
            id = "managed:best",
            category = FormatCategory.VIDEO,
            title = "最佳画质",
            subtitle = "自动",
            selector = "managed:best",
            mediaKind = MediaKind.VIDEO,
        )
        compose.setContent {
            MaterialTheme {
                FormatSelectionSection(
                    groups = listOf(FormatGroup(FormatCategory.VIDEO, listOf(video))),
                    selectedFormat = video,
                    selectedAudioFormat = null,
                    selectedCategory = FormatCategory.VIDEO,
                    customExpanded = false,
                    onCategory = {},
                    onFormat = {},
                    onAudioFormat = {},
                    onToggleCustom = {},
                )
            }
        }

        val height = compose.onNodeWithTag("format-pager").fetchSemanticsNode().boundsInRoot.height
        val maxShortListHeight = 240 * compose.activity.resources.displayMetrics.density
        assertTrue("Pager kept a large empty area: $height", height <= maxShortListHeight)
    }

    private fun imageChoice(id: String) = FormatChoice(
        id = "image:$id",
        category = FormatCategory.IMAGE,
        title = "原图 JPG",
        subtitle = "",
        selector = "direct",
        mediaKind = MediaKind.IMAGE,
        mediaItemId = id,
    )
}
