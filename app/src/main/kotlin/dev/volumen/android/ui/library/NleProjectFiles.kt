@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.volumen.data.settings.SaveFolder
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.model.DownloadOutput
import dev.volumen.model.MediaKind
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class NleVideoCodec { H264, HEVC }

@Serializable
enum class NleGifLoopMode { INFINITE, ONCE, CUSTOM }

/** User-configurable export settings persisted with each project. Zero values mean "automatic". */
@Serializable
data class NleExportOptions(
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Int = 0,
    val videoCodec: NleVideoCodec = NleVideoCodec.H264,
    val videoBitrateKbps: Int = 0,
    val audioBitrateKbps: Int = 192,
    val gifMaxWidth: Int = 0,
    val gifMaxHeight: Int = 0,
    val gifColors: Int = 256,
    val gifLoopMode: NleGifLoopMode = NleGifLoopMode.INFINITE,
    val gifLoopCount: Int = 2,
) {
    fun normalized(projectWidth: Int, projectHeight: Int): NleExportOptions {
        val safeProjectWidth = projectWidth.coerceAtLeast(16)
        val safeProjectHeight = projectHeight.coerceAtLeast(16)
        val targetWidth: Int
        val targetHeight: Int
        when {
            width > 0 && height > 0 -> {
                targetWidth = width.coerceIn(16, 7680).even()
                targetHeight = height.coerceIn(16, 7680).even()
            }
            width > 0 -> {
                targetWidth = width.coerceIn(16, 7680).even()
                targetHeight = (
                    targetWidth.toDouble() * safeProjectHeight / safeProjectWidth
                    ).toInt().coerceIn(16, 7680).even()
            }
            height > 0 -> {
                targetHeight = height.coerceIn(16, 7680).even()
                targetWidth = (
                    targetHeight.toDouble() * safeProjectWidth / safeProjectHeight
                    ).toInt().coerceIn(16, 7680).even()
            }
            else -> {
                targetWidth = 0
                targetHeight = 0
            }
        }
        return copy(
            width = targetWidth,
            height = targetHeight,
            frameRate = if (frameRate > 0) frameRate.coerceIn(12, 120) else 0,
            videoBitrateKbps = if (videoBitrateKbps > 0) {
                videoBitrateKbps.coerceIn(500, 100_000)
            } else {
                0
            },
            audioBitrateKbps = audioBitrateKbps.coerceIn(64, 512),
            gifMaxWidth = if (gifMaxWidth > 0) gifMaxWidth.coerceIn(32, 4096) else 0,
            gifMaxHeight = if (gifMaxHeight > 0) gifMaxHeight.coerceIn(32, 4096) else 0,
            gifColors = gifColors.coerceIn(2, 256),
            gifLoopCount = gifLoopCount.coerceIn(1, 100),
        )
    }

    private fun Int.even(): Int = if (this % 2 == 0) this else this - 1
}

@Serializable
data class NleProjectDocument(
    val formatVersion: Int = 1,
    val id: String,
    val name: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val kind: String = MediaKind.VIDEO.name,
    val project: NleProject,
    val exportOptions: NleExportOptions = NleExportOptions(),
    val playheadTimelineMs: Long = 0L,
    val timelineZoom: Float = 0.055f,
    val timelineCenterMs: Long = 0L,
    val editorMode: NleEditorMode = NleEditorMode.EDIT,
) {
    val mediaKind: MediaKind
        get() = runCatching { MediaKind.valueOf(kind) }.getOrDefault(MediaKind.VIDEO)
}

data class NleProjectSummary(
    val id: String,
    val name: String,
    val fileName: String,
    val updatedAtEpochMs: Long,
    val createdAtEpochMs: Long,
    val kind: MediaKind,
    val durationMs: Long,
    val clipCount: Int,
    val sourceCount: Int,
    val exportOptions: NleExportOptions,
    val playheadTimelineMs: Long,
    val timelineZoom: Float,
    val timelineCenterMs: Long,
    val editorMode: NleEditorMode,
)

