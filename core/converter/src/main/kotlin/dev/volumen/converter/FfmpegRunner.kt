package dev.volumen.converter

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        val outputParent = output.parentFile
            ?: throw ConversionException(
                ConversionException.Kind.INVALID_OUTPUT,
                "Output file has no parent directory",
            )
        val temporaryOutput = File(outputParent, ".volumen-${UUID.randomUUID()}-${output.name}")
        val invocation = listOf(executable.absolutePath) + arguments.dropLast(1) + temporaryOutput.absolutePath
        val process = try {
            // ProcessBuilder receives a List<String>; there is no shell or command-string parsing.
            ProcessBuilder(invocation).redirectErrorStream(false).start()
        } catch (error: IOException) {
            throw ConversionException(
                ConversionException.Kind.IO_ERROR,
                "Could not start FFmpeg: ${error.message ?: error.javaClass.simpleName}",
                cause = error,
            )
        }

        val startedAt = System.nanoTime()
        val parser = FfmpegProgressParser(totalDurationMillis)
        var completed = false
        try {
            val stderrText = CompletableDeferred<String>()
            val stdoutJob = launch {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { line ->
                        currentCoroutineContext().ensureActive()
                        parser.parse(line)?.let(onProgress)
                    }
                }
            }
            val stderrJob = launch {
                val tail = ArrayDeque<String>()
                process.errorStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { line ->
                        parser.updateTotalDurationFromStderr(line)
                        tail.addLast(line)
                        if (tail.size > MAX_STDERR_LINES) tail.removeFirst()
                    }
                }
                stderrText.complete(tail.joinToString("\n"))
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
            onProgress(
                ConversionProgress(
                    mediaTimeMillis = finalDuration ?: 0,
                    totalDurationMillis = finalDuration,
                    fraction = 1f,
                ),
            )
            ConversionResult(
                outputFile = output,
                mediaKind = outputKind,
                sizeBytes = output.length(),
                elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000,
            )
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                runCatching { process.waitFor(1, TimeUnit.SECONDS) }
            }
            if (!completed) {
                runCatching { temporaryOutput.delete() }
            }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MILLIS = 50L
        const val MAX_STDERR_LINES = 200
    }
}
