package dev.volumen.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.model.QualityMode
import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeUpdateState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val runtimeVersion by viewModel.runtimeVersion.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val busy = updateState is RuntimeUpdateState.Checking ||
        updateState is RuntimeUpdateState.Downloading ||
        updateState is RuntimeUpdateState.Installing

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("yt-dlp 运行时", style = MaterialTheme.typography.titleLarge)
                            Text(
                                runtimeVersion?.raw ?: "正在初始化…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(onClick = viewModel::checkForUpdate, enabled = !busy) {
                            if (updateState is RuntimeUpdateState.Checking) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Text("检查更新")
                        }
                    }
                    UpdateStateContent(updateState, onUpdate = viewModel::installUpdate)
                    HorizontalDivider()
                    SettingSwitch(
                        title = "自动更新 yt-dlp",
                        subtitle = "每天检查一次官方稳定版，并在条件允许时安装",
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
                    LinkRow("GitHub 仓库", "https://github.com/guilimao/Volumen", uriHandler::openUri)
                    LinkRow("yt-dlp（Unlicense）", "https://github.com/yt-dlp/yt-dlp", uriHandler::openUri)
                    LinkRow("Chaquopy（MIT）", "https://chaquo.com/chaquopy/license/", uriHandler::openUri)
                    LinkRow("QuickJS（MIT）", "https://bellard.org/quickjs/", uriHandler::openUri)
                    LinkRow("FFmpeg（LGPL）", "https://ffmpeg.org/legal.html", uriHandler::openUri)
                    LinkRow("gallery-dl（GPL-2.0）", "https://github.com/mikf/gallery-dl", uriHandler::openUri)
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
