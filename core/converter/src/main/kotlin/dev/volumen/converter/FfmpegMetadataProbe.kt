package dev.volumen.converter

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Best-effort, read-only metadata probing using the same FFmpeg executable as conversions. */
internal class FfmpegMetadataProbe(private val executable: File) {
    suspend fun probe(
        input: File,
        cancellation: ConversionCancellation?,
        timeoutMillis: Long,
    ): MediaMetadata? = probeInternal(input, cancellation, timeoutMillis)?.metadata

    /**
     * Reads the container duration even for audio-only inputs, which have no video stream and
     * therefore no [MediaMetadata]. Used by audio fade-out.
     */
    suspend fun probeDuration(
        input: File,
        cancellation: ConversionCancellation?,
        timeoutMillis: Long,
    ): Double? = probeInternal(input, cancellation, timeoutMillis)?.durationSeconds

    private data class ProbeResult(
        val metadata: MediaMetadata?,
        val durationSeconds: Double?,
    )

    private suspend fun probeInternal(
        input: File,
        cancellation: ConversionCancellation?,
        timeoutMillis: Long,
    ): ProbeResult? = withContext(Dispatchers.IO) {
        if (cancellation?.isCancelled == true || timeoutMillis <= 0) return@withContext null
        if (!input.isFile || !input.canRead() || !executable.isFile || !executable.canExecute()) {
            return@withContext null
        }
        try {
            val process = try {
                ProcessBuilder(
                    executable.absolutePath,
                    "-nostdin",
                    "-hide_banner",
                    "-i",
                    input.absolutePath,
                ).redirectErrorStream(false)
                    .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                    .start()
            } catch (error: IOException) {
                return@withContext null
            } catch (error: SecurityException) {
                return@withContext null
            }
            runCatching { process.outputStream.close() }
            val startedAt = System.nanoTime()
            val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            coroutineScope {
                val stdoutJob = launch(Dispatchers.IO) {
                    runCatching { process.inputStream.use { stream -> drain(stream) } }
                }
                val stderrText = CompletableDeferred<String>()
                val stderrJob = launch(Dispatchers.IO) {
                    stderrText.complete(readBounded(process.errorStream, cancellation))
                }
                try {
                    while (process.isAlive) {
                        if (cancellation?.isCancelled == true) return@coroutineScope null
                        if (System.nanoTime() - startedAt >= timeoutNanos) return@coroutineScope null
                        delay(PROCESS_POLL_MILLIS)
                    }
                    val elapsedNanos = System.nanoTime() - startedAt
                    if (elapsedNanos >= timeoutNanos) return@coroutineScope null
                    val remainingMillis = TimeUnit.NANOSECONDS.toMillis(timeoutNanos - elapsedNanos).coerceAtLeast(1L)
                    withTimeoutOrNull(remainingMillis) {
                        stderrJob.join()
                        stdoutJob.join()
                    } ?: return@coroutineScope null
                    if (cancellation?.isCancelled == true) return@coroutineScope null
                    val text = stderrText.await()
                    val metadata = FfmpegMetadataParser.parse(text)?.let { parsed ->
                        val stillImage = isStillImage(input)
                        parsed.copy(
                            // Image demuxers often invent a nominal fps. It is not an intrinsic frame rate.
                            fps = parsed.fps.takeUnless { stillImage },
                            isStillImage = stillImage,
                        )
                    }
                    val duration = FfmpegMetadataParser.parseDuration(text) ?: metadata?.durationSeconds
                    if (metadata == null && duration == null) null else ProbeResult(metadata, duration)
                } finally {
                    if (process.isAlive) {
                        process.destroyForcibly()
                        runCatching { process.waitFor(1, TimeUnit.SECONDS) }
                    }
                    runCatching { process.inputStream.close() }
                    runCatching { process.errorStream.close() }
                    runCatching { process.outputStream.close() }
                    stdoutJob.cancel()
                    stderrJob.cancel()
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        } catch (error: OutOfMemoryError) {
            null
        }
    }

    private fun drain(stream: InputStream) {
        val buffer = ByteArray(DRAIN_BUFFER_BYTES)
        while (stream.read(buffer) >= 0) {
            // Discard stdout; the probe banner is written to stderr.
        }
    }

    /**
     * Drains stderr while retaining at most [MAX_STDERR_CHARS] of complete lines. Individual
     * lines longer than [MAX_STDERR_LINE_CHARS] are discarded so attacker-controlled metadata
     * can never grow memory or hide the real banner behind an unbounded read.
     */
    private fun readBounded(stream: InputStream, cancellation: ConversionCancellation?): String {
        val lines = ArrayDeque<String>()
        var totalChars = 0
        val line = StringBuilder()
        var discardingLine = false
        fun commitLine() {
            if (!discardingLine && line.isNotEmpty()) {
                val text = line.toString()
                val cost = text.length + 1
                while (lines.isNotEmpty() && totalChars + cost > MAX_STDERR_CHARS) {
                    totalChars -= lines.removeFirst().length + 1
                }
                if (cost <= MAX_STDERR_CHARS) {
                    lines.addLast(text)
                    totalChars += cost
                }
            }
            line.setLength(0)
            discardingLine = false
        }
        try {
            stream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(READ_BUFFER_CHARS)
                while (true) {
                    if (cancellation?.isCancelled == true) break
                    val count = reader.read(buffer)
                    if (count < 0) break
                    for (index in 0 until count) {
                        when (val character = buffer[index]) {
                            '\n' -> commitLine()
                            '\r' -> Unit
                            else -> when {
                                discardingLine -> Unit
                                line.length >= MAX_STDERR_LINE_CHARS -> {
                                    line.setLength(0)
                                    discardingLine = true
                                }
                                else -> line.append(character)
                            }
                        }
                    }
                }
            }
            commitLine()
        } catch (error: IOException) {
            // Return the bounded prefix already collected when the process pipe closes.
        } catch (error: Exception) {
            // Malformed metadata must never escape probe().
        }
        return lines.joinToString("\n")
    }

    private fun isStillImage(input: File): Boolean = when (input.extension.lowercase(Locale.US)) {
        // The bundled FFmpeg has no animated WebP demuxer, so all WebP inputs are stills.
        "jpg", "jpeg", "bmp", "webp" -> true
        "png" -> !ConversionFiles.isAnimatedPng(input)
        else -> false
    }

    private companion object {
        const val PROCESS_POLL_MILLIS = 10L
        const val MAX_STDERR_CHARS = 256 * 1024
        const val MAX_STDERR_LINE_CHARS = 16 * 1024
        const val READ_BUFFER_CHARS = 8 * 1024
        const val DRAIN_BUFFER_BYTES = 8 * 1024
    }
}
