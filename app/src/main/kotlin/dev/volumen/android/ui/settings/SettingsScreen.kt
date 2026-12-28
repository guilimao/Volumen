package dev.volumen.android.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.listHorizontalPadding
import dev.volumen.data.settings.SaveFolder
import dev.volumen.model.QualityMode
import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlUpdateState
import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeUpdateState

@Composable
private fun RuntimeHeader(
    title: String,
    version: String,
    checking: Boolean,
    enabled: Boolean,
    onCheck: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 320.dp
        val titleContent: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier = modifier) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    version,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val checkButton: @Composable () -> Unit = {
            Button(onClick = onCheck, enabled = enabled) {
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Text("检查更新", maxLines = 1)
            }
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                titleContent(Modifier)
                checkButton()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                titleContent(Modifier.weight(1f))
                checkButton()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val runtimeVersion by viewModel.runtimeVersion.collectAsStateWithLifecycle()
    val galleryDlUpdateState by viewModel.galleryDlUpdateState.collectAsStateWithLifecycle()
    val galleryDlVersion by viewModel.galleryDlVersion.collectAsStateWithLifecycle()
    val installedGalleryDlVersions by viewModel.installedGalleryDlVersions.collectAsStateWithLifecycle()
    val horizontalPadding = listHorizontalPadding()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val openLink: (String) -> Unit = { url ->
        runCatching { uriHandler.openUri(url) }.onFailure {
            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }
    val busy = updateState is RuntimeUpdateState.Checking ||
        updateState is RuntimeUpdateState.Downloading ||
        updateState is RuntimeUpdateState.Installing
    val galleryBusy = galleryDlUpdateState is GalleryDlUpdateState.Checking ||
        galleryDlUpdateState is GalleryDlUpdateState.Downloading ||
        galleryDlUpdateState is GalleryDlUpdateState.Installing

    LazyColumn(
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RuntimeHeader(
                        title = "yt-dlp 运行时",
                        version = runtimeVersion?.raw ?: "正在初始化…",
                        checking = updateState is RuntimeUpdateState.Checking,
                        enabled = !busy,
                        onCheck = viewModel::checkForUpdate,
                    )
                    UpdateStateContent(updateState, onUpdate = viewModel::installUpdate)
                    HorizontalDivider()
                    SettingSwitch(
                        title = "自动更新运行时",
                        subtitle = "每天检查 yt-dlp 与 gallery-dl 稳定版，并在条件允许时安装",
                        checked = settings.automaticRuntimeUpdates,
                        enabled = !busy,
                        onCheckedChange = viewModel::setAutomaticUpdates,
                    )
                    SettingSwitch(
                        title = "仅通过非计量网络更新",
                        subtitle = "避免使用移动数据下载运行时",
                        checked = settings.runtimeUpdatesOnUnmeteredOnly,
                        enabled = settings.automaticRuntimeUpdates && !busy,
                        onCheckedChange = viewModel::setUnmeteredOnly,
                    )
                    Text(
                        "独立更新仅覆盖纯 Python 的 yt-dlp 与 EJS。Python、QuickJS、FFmpeg 随应用更新；更新包会经过官方 GPG 签名、SHA-256 和健康检查。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "签名指纹：${RuntimeRelease.TRUSTED_SIGNING_KEY_FINGERPRINT}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RuntimeHeader(
                        title = "gallery-dl 运行时",
                        version = galleryDlVersion.raw,
                        checking = galleryDlUpdateState is GalleryDlUpdateState.Checking,
                        enabled = !galleryBusy,
                        onCheck = viewModel::checkGalleryDlUpdate,
                    )
                    GalleryDlUpdateStateContent(galleryDlUpdateState, onUpdate = viewModel::installGalleryDlUpdate)
                    if (installedGalleryDlVersions.size > 1) {
                        Text("已安装版本", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            installedGalleryDlVersions.forEach { version ->
                                FilterChip(
                                    selected = version == galleryDlVersion,
                                    onClick = { viewModel.switchGalleryDlVersion(version) },
                                    label = { Text(version.raw) },
                                )
                            }
                        }
                    }
                    Text(
                        GalleryDlRelease.TRUST_MODEL_DESCRIPTION,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "gallery-dl 为 GPL-2.0-only；独立更新仅替换纯 Python 文件，不执行下载的原生代码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("下载与外观", style = MaterialTheme.typography.titleLarge)
                    Text("默认下载质量", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QualityMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.defaultQuality == mode,
                                onClick = { viewModel.setDefaultQuality(mode) },
                                label = { Text(qualityLabel(mode)) },
                            )
                        }
                    }
                    HorizontalDivider()
                    var saveFolderInput by rememberSaveable(settings.saveFolder) {
                        mutableStateOf(settings.saveFolder)
                    }
                    val saveFolderError = SaveFolder.validationError(saveFolderInput)
                    OutlinedTextField(
                        value = saveFolderInput,
                        onValueChange = { saveFolderInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("保存文件夹") },
                        supportingText = {
                            Text(saveFolderError ?: "相对 Download 目录，最多 ${SaveFolder.MAX_LENGTH} 个字符")
                        },
                        isError = saveFolderError != null,
                        singleLine = true,
                    )
                    if (saveFolderError == null) {
                        val normalizedFolder = SaveFolder.normalize(saveFolderInput)
                        Text(
                            "新下载将保存到 Download/$normalizedFolder，并按 Video、Audio、Images 分类。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = {
                            val normalizedFolder = SaveFolder.normalize(saveFolderInput)
                            saveFolderInput = normalizedFolder
                            viewModel.setSaveFolder(normalizedFolder)
                        },
                        enabled = saveFolderError == null && saveFolderInput.trim() != settings.saveFolder,
                    ) {
                        Text("保存文件夹")
                    }
                    SettingSwitch(
                        title = "动态颜色",
                        subtitle = "Android 12 及以上跟随系统壁纸配色",
                        checked = settings.dynamicColor,
                        onCheckedChange = viewModel::setDynamicColor,
                    )
                }
            }
        }

        item {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("关于与许可", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Volumen 通过 yt-dlp 访问其支持的平台。请遵守目标网站条款与当地法律，仅下载你拥有权利或已获授权的内容。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinkRow("GitHub 仓库", "https://github.com/guilimao/Volumen", openLink)
                    LinkRow("yt-dlp（Unlicense）", "https://github.com/yt-dlp/yt-dlp", openLink)
                    LinkRow("Chaquopy（MIT）", "https://chaquo.com/chaquopy/license/", openLink)
                    LinkRow("QuickJS（MIT）", "https://bellard.org/quickjs/", openLink)
                    LinkRow("FFmpeg（LGPL）", "https://ffmpeg.org/legal.html", openLink)
                    LinkRow("gallery-dl（GPL-2.0）", "https://github.com/mikf/gallery-dl", openLink)
                    Text(
                        "应用不绕过 DRM，不提供 cookies 浏览器导入，也不会在运行时下载并执行原生代码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryDlUpdateStateContent(state: GalleryDlUpdateState, onUpdate: () -> Unit) {
    when (state) {
        GalleryDlUpdateState.Idle -> Text("点击“检查更新”获取 PyPI 稳定版信息。", style = MaterialTheme.typography.bodyMedium)
        GalleryDlUpdateState.Checking -> Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("正在检查 PyPI…")
        }
        is GalleryDlUpdateState.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("正在下载 ${state.downloadedBytes.let(::formatBytes)}")
            state.fraction?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        GalleryDlUpdateState.Installing -> Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("正在校验、安装并执行健康检查…")
        }
        is GalleryDlUpdateState.UpToDate -> Text("当前已是 PyPI 稳定版 ${state.version.raw}", color = MaterialTheme.colorScheme.primary)
        is GalleryDlUpdateState.Available -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("发现新版本 ${state.release.version.raw}", fontWeight = FontWeight.SemiBold)
            Text(
                "当前 ${state.installedVersion.raw} · ${state.release.sizeBytes.let(::formatBytes)}",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onUpdate) { Text("下载并更新") }
        }
        is GalleryDlUpdateState.Updated -> Text("已更新到 ${state.version.raw}，下次解析将使用新版本。", color = MaterialTheme.colorScheme.primary)
        is GalleryDlUpdateState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun UpdateStateContent(state: RuntimeUpdateState, onUpdate: () -> Unit) {
    when (state) {
        RuntimeUpdateState.Idle -> Text("点击“检查更新”获取官方稳定版信息。", style = MaterialTheme.typography.bodyMedium)
        RuntimeUpdateState.Checking -> Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("正在检查 GitHub Releases…")
        }
        is RuntimeUpdateState.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("正在下载 ${state.downloadedBytes.let(::formatBytes)}")
            state.fraction?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        RuntimeUpdateState.Installing -> Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("正在验签、安装并执行健康检查…")
        }
        is RuntimeUpdateState.UpToDate -> Text("当前已是官方稳定版 ${state.version.raw}", color = MaterialTheme.colorScheme.primary)
        is RuntimeUpdateState.Available -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("发现新版本 ${state.release.version.raw}", fontWeight = FontWeight.SemiBold)
            Text(
                "当前 ${state.installedVersion?.raw ?: "未知"} · ${state.release.sizeBytes?.let(::formatBytes) ?: "大小未知"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onUpdate) { Text("下载并更新") }
        }
        is RuntimeUpdateState.Updated -> Text("已更新到 ${state.version.raw}，下次下载任务将使用新版本。", color = MaterialTheme.colorScheme.primary)
        is RuntimeUpdateState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun LinkRow(label: String, url: String, onClick: (String) -> Unit) {
    TextButton(onClick = { onClick(url) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Text(label)
    }
}

private fun qualityLabel(mode: QualityMode): String = when (mode) {
    QualityMode.COMPATIBLE -> "兼容 MP4"
    QualityMode.BEST -> "最佳画质"
    QualityMode.AUDIO_ORIGINAL -> "原始音频"
    QualityMode.AUDIO_M4A -> "音频 M4A"
}
