package dev.volumen.android.ui.library

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.provider.OpenableColumns
import dev.volumen.model.DownloadOutput
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import pl.droidsonroids.gif.GifDrawable
import pl.droidsonroids.gif.GifError
import pl.droidsonroids.gif.GifIOException

/**
 * A GIF input that is read from its original location instead of being copied into the app cache.
 *
 * GIF decoding needs random access to the source, so content URIs prefer
 * `GifDrawable(ContentResolver, Uri)`, which opens a provider file descriptor and hands it directly
 * to the native decoder. Providers that do not expose a file descriptor fall back to a plain fd or
 * a stream, still without staging a temporary file.
 */
internal sealed class GifSource {
    /** A user-facing name for the source, used when the caller has no DownloadOutput name. */
    abstract val displayName: String

    /** True when the source can be opened for reading right now. */
    abstract fun exists(): Boolean

    /** Best-effort byte length, or null when the provider does not expose a size. */
    abstract fun sizeBytes(): Long?

    /** Opens a fresh byte stream. The caller owns and closes it. */
    abstract fun openInputStream(): InputStream?

    /** Creates a GifDrawable backed by this source. The caller must recycle it. */
    abstract fun openDrawable(): GifDrawable

    data class LocalFile(val file: File) : GifSource() {
        override val displayName: String
            get() = file.name

        override fun exists(): Boolean = file.isFile

        override fun sizeBytes(): Long? = if (file.isFile) file.length() else null

        override fun openInputStream(): InputStream? = if (file.isFile) file.inputStream() else null

        override fun openDrawable(): GifDrawable = GifDrawable(file)
    }

    class ContentUri(
        val uri: Uri,
        private val resolver: ContentResolver,
    ) : GifSource() {
        override val displayName: String by lazy {
            queryDisplayName()
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "source.gif"
        }

        override fun exists(): Boolean =
            openQuietly { resolver.openAssetFileDescriptor(uri, "r")?.use { true } } == true ||
                openQuietly { resolver.openFileDescriptor(uri, "r")?.use { true } } == true ||
                openQuietly { resolver.openInputStream(uri)?.use { true } } == true

        override fun sizeBytes(): Long? {
            val fromColumns = openQuietly {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index)
                }
            }
            if (fromColumns != null && fromColumns >= 0L) return fromColumns
            val fromDescriptor = openQuietly {
                resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                    descriptor.length.takeIf { it >= 0L }
                }
            }
            if (fromDescriptor != null) return fromDescriptor
            return openQuietly {
                resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                    descriptor.statSize.takeIf { it >= 0L }
                }
            }
        }

        override fun openInputStream(): InputStream? = resolver.openInputStream(uri)

        override fun openDrawable(): GifDrawable = try {
            // Opens an AssetFileDescriptor and passes its native fd to the decoder; no cache copy.
            GifDrawable(resolver, uri)
        } catch (error: GifIOException) {
            // A provider may hand out a pipe-backed descriptor that the native decoder cannot seek.
            // Invalid GIF bytes, on the other hand, would fail the same way through any source.
            if (isOpenFailure(error)) openDrawableFallback(error) else throw error
        } catch (error: IOException) {
            openDrawableFallback(error)
        } catch (error: UnsupportedOperationException) {
            openDrawableFallback(
                IOException("Content provider does not support file descriptors", error),
            )
        }

        private fun openDrawableFallback(primary: IOException): GifDrawable {
            // Some providers reject openAssetFileDescriptor while still exposing a plain fd.
            val descriptor = openQuietly { resolver.openFileDescriptor(uri, "r") }
            if (descriptor != null) {
                try {
                    return GifDrawable(
                        AssetFileDescriptor(descriptor, 0L, AssetFileDescriptor.UNKNOWN_LENGTH),
                    )
                } catch (error: GifIOException) {
                    if (!isOpenFailure(error)) throw error
                    runCatching { descriptor.close() }
                } catch (_: IOException) {
                    runCatching { descriptor.close() }
                }
            }
            // Last resort: hand a markable stream to the decoder. The drawable owns and closes the
            // stream when it is recycled, so it must stay open after construction.
            val stream = openQuietly { openInputStream() } ?: throw primary
            val buffered = BufferedInputStream(stream)
            return try {
                GifDrawable(buffered)
            } catch (error: Throwable) {
                runCatching { buffered.close() }
                throw error
            }
        }

        private fun isOpenFailure(error: GifIOException): Boolean =
            error.reason == GifError.OPEN_FAILED ||
                error.reason == GifError.NOT_READABLE ||
                error.reason == GifError.READ_FAILED

        private fun queryDisplayName(): String? = openQuietly {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index < 0 || cursor.isNull(index)) null else cursor.getString(index)
            }
        }?.takeIf { it.isNotBlank() }

        override fun equals(other: Any?): Boolean = other is ContentUri && other.uri == uri

        override fun hashCode(): Int = uri.hashCode()

        override fun toString(): String = "ContentUri($uri)"

        private inline fun <T> openQuietly(block: () -> T?): T? = try {
            block()
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        fun from(context: Context, output: DownloadOutput): GifSource? = from(context, output.uri)

        fun from(context: Context, uri: String): GifSource? {
            if (uri.isBlank()) return null
            val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return null
            return when (parsed.scheme) {
                "file" -> parsed.path?.takeIf { it.isNotBlank() }?.let { LocalFile(File(it)) }
                "content" -> ContentUri(parsed, context.contentResolver)
                else -> null
            }
        }
    }
}
