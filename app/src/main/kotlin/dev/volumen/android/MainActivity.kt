package dev.volumen.android

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import dev.volumen.android.ui.VolumenApp
import dev.volumen.android.ui.library.MediaLibraryPermissions
import dev.volumen.android.ui.theme.VolumenTheme
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.settings.SettingsRepository
import dev.volumen.downloader.DownloadService
import dev.volumen.model.DownloadStatus
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var downloads: DownloadRepository

    private var sharedUrl by mutableStateOf<String?>(null)
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { MediaLibraryPermissions.notifyChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sharedUrl = intent.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)
        requestRequiredPermissions()
        lifecycleScope.launch {
            val hasPending = downloads.observeTasks().first().any {
                it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING
            }
            if (hasPending) DownloadService.start(this@MainActivity, DownloadService.ACTION_RECOVER)
        }
        setContent {
            val currentSettings by settings.settings.collectAsStateWithLifecycle(
                initialValue = dev.volumen.data.settings.AppSettings(),
            )
            VolumenTheme(dynamicColor = currentSettings.dynamicColor) {
                VolumenApp(sharedUrl = sharedUrl)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_SEND) {
            sharedUrl = intent.getStringExtra(Intent.EXTRA_TEXT)
        }
    }

    private fun requestRequiredPermissions() {
        val permissions = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.READ_MEDIA_AUDIO)
            }
        }
        if (permissions.isNotEmpty()) permissionLauncher.launch(permissions.toTypedArray())
    }
}
