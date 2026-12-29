package dev.volumen.converter

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class FfmpegRunnerTest {
    private val runner = FfmpegRunner(File("/nonexistent/libffmpeg.so"))

    @Test
    fun `temporary output stays within NAME_MAX and keeps the extension`() {
        val output = File("/output/" + "a".repeat(240) + ".mp4")

        val temporary = runner.temporaryOutputFile(output)

        assertEquals(output.parentFile, temporary.parentFile)
        assertEquals("mp4", temporary.extension)
        assertTrue(temporary.name.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(temporary.name.startsWith(".volumen-"))
        assertNotEquals(output.name, temporary.name)
    }

    @Test
    fun `temporary output truncates multibyte names without splitting characters`() {
        val output = File("/output/" + "\u5e27".repeat(120) + ".png")

        val temporary = runner.temporaryOutputFile(output)
        val bytes = temporary.name.toByteArray(Charsets.UTF_8)

        assertEquals("png", temporary.extension)
        assertTrue(bytes.size <= 255)
        assertEquals(temporary.name, String(bytes, Charsets.UTF_8))
        assertTrue(temporary.name.none { it == '\uFFFD' })
    }

    @Test
    fun `temporary output keeps a readable suffix of the final name`() {
        val temporary = runner.temporaryOutputFile(File("/output/clip.mp4"))

        assertTrue(temporary.name.endsWith("-clip.mp4"))
    }

    @Test
    fun `cancelling a running process reports cancellation without pipe close noise`() = runBlocking {
        assumeTrue("POSIX shell required", File("/bin/sh").canExecute())
        val directory = Files.createTempDirectory("ffmpeg-runner-cancel").toFile()
        try {
            val output = File(directory, "out.mp4")
            val cancellation = ConversionCancellation()
            val canceller = launch(Dispatchers.Default) {
                delay(150)
                cancellation.cancel()
            }
            val error = runCatching {
                FfmpegRunner(File("/bin/sh")).run(
                    arguments = listOf("-c", STREAMING_SCRIPT, output.absolutePath),
                    outputFile = output,
                    outputKind = MediaKind.VIDEO,
                    cancellation = cancellation,
                    timeoutMillis = 10_000,
                    totalDurationMillis = 10_000,
                    onProgress = {},
                )
            }.exceptionOrNull()
            canceller.join()

            val cancellationError = error as? ConversionException
                ?: error("Expected ConversionException, got $error")
            assertEquals(ConversionException.Kind.CANCELLED, cancellationError.kind)
            assertFalse(cancellationError.message.orEmpty().contains("read interrupted"))
            assertFalse(cancellationError.message.orEmpty().contains("Stream closed"))
            assertFalse(output.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `cancelling the calling coroutine surfaces cancellation rather than a reader failure`() = runBlocking {
        assumeTrue("POSIX shell required", File("/bin/sh").canExecute())
        val directory = Files.createTempDirectory("ffmpeg-runner-job-cancel").toFile()
        try {
            val output = File(directory, "out.mp4")
            val failure = AtomicReference<Throwable?>(null)
            val job = launch(Dispatchers.Default) {
                try {
                    FfmpegRunner(File("/bin/sh")).run(
                        arguments = listOf("-c", STREAMING_SCRIPT, output.absolutePath),
                        outputFile = output,
                        outputKind = MediaKind.VIDEO,
                        cancellation = null,
                        timeoutMillis = 10_000,
                        totalDurationMillis = 10_000,
                        onProgress = {},
                    )
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }
            delay(150)
            job.cancel()
            job.join()

            val error = failure.get()
            assertTrue("Expected cancellation, got $error", error is CancellationException)
            assertFalse(error?.message.orEmpty().contains("read interrupted"))
            assertFalse(output.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `timeout reports timed out without reader noise`() = runBlocking {
        assumeTrue("POSIX shell required", File("/bin/sh").canExecute())
        val directory = Files.createTempDirectory("ffmpeg-runner-timeout").toFile()
        try {
            val output = File(directory, "out.mp4")
            val error = runCatching {
                FfmpegRunner(File("/bin/sh")).run(
                    arguments = listOf("-c", STREAMING_SCRIPT, output.absolutePath),
                    outputFile = output,
                    outputKind = MediaKind.VIDEO,
                    cancellation = null,
                    timeoutMillis = 200,
                    totalDurationMillis = 10_000,
                    onProgress = {},
                )
            }.exceptionOrNull()

            val timeoutError = error as? ConversionException
                ?: error("Expected ConversionException, got $error")
            assertEquals(ConversionException.Kind.TIMED_OUT, timeoutError.kind)
            assertFalse(timeoutError.message.orEmpty().contains("read interrupted"))
            assertFalse(output.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `successful run publishes output after draining readers`() = runBlocking {
        assumeTrue("POSIX shell required", File("/bin/sh").canExecute())
        val directory = Files.createTempDirectory("ffmpeg-runner-success").toFile()
        try {
            val output = File(directory, "out.mp4")
            val progress = mutableListOf<ConversionProgress>()
            val result = FfmpegRunner(File("/bin/sh")).run(
                arguments = listOf("-c", SUCCESS_SCRIPT, output.absolutePath),
                outputFile = output,
                outputKind = MediaKind.VIDEO,
                cancellation = null,
                timeoutMillis = 10_000,
                totalDurationMillis = 1_000,
                onProgress = { progress += it },
            )

            assertTrue(output.isFile)
            assertEquals("fake-output", output.readText())
            assertEquals(MediaKind.VIDEO, result.mediaKind)
            assertEquals(output.length(), result.sizeBytes)
            assertEquals(1f, progress.last().fraction)
        } finally {
            directory.deleteRecursively()
        }
    }

    private companion object {
        // The runner appends its temporary output path as the final argument, so `$0` is that path.
        val STREAMING_SCRIPT = """
            i=0
            while [ "${'$'}i" -lt 200 ]; do
              echo "frame=${'$'}i time=00:00:01.00 speed=1x"
              echo "frame=${'$'}i time=00:00:01.00 speed=1x" >&2
              i=$((i + 1))
              sleep 0.02
            done
        """.trimIndent()

        val SUCCESS_SCRIPT = """
            printf 'fake-output' > "${'$'}0"
            echo "frame=1 time=00:00:01.00 speed=1x"
            echo "frame=1 time=00:00:01.00 speed=1x" >&2
        """.trimIndent()
    }
}
