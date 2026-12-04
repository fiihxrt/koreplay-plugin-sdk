package com.github.tvbox.osc.mobile.ext.ssh

import android.app.Activity
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Register in the session workspace. The menu passes its visible directory at click time. */
@Composable
internal fun rememberUploadPicker(queue: UploadQueue): (String) -> Unit {
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    val picker = remember(queue, registry) { mutableStateOf<ActivityResultLauncher<Intent>?>(null) }
    DisposableEffect(queue, registry) {
        val registration = registry?.register("ssh-upload-${queue.pickerKey}", ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val uri = result.data?.data
                queue.sourceSelected(uri, if (uri == null) "文件选择器未返回文档" else null)
            } else queue.sourceSelected(null)
        }
        picker.value = registration
        onDispose {
            registration?.unregister()
            picker.value = null
        }
    }
    return remember(queue, picker) {
        { directory: String ->
            if (queue.selectSource(directory)) {
                try {
                    val launcher = picker.value ?: error("系统文件选择器不可用")
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    launcher.launch(intent)
                } catch (_: RuntimeException) {
                    queue.sourceSelected(null, "无法打开系统文件选择器")
                }
            }
        }
    }
}

@Composable
internal fun UploadPanel(queue: UploadQueue) {
    val entries by queue.items.collectAsState()
    if (entries.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("暂无上传任务", style = MaterialTheme.typography.titleMedium)
                Text("在远端目录的操作菜单中选择“上传文件”。", style = MaterialTheme.typography.bodyMedium,
                    color = sshPalette().secondary)
            }
        }
        return
    }
    val finished = entries.count { it.finished }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("待处理 ${entries.size - finished} · 已结束 $finished", Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = sshPalette().secondary)
            if (finished > 0) SshSoftPill(text = "清除已结束记录", onClick = queue::clearFinished)
        }
        SshHairline()
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(entries, key = { it.id }) { item -> UploadRow(item, queue::cancel) }
        }
    }
}

@Composable
private fun UploadRow(item: UploadItem, cancel: (Long) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val description = when (item.status) {
        UploadStatus.QUEUED -> "等待上传"
        UploadStatus.UPLOADING -> {
            val sent = Formatter.formatShortFileSize(context, item.bytes)
            if (item.size != null) "$sent / ${Formatter.formatShortFileSize(context, item.size)}" else "已上传 $sent"
        }
        UploadStatus.PUBLISHING -> "正在发布文件"
        UploadStatus.CANCELLING -> "正在取消并清理暂存文件"
        UploadStatus.CANCELLED -> "已取消"
        UploadStatus.DONE -> "已上传"
        UploadStatus.FAILED -> "上传失败"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.name ?: "上传文件", style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("目标目录：${item.directory}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            val note = item.message
            val text = when {
                note == null -> description
                item.status == UploadStatus.CANCELLED -> note
                else -> "$description · $note"
            }
            Text(text, style = MaterialTheme.typography.bodySmall,
                modifier = if (item.finished) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                color = if (item.status == UploadStatus.FAILED) sshPalette().bad else sshPalette().secondary)
            if (item.status == UploadStatus.UPLOADING) {
                if (item.size != null && item.size > 0) {
                    LinearProgressIndicator(progress = { (item.bytes.toDouble() / item.size).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (item.status == UploadStatus.QUEUED || item.status == UploadStatus.UPLOADING) {
            SshSoftPill(text = "取消", onClick = { cancel(item.id) })
        }
    }
}
