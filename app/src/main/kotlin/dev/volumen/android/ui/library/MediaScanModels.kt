package dev.volumen.android.ui.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.volumen.data.downloads.MediaScanSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MediaScanPhase {
    IDLE,
    ENUMERATING,
    WRITING,
}

data class MediaScanProgress(
    val phase: MediaScanPhase = MediaScanPhase.IDLE,
    val scanned: Int = 0,
    val total: Int = 0,
) {
    val fraction: Float?
        get() = total.takeIf { it > 0 }?.let { (scanned.toFloat() / it).coerceIn(0f, 1f) }
}

data class MediaScanState(
    val running: Boolean = false,
    val saveFolder: String? = null,
    val progress: MediaScanProgress = MediaScanProgress(),
    val lastResult: MediaScanSummary? = null,
    val error: String? = null,
    val lastScannedAtMs: Long? = null,
)

object MediaLibraryPermissions {
    private val permissionRevision = MutableStateFlow(0)
    val revision: StateFlow<Int> = permissionRevision.asStateFlow()

    fun notifyChanged() {
        permissionRevision.update { it + 1 }
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * True when the app can read at least part of the shared media store. Own MediaStore.Downloads
     * rows are always visible; on Android 14+ partial visual access (READ_MEDIA_VISUAL_USER_SELECTED)
     * counts as visual access even when full image/video permissions were not granted.
     */
    fun canScan(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            granted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(context, Manifest.permission.READ_MEDIA_AUDIO) ||
                granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            granted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(context, Manifest.permission.READ_MEDIA_AUDIO)
        else -> granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Ungranted permissions to request; empty is not required for scanning if [canScan] is true. */
    fun missing(context: Context): Array<String> {
        val required = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
            // Android 8/9 also need write access to publish into the public Download folder.
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> listOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
            else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return required.filterTo(ArrayList(required.size)) { permission ->
            !granted(context, permission)
        }.toTypedArray()
    }
}
