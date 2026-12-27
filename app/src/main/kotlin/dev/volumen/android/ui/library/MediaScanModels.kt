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
)

object MediaLibraryPermissions {
    private val permissionRevision = MutableStateFlow(0)
    val revision: StateFlow<Int> = permissionRevision.asStateFlow()

    fun notifyChanged() {
        permissionRevision.update { it + 1 }
    }

    fun missing(context: Context): Array<String> {
        val required = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
            else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return required.filterTo(ArrayList(required.size)) { permission ->
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
    }
}
