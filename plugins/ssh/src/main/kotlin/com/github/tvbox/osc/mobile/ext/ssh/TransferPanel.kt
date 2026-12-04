package com.github.tvbox.osc.mobile.ext.ssh

import android.app.Activity
import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun rememberDownloadTarget(queue: DownloadQueue): (RemoteFile) -> Unit {
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    val picker = remember(queue, registry) { mutableStateOf<ActivityResultLauncher<Intent>?>(null) }
    DisposableEffect(queue, registry) {
        val registered = registry?.register("ssh-download-${queue.pickerKey}", ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data.takeIf { result.resultCode == Activity.RESULT_OK }
            queue.targetSelected(data?.data, data?.flags ?: 0)
        }
        picker.value = registered
        onDispose {
            registered?.unregister()
            picker.value = null
        }
    }
    val requested by queue.pickerRequested.collectAsState()
    LaunchedEffect(queue, registry, requested) {
        if (requested && queue.beginPicker()) {
            try {
                val launcher = picker.value ?: error("当前页面无法选择目录")
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(DIRECTORY_ACCESS or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                queue.directory.current.value?.let { intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, it.tree) }
                launcher.launch(intent)
            } catch (e: RuntimeException) {
                queue.targetSelected(null, error = "无法打开系统目录选择器：${e.localizedMessage.orEmpty()}")
            }
        }
    }
    return remember<(RemoteFile) -> Unit>(queue) { { file -> queue.requestDownload(file) } }
}

@Composable
internal fun TransferPanel(queue: DownloadQueue, modifier: Modifier = Modifier) {
    val entries by queue.items.collectAsState()
    val directory by queue.directory.current.collectAsState()
    val notice by queue.directoryNotice.collectAsState()
    LaunchedEffect(queue) { queue.refreshDirectory() }
    val active = entries.count { it.active }
    val finished = entries.size - active
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text("默认下载目录", style = MaterialTheme.typography.labelMedium)
                Text(directory?.label ?: "尚未选择", style = MaterialTheme.typography.bodyMedium)
            }
            SshSoftPill(text = "修改目录", onClick = queue::requestDirectoryChange)
        }
        notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = sshPalette().bad) }
        SshHairline()
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("暂无下载任务", style = MaterialTheme.typography.titleMedium)
                    Text("到「文件」页，点文件行右侧的下载按钮。", style = MaterialTheme.typography.bodyMedium,
                        color = sshPalette().secondary)
                }
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("待处理 $active · 已结束 $finished", Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = sshPalette().secondary)
            if (finished > 0) SshSoftPill(text = "清除已结束记录", onClick = queue::clearFinished)
        }
        SshHairline()
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(entries, key = { it.id }) { item -> TransferRow(item, queue::cancel) }
        }
    }
}

private val DownloadItem.active: Boolean get() = when (status) {
    DownloadStatus.WAITING_DIRECTORY, DownloadStatus.QUEUED, DownloadStatus.RUNNING, DownloadStatus.CANCELLING -> true
    else -> false
}

@Composable
private fun TransferRow(item: DownloadItem, cancel: (Long) -> Unit) {
    val context = LocalContext.current
    val state = when (item.status) {
        DownloadStatus.WAITING_DIRECTORY -> item.message ?: "等待选择下载目录"
        DownloadStatus.QUEUED -> "等待下载"
        DownloadStatus.RUNNING -> {
            val received = Formatter.formatShortFileSize(context, item.bytes)
            if (item.size >= 0) "$received / ${Formatter.formatShortFileSize(context, item.size)}" else "已下载 $received"
        }
        DownloadStatus.CANCELLING -> "正在取消…"
        DownloadStatus.DONE -> "已保存为 ${item.message ?: item.name}"
        DownloadStatus.CANCELLED -> item.message ?: "已取消"
        DownloadStatus.FAILED -> "下载失败 · ${item.message ?: "请重试"}"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(state, style = MaterialTheme.typography.bodySmall,
                modifier = if (item.active) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (item.status == DownloadStatus.FAILED) sshPalette().bad else sshPalette().secondary)
            if (item.status == DownloadStatus.RUNNING) {
                if (item.size > 0) {
                    LinearProgressIndicator(progress = { (item.bytes.toDouble() / item.size).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (item.status == DownloadStatus.WAITING_DIRECTORY || item.status == DownloadStatus.QUEUED || item.status == DownloadStatus.RUNNING) {
            SshSoftPill(text = "取消", onClick = { cancel(item.id) })
        }
    }
}
