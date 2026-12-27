package dev.volumen.android

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.volumen.android.ui.library.MediaClipImporter
import dev.volumen.android.ui.library.NleMediaSource
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaClipImporterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val createdUris = mutableListOf<Uri>()
    private val sourceFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        MediaClipImporter.cleanup(context)
    }

    @After
    fun tearDown() {
        MediaClipImporter.cleanup(context)
        createdUris.forEach { uri -> context.contentResolver.delete(uri, null, null) }
        sourceFiles.forEach { file -> file.delete() }
    }

    @Test
    fun importsVideoAssetContentUriWithMetadataAndExactCopy() = runBlocking {
        val uri = publishFixture("sample.mp4", "video/mp4") { output ->
            instrumentation.context.assets.open("sample.mp4").use { input -> input.copyTo(output) }
        }

        val imported = MediaClipImporter.import(context, listOf(uri)).single()

        assertEquals("sample.mp4", imported.name)
        assertEquals("video/mp4", imported.mime)
        assertTrue(imported.hasVideo)
        assertFalse(imported.hasAudio)
        assertEquals(0, imported.channelCount)
        assertEquals(64, imported.width)
        assertEquals(64, imported.height)
        assertTrue("Unexpected video duration: ${imported.durationMs}", abs(imported.durationMs - 1_000) <= 100)
        UUID.fromString(imported.id)

        val copied = importedFile(imported)
        assertEquals("mp4", copied.extension)
        val expected = instrumentation.context.assets.open("sample.mp4").use { it.readBytes() }
        assertArrayEquals(expected, copied.readBytes())
    }

    @Test
    fun importsAudioOnlyWavContentUri() = runBlocking {
        val uri = publishFixture("tone.wav", "audio/wav") { output -> writeWav(output, durationMs = 250) }

        val imported = MediaClipImporter.import(context, listOf(uri)).single()

        assertEquals("tone.wav", imported.name)
        assertTrue(imported.mime.startsWith("audio/"))
        assertFalse(imported.hasVideo)
        assertTrue(imported.hasAudio)
        assertEquals(1, imported.channelCount)
        assertEquals(0, imported.width)
        assertEquals(0, imported.height)
        assertTrue("Unexpected audio duration: ${imported.durationMs}", abs(imported.durationMs - 250) <= 50)

        val copied = importedFile(imported)
        assertEquals("wav", copied.extension)
        assertTrue(copied.readBytes().size > 44)
    }

    @Test
    fun skipsInvalidInputsAndCleanupRemovesWholeImportDirectory() = runBlocking {
        val validUri = publishFixture("sample.mp4", "video/mp4") { output ->
            instrumentation.context.assets.open("sample.mp4").use { input -> input.copyTo(output) }
        }
        val invalidFile = File.createTempFile("nle-invalid-", ".mp4", context.cacheDir)
        sourceFiles += invalidFile
        invalidFile.writeText("not a media file")
        val missingUri = Uri.fromFile(File(context.cacheDir, "missing-${UUID.randomUUID()}.mp4"))

        val imported = MediaClipImporter.import(context, listOf(Uri.fromFile(invalidFile), validUri, missingUri))

        assertEquals(1, imported.size)
        assertTrue(imported.single().hasVideo)
        val importDirectory = File(context.cacheDir, "nle-import")
        assertTrue(importDirectory.isDirectory)
        assertEquals(1, importDirectory.listFiles()?.size)

        MediaClipImporter.cleanup(context)
        assertFalse(importDirectory.exists())
        MediaClipImporter.cleanup(context)
        assertFalse(importDirectory.exists())
    }

    private fun importedFile(imported: NleMediaSource): File {
        val uri = Uri.parse(imported.uri)
        assertEquals("file", uri.scheme)
        val file = File(requireNotNull(uri.path))
        assertTrue("Imported file does not exist: $file", file.isFile)
        assertEquals("nle-import", file.parentFile?.name)
        assertTrue(file.name.matches(Regex("[0-9a-f-]{36}\\.[a-z0-9]{1,8}")))
        return file
    }

    private fun publishFixture(name: String, mimeType: String, write: (OutputStream) -> Unit): Uri {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val file = File.createTempFile("nle-import-test-", ".${name.substringAfterLast('.')}", context.cacheDir)
            sourceFiles += file
            file.outputStream().use(write)
            return Uri.fromFile(file)
        }

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/VolumenNleImportTest")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Unable to create MediaStore fixture")
        createdUris += uri
        try {
            val output = resolver.openOutputStream(uri) ?: error("Unable to open MediaStore fixture")
            output.use(write)
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            assertEquals(1, resolver.update(uri, values, null, null))
            return uri
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun writeWav(output: OutputStream, durationMs: Int) {
        val sampleRate = 8_000
        val channelCount = 1
        val bitsPerSample = 16
        val sampleCount = sampleRate * durationMs / 1_000
        val dataSize = sampleCount * channelCount * bitsPerSample / 8
        output.write("RIFF".toByteArray(Charsets.US_ASCII))
        output.write(intLe(36 + dataSize))
        output.write("WAVE".toByteArray(Charsets.US_ASCII))
        output.write("fmt ".toByteArray(Charsets.US_ASCII))
        output.write(intLe(16))
        output.write(shortLe(1))
        output.write(shortLe(channelCount))
        output.write(intLe(sampleRate))
        output.write(intLe(sampleRate * channelCount * bitsPerSample / 8))
        output.write(shortLe(channelCount * bitsPerSample / 8))
        output.write(shortLe(bitsPerSample))
        output.write("data".toByteArray(Charsets.US_ASCII))
        output.write(intLe(dataSize))
        val samples = ByteArray(dataSize)
        for (index in 0 until sampleCount) {
            val sample = (sin(2.0 * PI * 440.0 * index / sampleRate) * 0.2 * Short.MAX_VALUE).toInt().toShort()
            samples[index * 2] = (sample.toInt() and 0xFF).toByte()
            samples[index * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
        output.write(samples)
        output.flush()
    }

    private fun intLe(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    private fun shortLe(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
    )
}
