package dev.volumen.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import dev.volumen.android.ui.VolumenApp
import dev.volumen.android.ui.download.extractUrlFromText
import dev.volumen.android.ui.library.MediaLibraryPermissions
import dev.volumen.android.ui.theme.VolumenTheme
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.downloader.DownloadService
import dev.volumen.model.DownloadStatus
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One-shot shared-link event. [id] makes the same URL re-importable on a later share. */
data class SharedUrlRequest(val url: String, val id: Long)

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var downloads: DownloadRepository

    private var sharedUrl by mutableStateOf<SharedUrlRequest?>(null)
    private var nextSharedUrlId = 1L
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { MediaLibraryPermissions.notifyChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            // Only read the launch intent on a cold start; rotation must not re-import the link.
            consumeShareIntent(intent)
            // Ask after the first frame so launch/instrumentation callers observe a resumed activity.
            window.decorView.post { requestNotificationPermissionIfNeeded() }
        }
        lifecycleScope.launch {
            val saveFolder = settings.settings.first().saveFolder
            val hasPending = downloads.observeTasks().first().any {
                it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING
            }
            if (hasPending) {
                DownloadService.start(this@MainActivity, DownloadService.ACTION_RECOVER, null, saveFolder)
            }
        }
        setContent {
            val currentSettings by settings.settings.collectAsStateWithLifecycle(
                initialValue = dev.volumen.data.settings.AppSettings(),
            )
            VolumenTheme(dynamicColor = currentSettings.dynamicColor) {
                VolumenApp(
                    sharedUrl = sharedUrl,
                    onSharedUrlConsumed = { sharedUrl = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeShareIntent(intent)
    }

    private fun consumeShareIntent(intent: Intent?) {
        val text = sharedText(intent) ?: return
        val url = extractUrlFromText(text) ?: return
        sharedUrl = SharedUrlRequest(url = url, id = nextSharedUrlId++)
    }

    private fun sharedText(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
                    ?: clipText(intent)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val charSequences = intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)
                val fromCharSequences = charSequences?.firstNotNullOfOrNull { value ->
                    value.toString().takeIf { it.isNotBlank() }
                }
                val strings = intent.getStringArrayListExtra(Intent.EXTRA_TEXT)
                val fromStrings = strings?.firstNotNullOfOrNull { value -> value.takeIf { it.isNotBlank() } }
                fromCharSequences ?: fromStrings ?: clipText(intent)
            }
            else -> null
        }
    }

    private fun clipText(intent: Intent): String? {
        val clip = intent.clipData ?: return null
        for (index in 0 until clip.itemCount) {
            val text = clip.getItemAt(index).coerceToText(this)?.toString()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val preferences = getSharedPreferences(PERMISSION_PREFERENCES, MODE_PRIVATE)
        if (preferences.getBoolean(KEY_NOTIFICATION_REQUESTED, false)) return
        preferences.edit().putBoolean(KEY_NOTIFICATION_REQUESTED, true).apply()
        permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
    }

    private companion object {
        const val PERMISSION_PREFERENCES = "volumen.permissions"
        const val KEY_NOTIFICATION_REQUESTED = "notification_requested"
    }
}