data class LoadedNleProject(
    val document: NleProjectDocument,
    val missingSourceNames: List<String>,
)

data class SavedNleProject(
    val summary: NleProjectSummary,
    val document: NleProjectDocument,
)

private val projectJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

internal const val NLE_PROJECT_EXTENSION = ".volumen.json"
private const val PROJECT_DIRECTORY = "Projects"
private const val MAX_PROJECT_NAME_LENGTH = 60
private const val MAX_PROJECT_FILE_BYTES = 16L * 1024L * 1024L

internal fun nleProjectFileStem(name: String): String {
    val cleaned = name.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
        .trim('.', ' ')
        .ifBlank { "未命名项目" }
        .take(MAX_PROJECT_NAME_LENGTH)
    return cleaned.ifBlank { "未命名项目" }
}

internal fun nleProjectFileName(name: String, id: String): String =
    "${nleProjectFileStem(name)}-${id.take(8)}$NLE_PROJECT_EXTENSION"

internal fun nleProjectRelativePath(saveFolder: String): String =
    "Download/${SaveFolder.normalize(saveFolder)}/$PROJECT_DIRECTORY/"

internal fun encodeNleProjectDocument(document: NleProjectDocument): String =
    projectJson.encodeToString(document)

internal fun decodeNleProjectDocument(text: String): NleProjectDocument =
    projectJson.decodeFromString(text)

@Singleton
class NleProjectRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) {
    suspend fun currentSaveFolder(): String = settingsRepository.settings.first().saveFolder

    fun projectsLocationLabel(saveFolder: String): String =
        "Download/${SaveFolder.normalize(saveFolder)}/$PROJECT_DIRECTORY"

    suspend fun listProjects(saveFolder: String? = null): List<NleProjectSummary> = withContext(Dispatchers.IO) {
        val folder = saveFolder ?: currentSaveFolder()
        readAllDocumentsWithNames(folder)
            .map { (document, fileName) ->
                NleProjectSummary(
                    id = document.id,
                    name = document.name,
                    fileName = fileName,
                    updatedAtEpochMs = document.updatedAtEpochMs,
                    createdAtEpochMs = document.createdAtEpochMs,
                    kind = document.mediaKind,
                    durationMs = document.project.durationMs,
                    clipCount = document.project.clips.size,
                    sourceCount = document.project.sources.size,
                    exportOptions = document.exportOptions,
                    playheadTimelineMs = document.playheadTimelineMs,
                    timelineZoom = document.timelineZoom,
                    timelineCenterMs = document.timelineCenterMs,
                    editorMode = document.editorMode,
                )
            }
            .sortedByDescending { it.updatedAtEpochMs }
    }

    suspend fun loadProject(fileName: String): LoadedNleProject = withContext(Dispatchers.IO) {
        val saveFolder = currentSaveFolder()
        val raw = readDocumentText(saveFolder, fileName)
            ?: throw IOException("找不到剪辑项目：$fileName")
        val document = runCatching { decodeNleProjectDocument(raw) }
            .getOrElse { error ->
                throw IOException("项目文件损坏：${error.message ?: "无法解析"}")
            }
        val repaired = repairSources(document, saveFolder)
        LoadedNleProject(
            document = repaired.first,
            missingSourceNames = repaired.second,
        )
    }

