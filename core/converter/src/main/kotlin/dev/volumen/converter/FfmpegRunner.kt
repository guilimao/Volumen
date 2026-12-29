package dev.volumen.converter

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class FfmpegRunner(private val executable: File) {
    suspend fun run(
        arguments: List<String>,
        outputFile: File,
        outputKind: MediaKind,
        cancellation: ConversionCancellation?,
        timeoutMillis: Long,
        totalDurationMillis: Long?,
        onProgress: (ConversionProgress) -> Unit,
    ): ConversionResult = withContext(Dispatchers.IO) {
        if (timeoutMillis <= 0) {
            throw ConversionException(
                ConversionException.Kind.INVALID_INPUT,
                "timeoutMillis must be greater than zero",
            )
        }
        if (!executable.isFile || !executable.canExecute()) {
            throw ConversionException(
                ConversionException.Kind.FFMPEG_UNAVAILABLE,
                "FFmpeg is missing or not executable at ${executable.absolutePath}",
            )
        }
        if (outputFile.exists()) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file already exists: ${outputFile.absolutePath}",
            )
        }
        if (arguments.isEmpty()) {
            throw ConversionException(
                ConversionException.Kind.PROCESS_FAILED,
                "Refusing to start FFmpeg with an empty argument list",
            )
        }

        val output = outputFile.absoluteFile
        if (output.parentFile == null) {
            throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file has no parent directory",
            )
        }
        val temporaryOutput = temporaryOutputFile(output)
        val invocation = listOf(executable.absolutePath) + arguments.dropLast(1) + temporaryOutput.absolutePath
        val process = try {
            // ProcessBuilder receives a List<String>; there is no shell or command-string parsing.
            ProcessBuilder(invocation)
                .redirectErrorStream(false)
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .start()
        } catch (error: IOException) {
            throw ConversionException(
                ConversionException.Kind.IO_ERROR,
                "Could not start FFmpeg: ${error.message ?: error.javaClass.simpleName}",
                cause = error,
            )
        }
        // Redirecting /dev/null already detaches stdin; closing the pipe is a second guard so
        // FFmpeg can never block waiting for interactive input.
        runCatching { process.outputStream.close() }

        val startedAt = System.nanoTime()
        val parser = FfmpegProgressParser(totalDurationMillis)
        var completed = false
        val terminating = AtomicBoolean(false)
        val stderrText = CompletableDeferred<String>()
        var stdoutJob: Job? = null
        var stderrJob: Job? = null
        try {
            stdoutJob = launch {
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { line ->
                            currentCoroutineContext().ensureActive()
                            parser.parse(line)?.let { progress ->
                                runCatching { onProgress(progress) }
                            }
                        }
                    }
                } catch (error: IOException) {
                    // Closing a pipe while the reader is blocked surfaces as an IOException such as
                    // "read interrupted by close() on another thread". Cancellation, timeout and a
                    // destroyed process are expected endings, not conversion failures.
                    if (shouldPropagateReadError(process, terminating, cancellation)) throw error
                }
            }
            stderrJob = launch {
                val tail = ArrayDeque<String>()
                try {
                    process.errorStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { line ->
                            parser.updateTotalDurationFromStderr(line)
                            tail.addLast(line)
                            if (tail.size > MAX_STDERR_LINES) tail.removeFirst()
                        }
                    }
                } catch (error: IOException) {
                    if (shouldPropagateReadError(process, terminating, cancellation)) throw error
                } finally {
                    stderrText.complete(tail.joinToString("\n"))
                }
            }

            while (process.isAlive) {
                currentCoroutineContext().ensureActive()
                if (cancellation?.isCancelled == true) {
                    throw ConversionException(
                        ConversionException.Kind.CANCELLED,
                        "Conversion was cancelled",
                    )
                }
                val elapsed = (System.nanoTime() - startedAt) / 1_000_000
                if (elapsed >= timeoutMillis) {
                    throw ConversionException(
                        ConversionException.Kind.TIMED_OUT,
                        "Conversion timed out after $timeoutMillis ms",
                    )
                }
                delay(POLL_INTERVAL_MILLIS)
            }

            val exitCode = process.exitValue()
            stdoutJob.join()
            stderrJob.join()
            if (exitCode != 0) {
                throw FfmpegErrorMapper.map(stderrText.await(), exitCode)
            }
            if (!temporaryOutput.isFile) {
                throw ConversionException(
                    ConversionException.Kind.IO_ERROR,
                    "FFmpeg completed without creating an output file",
                )
            }
            if (temporaryOutput.length() <= 0L) {
                throw ConversionException(
                    ConversionException.Kind.IO_ERROR,
                    "FFmpeg completed without producing a non-empty output file",
                )
            }

            try {
                Files.move(temporaryOutput.toPath(), output.toPath())
            } catch (error: FileAlreadyExistsException) {
                throw ConversionException(
                    ConversionException.Kind.INVALID_OUTPUT,
                    "Output file already exists: ${output.absolutePath}",
                    cause = error,
                )
            } catch (error: IOException) {
                throw ConversionException(
                    ConversionException.Kind.IO_ERROR,
                    "Could not publish output file: ${error.message ?: error.javaClass.simpleName}",
                    cause = error,
                )
            }
            completed = true

            val finalDuration = parser.totalDurationMillis
            // The output is already published; a faulty observer must not turn success into failure.
            runCatching {
                onProgress(
                    ConversionProgress(
                        mediaTimeMillis = finalDuration ?: 0,
                        totalDurationMillis = finalDuration,
                        fraction = 1f,
                    ),
                )
            }
            ConversionResult(
                outputFile = output,
                mediaKind = outputKind,
                sizeBytes = output.length(),
                elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000,
            )
        } finally {
            withContext(NonCancellable) {
                terminating.set(true)
                // Stop FFmpeg first: exiting closes the child's pipe ends, so the stdout/stderr
                // readers reach EOF naturally instead of racing a close() from another thread.
                if (process.isAlive) {
                    process.destroyForcibly()
                    runCatching {
                        process.waitFor(PROCESS_EXIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    }
                }
                // Cancel and wait for the reader coroutines before closing the process streams.
                stdoutJob?.cancel()
                stderrJob?.cancel()
                awaitReaders(stdoutJob, stderrJob, READER_DRAIN_TIMEOUT_MILLIS)
                // If a descendant kept the pipes open, unblock the readers by closing the streams
                // only now, then let them observe the expected IOException and finish.
                runCatching { process.inputStream.close() }
                runCatching { process.errorStream.close() }
                runCatching { process.outputStream.close() }
                awaitReaders(stdoutJob, stderrJob, READER_CLOSE_TIMEOUT_MILLIS)
                if (!stderrText.isCompleted) stderrText.complete("")
                if (!completed) {
                    runCatching { temporaryOutput.delete() }
                }
            }
        }
    }

    private fun shouldPropagateReadError(
        process: Process,
        terminating: AtomicBoolean,
        cancellation: ConversionCancellation?,
    ): Boolean = !terminating.get() && process.isAlive && cancellation?.isCancelled != true

    private suspend fun awaitReaders(stdoutJob: Job?, stderrJob: Job?, timeoutMillis: Long) {
        // `isActive` is already false for a cancelled job that is still blocked in a read, so wait
        // for completion rather than activity.
        val jobs = listOfNotNull(stdoutJob, stderrJob).filter { !it.isCompleted }
        if (jobs.isEmpty()) return
        withTimeoutOrNull(timeoutMillis) {
            jobs.forEach { it.join() }
        }
    }

    /**
     * Creates a sibling temporary output name that keeps the extension FFmpeg uses to select the
     * muxer, stays within the filesystem NAME_MAX (255 bytes), and never reuses the final name.
     */
    internal fun temporaryOutputFile(output: File): File {
        val parent = requireNotNull(output.parentFile) { "Output file has no parent directory" }
        val extension = output.extension
        val suffix = if (extension.isEmpty()) "" else ".$extension"
        val unique = UUID.randomUUID().toString().replace("-", "").take(12)
        val prefix = ".volumen-$unique-"
        val base = output.nameWithoutExtension.ifEmpty { "output" }
        val prefixBytes = prefix.toByteArray(Charsets.UTF_8).size
        val suffixBytes = suffix.toByteArray(Charsets.UTF_8).size
        val baseBudget = (MAX_FILE_NAME_BYTES - prefixBytes - suffixBytes).coerceAtLeast(0)
        var name = prefix + truncateUtf8(base, baseBudget) + suffix
        if (name.toByteArray(Charsets.UTF_8).size > MAX_FILE_NAME_BYTES) {
            // A pathological extension cannot fit; keep only a bounded suffix.
            val suffixBudget = (MAX_FILE_NAME_BYTES - prefixBytes).coerceAtLeast(0)
            name = prefix + truncateUtf8(suffix, suffixBudget)
        }
        return File(parent, name)
    }

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        var used = 0
        val builder = StringBuilder()
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val encodedBytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
            if (used + encodedBytes > maxBytes) break
            builder.appendCodePoint(codePoint)
            used += encodedBytes
            index += Character.charCount(codePoint)
        }
        return builder.toString()
    }

    private companion object {
        const val POLL_INTERVAL_MILLIS = 50L
        const val MAX_STDERR_LINES = 200
        const val MAX_FILE_NAME_BYTES = 255
        const val PROCESS_EXIT_TIMEOUT_MILLIS = 1_000L
        const val READER_DRAIN_TIMEOUT_MILLIS = 1_500L
        const val READER_CLOSE_TIMEOUT_MILLIS = 500L
    }
}
