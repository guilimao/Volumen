package dev.volumen.android

import android.Manifest
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.library.MediaLibraryScanner
import dev.volumen.downloader.EngineEntryPoint
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.MediaKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaScanFlowTest {
    @Test
    fun scansDownloadsIncrementallyAndDoesNotResurrectDeletedRecords() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        grantMediaPermissions(context.packageName)
        val repository = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
            .downloadRepository()
        val folder = "VolumenScanTest-${System.nanoTime()}"
        val uri = createDownload(folder, "scan-${System.nanoTime()}.mp4")
        assertNotNull(uri)
        try {
            val scanner = MediaLibraryScanner(context, repository)
            val first = scanner.scan(folder) {}
            assertEquals(1, first.added)
            assertEquals(0, first.missing)

            val task = repository.observeLibraryTasks().first().single { it.outputUri == uri.toString() }
            assertFalse(repository.observeTasks().first().any { it.id == task.id })
            val second = scanner.scan(folder) {}
            assertEquals(1, second.unchanged)
            assertEquals(0, second.added)

            repository.delete(task.id)
            val third = scanner.scan(folder) {}
            assertEquals(1, third.ignored)
            assertEquals(0, third.added)
            assertFalse(repository.observeLibraryTasks().first().any { it.id == task.id })
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test
    fun nativeRecordDeletedBeforeFirstScanLeavesGlobalTombstone() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        grantMediaPermissions(context.packageName)
        val repository = EntryPointAccessors.fromApplication(context, EngineEntryPoint::class.java)
            .downloadRepository()
        val folder = "VolumenScanTest-${System.nanoTime()}"
        val uri = createDownload(folder, "native-${System.nanoTime()}.mp4")
        assertNotNull(uri)
        try {
            val task = repository.enqueue(
                DownloadRequest(
                    url = "https://example.com/local",
                    formatSelector = "scan-test",
                    formatLabel = "Scan test",
                    title = "Scan test",
                    mediaKind = MediaKind.VIDEO,
                ),
            )
            repository.complete(task.id, listOf(DownloadOutput(uri.lastPathSegment.orEmpty(), uri.toString())))
            repository.delete(task.id)

            val result = MediaLibraryScanner(context, repository).scan(folder) {}
            assertEquals(1, result.ignored)
            assertEquals(0, result.added)
            assertFalse(repository.observeLibraryTasks().first().any { it.id == task.id })
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private fun grantMediaPermissions(packageName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissions.forEach { permission ->
            instrumentation.uiAutomation.executeShellCommand("pm grant $packageName $permission").close()
        }
    }

    private fun createDownload(folder: String, name: String): Uri {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$folder/Video")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw AssertionError("Could not create test download")
        resolver.openOutputStream(uri, "w")?.use { output -> output.write(byteArrayOf(1, 2, 3, 4)) }
            ?: throw AssertionError("Could not write test download")
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }
}