    suspend fun saveProject(
        document: NleProjectDocument,
        existingFileName: String? = null,
    ): SavedNleProject = withContext(Dispatchers.IO) {
        val saveFolder = currentSaveFolder()
        val now = System.currentTimeMillis()
        val id = document.id.ifBlank { UUID.randomUUID().toString() }
        val name = document.name.trim().take(MAX_PROJECT_NAME_LENGTH).ifBlank { "未命名项目" }
        val persistedProject = persistImportedSources(document.project, id)
        val normalized = document.copy(
            id = id,
            name = name,
            project = persistedProject,
            updatedAtEpochMs = now,
            createdAtEpochMs = document.createdAtEpochMs.takeIf { it > 0L } ?: now,
            exportOptions = document.exportOptions.normalized(
                persistedProject.width,
                persistedProject.height,
            ),
        )
        val existing = existingFileName?.takeIf { it.isNotBlank() }
        val fileName = existing?.takeIf { readDocumentText(saveFolder, it) != null }
            ?: uniqueProjectFileName(saveFolder, name, id)
        writeDocumentText(saveFolder, fileName, encodeNleProjectDocument(normalized))
        SavedNleProject(
            summary = NleProjectSummary(
                id = normalized.id,
                name = normalized.name,
                fileName = fileName,
                updatedAtEpochMs = normalized.updatedAtEpochMs,
                createdAtEpochMs = normalized.createdAtEpochMs,
                kind = normalized.mediaKind,
                durationMs = normalized.project.durationMs,
                clipCount = normalized.project.clips.size,
                sourceCount = normalized.project.sources.size,
                exportOptions = normalized.exportOptions,
                playheadTimelineMs = normalized.playheadTimelineMs,
                timelineZoom = normalized.timelineZoom,
                timelineCenterMs = normalized.timelineCenterMs,
                editorMode = normalized.editorMode,
            ),
            document = normalized,
        )
    }

    suspend fun renameProject(fileName: String, newName: String): NleProjectSummary = withContext(Dispatchers.IO) {
        val saveFolder = currentSaveFolder()
        val raw = readDocumentText(saveFolder, fileName)
            ?: throw IOException("找不到剪辑项目：$fileName")
        val document = decodeNleProjectDocument(raw)
        val trimmed = newName.trim().take(MAX_PROJECT_NAME_LENGTH)
        if (trimmed.isBlank()) throw IOException("项目名称不能为空")
        val now = System.currentTimeMillis()
        val renamed = document.copy(name = trimmed, updatedAtEpochMs = now)
        val newFileName = if (trimmed == document.name) {
            fileName
        } else {
            uniqueProjectFileName(saveFolder, trimmed, document.id)
        }
        writeDocumentText(saveFolder, newFileName, encodeNleProjectDocument(renamed))
        if (newFileName != fileName) {
            deleteDocument(saveFolder, fileName)
        }
        NleProjectSummary(
            id = renamed.id,
            name = renamed.name,
            fileName = newFileName,
            updatedAtEpochMs = renamed.updatedAtEpochMs,
            createdAtEpochMs = renamed.createdAtEpochMs,
            kind = renamed.mediaKind,
            durationMs = renamed.project.durationMs,
            clipCount = renamed.project.clips.size,
            sourceCount = renamed.project.sources.size,
            exportOptions = renamed.exportOptions,
            playheadTimelineMs = renamed.playheadTimelineMs,
            timelineZoom = renamed.timelineZoom,
            timelineCenterMs = renamed.timelineCenterMs,
            editorMode = renamed.editorMode,
        )
    }

    suspend fun deleteProject(fileName: String) = withContext(Dispatchers.IO) {
        val saveFolder = currentSaveFolder()
        val projectId = readDocumentText(saveFolder, fileName)
            ?.let { raw -> runCatching { decodeNleProjectDocument(raw).id }.getOrNull() }
        deleteDocument(saveFolder, fileName)
        if (!projectId.isNullOrBlank()) {
            // Imported clips are copied into a per-project directory on save; remove them with
            // the project so deleted projects never leave orphaned media behind.
            runCatching { File(context.filesDir, "nle-projects/$projectId").deleteRecursively() }
        }
    }

