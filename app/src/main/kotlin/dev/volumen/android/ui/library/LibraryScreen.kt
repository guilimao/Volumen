package dev.volumen.android.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.volumen.android.ui.common.formatBytes
import dev.volumen.android.ui.common.formatDate
import dev.volumen.android.ui.common.openDownload
import dev.volumen.android.ui.common.shareDownload
import dev.volumen.model.DownloadTask

@Composable
fun LibraryScreen(viewModel: LibraryViewModel = hiltViewModel()) {
    val completed by viewModel.completed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var deleteTarget by remember { mutableStateOf<DownloadTask?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "图片导出到 Pictures/Volumen，视频和音频导出到 Download/Volumen。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (completed.isEmpty()) {
            item {
                Card(colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.VideoLibrary, contentDescription = null, modifier = Modifier.size(40.dp))
                        Text("媒体库为空", style = MaterialTheme.typography.titleMedium)
                        Text("完成第一个下载后，媒体会出现在这里。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else {
            items(completed, key = { it.id }) { task ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = task.request.thumbnail,
                            contentDescription = null,
                            modifier = Modifier.size(76.dp).clip(RoundedCornerShape(10.dp)),
                            contentScale = ContentScale.Crop,
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(task.request.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(task.outputName, task.progress.totalBytes?.let(::formatBytes), formatDate(task.completedAtEpochMs ?: task.createdAtEpochMs))
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row {
                                TextButton(onClick = { openDownload(context, task) }) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("打开")
                                }
                                TextButton(onClick = { shareDownload(context, task) }) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("分享")
                                }
                            }
                            if (task.outputs.size > 1) {
                                Text("共 ${task.outputs.size} 个文件", style = MaterialTheme.typography.labelMedium)
                                task.outputs.forEach { output ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            output.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = {
                                            openDownload(context, task.copy(outputName = output.name, outputUri = output.uri))
                                        }) {
                                            Icon(Icons.Default.FolderOpen, contentDescription = "打开 ${output.name}", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(onClick = {
                                            shareDownload(context, task.copy(outputName = output.name, outputUri = output.uri))
                                        }) {
                                            Icon(Icons.Default.Share, contentDescription = "分享 ${output.name}", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                        IconButton(onClick = { deleteTarget = task }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除记录")
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { task ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除下载记录") },
            text = { Text("只会删除应用内的记录，不会删除系统相册或 Downloads 中已导出的文件。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(task.id)
                    deleteTarget = null
                }) { Text("删除记录") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}
