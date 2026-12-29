package dev.volumen.android

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasType
import dev.volumen.android.ui.library.MediaTrimEntryPoint
import dev.volumen.android.ui.library.NleEditorMode
import dev.volumen.android.ui.library.NleExportOptions
import dev.volumen.android.ui.library.NleGifLoopMode
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProjectDocument
import dev.volumen.android.ui.library.NleProjectRepository
import dev.volumen.android.ui.library.NleVideoCodec
import dev.volumen.android.ui.library.nleProjectForSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NleProjectRepositoryTest {
    private lateinit var context: Context
    private lateinit var repository: NleProjectRepository
    private val cleanupFiles = mutableListOf<File>()
    private var savedFileName: String? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        repository = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
            .projectRepository()
    }

    @After
    fun tearDown() = runBlocking {
        savedFileName?.let { fileName ->
            runCatching { repository.deleteProject(fileName) }
        }
        cleanupFiles.forEach { file -> runCatching { file.delete() } }
    }

    @Test
    fun savesListsRenamesLoadsOverwritesAndDeletesProject() = runBlocking {
        val sourceFile = copyAsset("sample.mp4")
        val source = NleMediaSource(
            id = "src-1",
            name = sourceFile.name,
            uri = Uri.fromFile(sourceFile).toString(),
            mime = "video/mp4",
            durationMs = 2_000L,
            width = 1920,
            height = 1080,
            hasVideo = true,
            hasAudio = true,
            channelCount = 2,
        )
        val name = "项目测试 ${System.nanoTime()}"
        val project = nleProjectForSource(source).copy(
            canvasItems = listOf(
                MediaCanvasItem(
                    id = "text-1",
                    type = MediaCanvasType.TEXT,
                    startMs = 100L,
                    endMs = 900L,
                    x = 0.1f,
                    y = 0.2f,
                    width = 0.5f,
                    height = 0.1f,
                    text = "标题",
                ),
            ),
        )
        val document = NleProjectDocument(
            id = UUID.randomUUID().toString(),
            name = name,
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 2_000L,
            kind = "VIDEO",
            project = project,
            exportOptions = NleExportOptions(
                width = 1280,
                height = 720,
                frameRate = 30,
                videoCodec = NleVideoCodec.HEVC,
                videoBitrateKbps = 6_000,
                audioBitrateKbps = 128,
                gifMaxWidth = 480,
                gifLoopMode = NleGifLoopMode.CUSTOM,
                gifLoopCount = 3,
            ),
            playheadTimelineMs = 700L,
            timelineZoom = 0.12f,
            timelineCenterMs = 500L,
            editorMode = NleEditorMode.CANVAS,
        )

        val saved = repository.saveProject(document)
        savedFileName = saved.summary.fileName
        val fileName = saved.summary.fileName
        assertTrue("Unexpected project file name: $fileName", fileName.endsWith(".volumen.json"))
        assertTrue(fileName.startsWith("项目测试"))
        assertEquals(name, saved.summary.name)
        assertEquals(project.durationMs, saved.summary.durationMs)
        assertEquals(project.clips.size, saved.summary.clipCount)
        assertEquals(1, saved.summary.sourceCount)
        assertEquals(NleVideoCodec.HEVC, saved.summary.exportOptions.videoCodec)
        assertEquals(NleEditorMode.CANVAS, saved.summary.editorMode)

        // Imported cache media must be copied into the project directory and persisted by file URI.
        val persistedSource = saved.document.project.sources.single()
        val persistedFile = File(Uri.parse(persistedSource.uri).path.orEmpty())
        assertTrue("Expected persisted media file: ${persistedSource.uri}", persistedFile.isFile)
        assertTrue(persistedFile.absolutePath.startsWith(context.filesDir.absolutePath))
        assertEquals(sourceFile.length(), persistedFile.length())

        val listed = repository.listProjects()
        val listedSummary = listed.single { it.fileName == fileName }
        assertEquals(name, listedSummary.name)
        assertEquals(saved.summary.updatedAtEpochMs, listedSummary.updatedAtEpochMs)
        assertEquals(700L, listedSummary.playheadTimelineMs)
        assertEquals(0.12f, listedSummary.timelineZoom, 0.0001f)
        assertEquals(NleVideoCodec.HEVC, listedSummary.exportOptions.videoCodec)

        val loaded = repository.loadProject(fileName)
        assertTrue(loaded.missingSourceNames.isEmpty())
        assertEquals(saved.document, loaded.document)
        assertEquals(project.canvasItems, loaded.document.project.canvasItems)

        // Saving an existing project must overwrite the same file instead of duplicating it.
        val updated = loaded.document.copy(
            playheadTimelineMs = 1_500L,
            project = loaded.document.project.copy(
                canvasItems = loaded.document.project.canvasItems + MediaCanvasItem(
                    id = "text-2",
                    type = MediaCanvasType.TEXT,
                    startMs = 1_000L,
                    endMs = 1_800L,
                    x = 0.1f,
                    y = 0.6f,
                    width = 0.5f,
                    height = 0.1f,
                    text = "第二段",
                ),
            ),
        )
        val resaved = repository.saveProject(updated, fileName)
        assertEquals(fileName, resaved.summary.fileName)
        assertEquals(1, repository.listProjects().count { it.id == document.id })
        val reloaded = repository.loadProject(fileName)
        assertEquals(1_500L, reloaded.document.playheadTimelineMs)
        assertEquals(2, reloaded.document.project.canvasItems.size)

        val newName = "重命名 ${System.nanoTime()}"
        val renamed = repository.renameProject(fileName, newName)
        savedFileName = renamed.fileName
        assertNotEquals(fileName, renamed.fileName)
        assertEquals(newName, renamed.name)
        val afterRename = repository.listProjects()
        assertTrue(afterRename.none { it.fileName == fileName })
        val renamedSummary = afterRename.single { it.fileName == renamed.fileName }
        assertEquals(newName, renamedSummary.name)
        assertEquals(document.id, renamedSummary.id)
        assertEquals(1, renamedSummary.clipCount)

        repository.deleteProject(renamed.fileName)
        savedFileName = null
        assertTrue(repository.listProjects().none { it.id == document.id })
        assertFalse("Project media directory should be deleted with the project", persistedFile.exists())
    }

    @Test
    fun loadReportsMissingSourcesWithoutDroppingTheProject() = runBlocking {
        val missingName = "missing-${System.nanoTime()}.mp4"
        val source = NleMediaSource(
            id = "src-missing",
            name = missingName,
            uri = Uri.fromFile(File(context.filesDir, missingName)).toString(),
            mime = "video/mp4",
            durationMs = 1_000L,
            hasVideo = true,
            hasAudio = false,
        )
        val document = NleProjectDocument(
            id = UUID.randomUUID().toString(),
            name = "缺失源项目 ${System.nanoTime()}",
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 2L,
            project = nleProjectForSource(source),
        )
        val saved = repository.saveProject(document)
        savedFileName = saved.summary.fileName

        val loaded = repository.loadProject(saved.summary.fileName)
        assertEquals(listOf(missingName), loaded.missingSourceNames)
        assertEquals(source.id, loaded.document.project.sources.single().id)
    }

    private fun copyAsset(name: String): File {
        val destination = File.createTempFile("nle-project-test-", ".${name.substringAfterLast('.')}", context.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        cleanupFiles += destination
        return destination
    }
}