    private suspend fun repairSources(
        document: NleProjectDocument,
        saveFolder: String,
    ): Pair<NleProjectDocument, List<String>> {
        val missing = mutableListOf<String>()
        val repairedSources = document.project.sources.map { source ->
            val resolved = LibraryMediaResolver.resolveOutput(
                context = context,
                output = DownloadOutput(source.name, source.uri),
                saveFolder = saveFolder,
            )
            if (resolved.uri != source.uri && isReadableUri(resolved.uri)) {
                source.copy(uri = resolved.uri)
            } else {
                if (!isReadableUri(resolved.uri)) missing += source.name
                source
            }
        }
        return if (repairedSources == document.project.sources) {
            document to missing
        } else {
            document.copy(project = document.project.copy(sources = repairedSources)) to missing
        }
    }

    private suspend fun persistImportedSources(project: NleProject, projectId: String): NleProject {
        val cacheRoot = context.cacheDir.absolutePath
        val hasImported = project.sources.any { source ->
            val path = filePathOf(source.uri)
            path != null && path.startsWith(cacheRoot)
        }
        if (!hasImported) return project
        val targetDirectory = File(context.filesDir, "nle-projects/$projectId/media")
        if (!targetDirectory.isDirectory && !targetDirectory.mkdirs()) {
            throw IOException("无法创建项目媒体目录")
        }
        val updated = project.sources.map { source ->
            val path = filePathOf(source.uri)
            if (path == null || !path.startsWith(cacheRoot)) return@map source
            val sourceFile = File(path)
            if (!sourceFile.isFile) return@map source
            val extension = source.name.substringAfterLast('.', "")
                .takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
                ?: sourceFile.extension.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
                ?: "bin"
            val destination = File(targetDirectory, "${source.id}-${source.name.hashCode().toUInt()}.$extension")
            if (!destination.isFile || destination.length() != sourceFile.length()) {
                sourceFile.copyTo(destination, overwrite = true)
            }
            source.copy(uri = Uri.fromFile(destination).toString())
        }
        return project.copy(sources = updated)
    }

    private fun filePathOf(uriString: String): String? = runCatching {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") uri.path else null
    }.getOrNull()

    private fun isReadableUri(uriString: String): Boolean = runCatching {
        val uri = Uri.parse(uriString)
        when (uri.scheme) {
            "file" -> uri.path?.let { File(it).isFile && File(it).canRead() } == true
            "content" -> context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
            else -> false
        }
    }.getOrDefault(false)

