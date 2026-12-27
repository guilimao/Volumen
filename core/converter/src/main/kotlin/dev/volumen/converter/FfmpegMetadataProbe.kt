package dev.volumen.converter

import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
    ): MediaMetadata? = withContext(Dispatchers.IO) {
        if (cancellation?.isCancelled == true || timeoutMillis <= 0) return@withContext null
        if (!input.isFile || !input.canRead() || !executable.isFile || !executable.canExecute()) {
            return@withContext null
        }

        val process = try {
            ProcessBuilder(
                executable.absolutePath,
                "-hide_banner",
                "-i",
                input.absolutePath,
            ).redirectErrorStream(false).start()
        } catch (error: IOException) {
            return@withContext null
        } catch (error: SecurityException) {
            return@withContext null
        }

        coroutineScope {
            val stdoutJob = launch(Dispatchers.IO) {
                runCatching { process.inputStream.use { inputStream -> inputStream.readBytes() } }
            }
            val stderr = async(Dispatchers.IO) {
                process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            try {
                val text = withTimeoutOrNull(timeoutMillis) { stderr.await() } ?: return@coroutineScope null
                withTimeoutOrNull(PROCESS_EXIT_TIMEOUT_MILLIS) {
                    while (process.isAlive) delay(PROCESS_POLL_MILLIS)
                } ?: return@coroutineScope null
                if (cancellation?.isCancelled == true) return@coroutineScope null
                val metadata = FfmpegMetadataParser.parse(text) ?: return@coroutineScope null
                val stillImage = isStillImage(input, metadata.durationSeconds)
                metadata.copy(
                    // Image demuxers often invent a nominal fps. It is not an intrinsic frame rate.
                    fps = metadata.fps.takeUnless { stillImage },
                    isStillImage = stillImage,
                )
            } finally {
                if (process.isAlive) {
                    process.destroyForcibly()
                    runCatching { process.waitFor(1, TimeUnit.SECONDS) }
                }
                stdoutJob.cancel()
                stderr.cancel()
            }
        }
    }

    private fun isStillImage(input: File, durationSeconds: Double?): Boolean {
        val extension = input.extension.lowercase(Locale.US)
        if (extension in ALWAYS_STILL_IMAGE_EXTENSIONS) return extension != "png" || !ConversionFiles.isAnimatedPng(input)
        if (extension != "webp") return false
        // Animated WebP files have a real duration even though they use the same extension as stills.
        return durationSeconds == null || durationSeconds <= 0
    }

    private companion object {
        const val PROCESS_EXIT_TIMEOUT_MILLIS = 5_000L
        const val PROCESS_POLL_MILLIS = 10L
        val ALWAYS_STILL_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "bmp")
    }
}
