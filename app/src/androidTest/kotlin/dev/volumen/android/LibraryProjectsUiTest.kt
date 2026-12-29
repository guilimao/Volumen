package dev.volumen.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.volumen.android.ui.library.LibraryProjectsPane
import dev.volumen.android.ui.library.LibraryProjectsState
import dev.volumen.android.ui.library.LibraryTab
import dev.volumen.android.ui.library.LibraryTabRow
import dev.volumen.android.ui.library.NewProjectDialog
import dev.volumen.android.ui.library.NleEditorMode
import dev.volumen.android.ui.library.NleExportOptions
import dev.volumen.android.ui.library.NleProjectSummary
import dev.volumen.android.ui.library.RenameProjectDialog
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryProjectsUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MediaDetailsTestActivity>()

    @Test
    fun projectsPaneShowsMetadataAndInvokesEveryAction() {
        val project = projectSummary(id = "p1", name = "旅行剪辑", fileName = "旅行剪辑-p1.volumen.json")
        var opened: String? = null
        var renamed: NleProjectSummary? = null
        var deleted: NleProjectSummary? = null
        var refreshed = false
        var newProject = false
        compose.setContent {
            MaterialTheme {
                LibraryProjectsPane(
                    state = LibraryProjectsState(
                        loaded = true,
                        projects = listOf(project),
                        locationLabel = "Download/Volumen/Projects",
                    ),
                    onRefresh = { refreshed = true },
                    onNewProject = { newProject = true },
                    onOpenProject = { opened = it },
                    onRenameProject = { renamed = it },
                    onDeleteProject = { deleted = it },
                )
            }
        }

        compose.onNodeWithText("旅行剪辑").assertIsDisplayed()
        compose.onNodeWithText("共 1 个剪辑项目").assertIsDisplayed()
        compose.onNodeWithText("Download/Volumen/Projects").assertIsDisplayed()
        compose.onNodeWithText("视频 · 00:12.0").assertIsDisplayed()
        compose.onNodeWithText("2 个片段 · 1 个素材").assertIsDisplayed()

        compose.onNodeWithTag("library-project-p1").performClick()
        compose.runOnIdle { assertEquals("旅行剪辑-p1.volumen.json", opened) }

        compose.onNodeWithTag("library-project-rename-p1").performClick()
        compose.runOnIdle { assertEquals("p1", renamed?.id) }

        compose.onNodeWithTag("library-project-delete-p1").performClick()
        compose.runOnIdle { assertEquals("p1", deleted?.id) }

        compose.onNodeWithTag("library-refresh-projects").performClick()
        compose.onNodeWithTag("library-new-project").performClick()
        compose.runOnIdle {
            assertTrue(refreshed)
            assertTrue(newProject)
        }
    }

    @Test
    fun emptyProjectsPaneExplainsHowToCreateTheFirstProject() {
        var newProject = false
        compose.setContent {
            MaterialTheme {
                LibraryProjectsPane(
                    state = LibraryProjectsState(
                        loaded = true,
                        locationLabel = "Download/Volumen/Projects",
                    ),
                    onRefresh = {},
                    onNewProject = { newProject = true },
                    onOpenProject = {},
                    onRenameProject = {},
                    onDeleteProject = {},
                )
            }
        }

        compose.onNodeWithText("还没有剪辑项目").assertIsDisplayed()
        compose.onNodeWithText("新建项目").performClick()
        compose.runOnIdle { assertTrue(newProject) }
    }

    @Test
    fun newProjectDialogListsOnlyVideoAndGifMedia() {
        val tasks = listOf(
            mediaTask("video-1", "旅行视频", MediaKind.VIDEO, "clip.mp4"),
            mediaTask("gif-1", "表情动图", MediaKind.GIF, "anim.gif"),
            mediaTask("audio-1", "背景音乐", MediaKind.AUDIO, "song.mp3"),
            mediaTask("image-1", "封面图", MediaKind.IMAGE, "photo.jpg"),
        )
        var pickedTask: DownloadTask? = null
        var pickedOutput: DownloadOutput? = null
        compose.setContent {
            MaterialTheme {
                NewProjectDialog(
                    completed = tasks,
                    onDismiss = {},
                    onPick = { task, output ->
                        pickedTask = task
                        pickedOutput = output
                    },
                )
            }
        }

        compose.onNodeWithText("clip.mp4").assertIsDisplayed()
        compose.onNodeWithText("anim.gif").assertIsDisplayed()
        compose.onNodeWithText("song.mp3").assertDoesNotExist()
        compose.onNodeWithText("photo.jpg").assertDoesNotExist()

        compose.onNodeWithText("clip.mp4").performClick()
        compose.runOnIdle {
            assertEquals("video-1", pickedTask?.id)
            assertEquals("clip.mp4", pickedOutput?.name)
        }
    }

    @Test
    fun renameDialogRequiresAChangedNonBlankName() {
        val project = projectSummary(id = "p2", name = "旧名字", fileName = "旧名字-p2.volumen.json")
        var confirmed: String? = null
        compose.setContent {
            MaterialTheme {
                RenameProjectDialog(
                    project = project,
                    onDismiss = {},
                    onConfirm = { confirmed = it },
                )
            }
        }

        compose.onNodeWithTag("library-rename-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("library-rename-field").performTextClearance()
        compose.onNodeWithTag("library-rename-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("library-rename-field").performTextInput("新名字")
        compose.onNodeWithTag("library-rename-confirm").performClick()
        compose.runOnIdle { assertEquals("新名字", confirmed) }
    }

    @Test
    fun tabRowSwitchesBetweenProjectsAndMediaList() {
        var selected = LibraryTab.PROJECTS
        compose.setContent {
            MaterialTheme {
                LibraryTabRow(
                    selected = selected,
                    onSelect = { selected = it },
                )
            }
        }

        compose.onNodeWithTag("library-tab-projects").assertIsDisplayed()
        compose.onNodeWithTag("library-tab-media").performClick()
        compose.runOnIdle {
            assertEquals(LibraryTab.MEDIA, selected)
            assertFalse(selected == LibraryTab.PROJECTS)
        }
    }

    private fun projectSummary(
        id: String,
        name: String,
        fileName: String,
    ): NleProjectSummary = NleProjectSummary(
        id = id,
        name = name,
        fileName = fileName,
        updatedAtEpochMs = 1_700_000_000_000L,
        createdAtEpochMs = 1_600_000_000_000L,
        kind = MediaKind.VIDEO,
        durationMs = 12_000L,
        clipCount = 2,
        sourceCount = 1,
        exportOptions = NleExportOptions(),
        playheadTimelineMs = 0L,
        timelineZoom = 0.055f,
        timelineCenterMs = 0L,
        editorMode = NleEditorMode.EDIT,
    )

    private fun mediaTask(
        id: String,
        title: String,
        kind: MediaKind,
        vararg outputs: String,
    ): DownloadTask = DownloadTask(
        id = id,
        request = DownloadRequest(
            url = "https://example.com/$id",
            formatSelector = "best",
            formatLabel = "MP4",
            title = title,
            mediaKind = kind,
        ),
        status = DownloadStatus.COMPLETED,
        outputName = outputs.firstOrNull(),
        outputUri = "",
        outputs = outputs.map { name -> DownloadOutput(name, "") },
        createdAtEpochMs = 1L,
        completedAtEpochMs = 2L,
    )
}