    private fun readAllDocumentsWithNames(
        saveFolder: String,
    ): List<Pair<NleProjectDocument, String>> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Query the folder once and stream each row; asking the provider per file would be
            // O(n²) queries when the project list grows.
            return queryProjectRows(saveFolder).mapNotNull { row ->
                val raw = runCatching {
                    context.contentResolver.openInputStream(row.uri)?.use { input ->
                        input.readBytes().decodeToString()
                    }
                }.getOrNull() ?: return@mapNotNull null
                val doc = runCatching { decodeNleProjectDocument(raw) }.getOrNull()
                    ?: return@mapNotNull null
                doc to row.displayName
            }
        }
        val names = findDocumentFileNames(saveFolder)
        return names.mapNotNull { fileName ->
            val raw = readDocumentText(saveFolder, fileName) ?: return@mapNotNull null
            val doc = runCatching { decodeNleProjectDocument(raw) }.getOrNull()
                ?: return@mapNotNull null
            doc to fileName
        }
    }

    private fun findDocumentFileNames(saveFolder: String): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryProjectRows(saveFolder).map { it.displayName }
        } else {
            legacyProjectsDirectory(saveFolder)
                .listFiles()
                ?.filter { it.isFile && it.name.endsWith(NLE_PROJECT_EXTENSION) }
                ?.map { it.name }
                .orEmpty()
        }

    private fun readDocumentText(saveFolder: String, fileName: String): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val row = queryProjectRows(saveFolder).firstOrNull { it.displayName == fileName }
                ?: return null
            runCatching {
                context.contentResolver.openInputStream(row.uri)?.use { input ->
                    input.readBytes().decodeToString()
                }
            }.getOrNull()
        } else {
            readDocumentTextBlocking(saveFolder, fileName)
        }

    private fun readDocumentTextBlocking(saveFolder: String, fileName: String): String? = runCatching {
        val file = File(legacyProjectsDirectory(saveFolder), fileName)
        if (!file.isFile || file.length() > MAX_PROJECT_FILE_BYTES) null
        else file.readText(Charsets.UTF_8)
    }.getOrNull()

    private fun writeDocumentText(saveFolder: String, fileName: String, text: String) {
        if (text.length > MAX_PROJECT_FILE_BYTES) throw IOException("项目文件过大")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rows = queryProjectRows(saveFolder)
            val existing = rows.firstOrNull { it.displayName == fileName }
            if (existing != null) {
                val output = runCatching {
                    context.contentResolver.openOutputStream(existing.uri, "wt")
                }.getOrNull() ?: context.contentResolver.openOutputStream(existing.uri, "w")
                output?.use { stream ->
                    stream.write(text.toByteArray(Charsets.UTF_8))
                } ?: throw IOException("无法写入项目文件")
                return
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, nleProjectRelativePath(saveFolder))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法创建项目文件")
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                    output.write(text.toByteArray(Charsets.UTF_8))
                } ?: throw IOException("无法写入项目文件")
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, done, null, null)
            } catch (error: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw error
            }
        } else {
            val directory = legacyProjectsDirectory(saveFolder).apply { mkdirs() }
            val target = File(directory, fileName)
            val temp = File.createTempFile(".volumen-project-", ".tmp", directory)
            try {
                temp.writeText(text, Charsets.UTF_8)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            } catch (error: Exception) {
                runCatching { temp.delete() }
                throw error
            }
        }
    }

    private fun deleteDocument(saveFolder: String, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val row = queryProjectRows(saveFolder).firstOrNull { it.displayName == fileName } ?: return
            context.contentResolver.delete(row.uri, null, null)
        } else {
            File(legacyProjectsDirectory(saveFolder), fileName).delete()
        }
    }

    private fun uniqueProjectFileName(saveFolder: String, name: String, id: String): String {
        val existing = findDocumentFileNames(saveFolder).toMutableSet()
        val base = nleProjectFileName(name, id)
        if (base !in existing) return base
        val stem = base.removeSuffix(NLE_PROJECT_EXTENSION)
        var index = 2
        while (true) {
            val candidate = "$stem-$index$NLE_PROJECT_EXTENSION"
            if (candidate !in existing) return candidate
            index++
        }
    }

    private fun legacyProjectsDirectory(saveFolder: String): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "${SaveFolder.normalize(saveFolder)}/$PROJECT_DIRECTORY",
    )

    private data class ProjectRow(
        val uri: Uri,
        val displayName: String,
        val modifiedAtEpochMs: Long,
    )

    private fun queryProjectRows(saveFolder: String): List<ProjectRow> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val prefix = nleProjectRelativePath(saveFolder)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
        val rows = mutableListOf<ProjectRow>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '!'",
                arrayOf(escapeProjectLike(prefix) + "%"),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val modifiedIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex).orEmpty()
                    if (!name.endsWith(NLE_PROJECT_EXTENSION)) continue
                    rows += ProjectRow(
                        uri = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            cursor.getLong(idIndex),
                        ),
                        displayName = name,
                        modifiedAtEpochMs = if (cursor.isNull(modifiedIndex)) {
                            0L
                        } else {
                            cursor.getLong(modifiedIndex) * 1_000L
                        },
                    )
                }
            }
        }
        return rows
    }

    private fun escapeProjectLike(value: String): String = buildString(value.length) {
        value.forEach { character ->
            when (character) {
                '!', '%', '_' -> append('!')
            }
            append(character)
        }
    }
}
