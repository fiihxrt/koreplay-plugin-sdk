package com.github.tvbox.osc.mobile.ext.ssh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val sampleTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

@Composable
internal fun ServerOverview(
    profile: HostProfile,
    metrics: ServerMetrics?,
    busy: Boolean,
    error: String?,
    online: Boolean,
    onRefresh: () -> Unit,
    snippets: List<CommandSnippet>,
    snippetRunning: Boolean,
    snippetResult: SnippetResult?,
    snippetError: String?,
    onRunSnippet: (String) -> Unit,
    onAddSnippet: (String, String) -> Unit,
    onDeleteSnippet: (String) -> Unit,
    onDismissSnippetResult: () -> Unit,
) {
    val palette = sshPalette()
    val alert = metrics != null && (
        (metrics.cpuUsedFraction ?: 0.0) >= 0.9 || (metrics.memoryUsedFraction ?: 0.0) >= 0.9 ||
            (metrics.rootDisk?.usedPercent ?: 0) >= 90
    )
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 640.dp
        val extraWide = maxWidth >= 1000.dp
        Column(
            Modifier.widthIn(max = 1320.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = if (wide) 24.dp else 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SshStatusDot(if (online) palette.good else palette.tertiary, size = 7.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(if (online) "SSH 已连接" else "SSH 未连接", style = MaterialTheme.typography.labelLarge,
                            color = if (online) palette.good else palette.secondary)
                    }
                }
                SshIconButton(Icons.Rounded.Refresh, "刷新", onRefresh, enabled = online && !busy)
            }
            if (alert) SshWarningStrip("有指标已接近或超过阈值，请关注主机负载。")
            if (busy && online) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error != null) {
                Text(error.ifBlank { "读取主机指标失败" }, color = palette.bad, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (metrics == null) {
                if (error == null) Text(when {
                    !online -> "连接后可读取主机指标"
                    busy -> "正在读取主机指标…"
                    else -> "尚未采样"
                }, color = palette.secondary)
            } else if (metrics.kernelName != "Linux") {
                val reason = metrics.kernelName?.let { "当前系统为 $it" } ?: "未能识别远程系统"
                Text("$reason，仅支持读取 Linux 资源指标。", color = palette.secondary)
            } else {
                val time = sampleTime.format(Instant.ofEpochMilli(metrics.sampledAtMillis).atZone(ZoneId.systemDefault()))
                Text("主机名　${metrics.hostname ?: "未提供"}　·　上次采样 $time", style = MaterialTheme.typography.bodySmall, color = palette.secondary)
                if (extraWide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SshCard(Modifier.weight(1f)) { GaugePanel(metrics) }
                        SshCard(Modifier.weight(1f)) { DiskDetailCard(metrics) }
                        SshCard(Modifier.weight(1f)) { SystemDetailCard(metrics) }
                    }
                } else if (wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SshCard(Modifier.weight(1f)) { GaugePanel(metrics) }
                        SshCard(Modifier.weight(1f)) { Column { DiskDetailCard(metrics); SshHairline(Modifier.padding(vertical = 10.dp)); SystemDetailCard(metrics) } }
                    }
                } else {
                    SshCard { GaugePanel(metrics) }
                    SshCard { Column { DiskDetailCard(metrics); SshHairline(Modifier.padding(vertical = 10.dp)); SystemDetailCard(metrics) } }
                }
            }
            SshSectionTitle("常用命令")
            SnippetBar(snippets, online, onRunSnippet, onAddSnippet, onDeleteSnippet)
        }
    }
    if (snippetResult != null || snippetError != null) {
        AlertDialog(
            onDismissRequest = onDismissSnippetResult,
            title = { Text("命令输出") },
            text = {
                SelectionContainer {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        val text = snippetError ?: snippetResult?.text.orEmpty()
                        Text(
                            text.ifBlank { "（无输出）" }, fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (snippetError != null) sshPalette().bad else sshPalette().label,
                        )
                        if (snippetResult?.truncated == true) {
                            Spacer(Modifier.height(8.dp))
                            Text("输出过长，已截断。", color = sshPalette().secondary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismissSnippetResult) { Text("关闭") } },
        )
    }
}

@Composable
private fun SnippetBar(
    snippets: List<CommandSnippet>, online: Boolean,
    onRun: (String) -> Unit, onAdd: (String, String) -> Unit, onDelete: (String) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<CommandSnippet?>(null) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (snippet in snippets) {
            SshSoftPill(
                text = snippet.label,
                onClick = { if (online) onRun(snippet.command) },
                icon = Icons.Rounded.Terminal,
            )
        }
        SshSoftPill(text = "添加命令", onClick = { adding = true }, icon = Icons.Rounded.Add)
    }
    if (snippets.isNotEmpty()) {
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (snippet in snippets) {
                Text("长按管理：${snippet.label}", style = MaterialTheme.typography.labelSmall, color = sshPalette().tertiary,
                    modifier = Modifier.sshClick(pressed = 0.97f, onLongClick = { removing = snippet }, onClick = { if (online) onRun(snippet.command) }))
            }
        }
    }
    if (adding) {
        var label by remember { mutableStateOf("") }
        var command by remember { mutableStateOf("") }
        val error = remember(label, command) { if (label.isBlank() && command.isBlank()) null else snippetError(label, command) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("添加常用命令") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = command, onValueChange = { command = it }, label = { Text("命令") }, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("例如 df -h") })
                    if (error != null) Text(error, color = sshPalette().bad, style = MaterialTheme.typography.bodySmall)
                }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = snippetError(label, command) == null, onClick = {
                    onAdd(label, command)
                    adding = false
                }) { Text("添加") }
            },
        )
    }
    removing?.let { snippet ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("删除“${snippet.label}”？") },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { onDelete(snippet.id); removing = null }) { Text("删除", color = sshPalette().bad) } },
        )
    }
}

@Composable
private fun GaugePanel(metrics: ServerMetrics) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SshSectionTitle("资源占用")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            SshRingGauge(metrics.cpuUsedFraction, "CPU")
            SshRingGauge(metrics.memoryUsedFraction, "内存")
            SshRingGauge(metrics.rootDisk?.usedPercent?.let { it / 100.0 }, "磁盘")
        }
    }
}

@Composable
private fun DiskDetailCard(metrics: ServerMetrics) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SshSectionTitle("磁盘详情")
        val disk = metrics.rootDisk
        if (disk != null) {
            SshLevelBar("根文件系统 /", disk.usedPercent / 100.0)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricValue("总量", formatBytes(disk.totalBytes), Modifier.weight(1f))
                MetricValue("已用", formatBytes(disk.usedBytes), Modifier.weight(1f))
                MetricValue("可用", formatBytes(disk.availableBytes), Modifier.weight(1f))
            }
        } else Text("根文件系统用量不可用", color = sshPalette().secondary)
    }
}

@Composable
private fun SystemDetailCard(metrics: ServerMetrics) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SshSectionTitle("系统详情")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricValue("总内存", formatBytes(metrics.memoryTotalBytes), Modifier.weight(1f))
            MetricValue("可用内存", formatBytes(metrics.memoryAvailableBytes), Modifier.weight(1f))
        }
        SshHairline()
        if (metrics.loadAverages == null) {
            Text("负载数据不可用", color = sshPalette().secondary)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 5, 15).forEachIndexed { index, minutes ->
                    val value = metrics.loadAverages.getOrNull(index)?.let { String.format(Locale.ROOT, "%.2f", it) }
                    MetricValue("$minutes 分钟", value ?: "不可用", Modifier.weight(1f))
                }
            }
        }
        MetricValue("运行时间", formatUptime(metrics.uptimeSeconds))
    }
}

@Composable
private fun MetricValue(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = sshPalette().secondary)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private val byteUnits = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB")

private fun formatBytes(bytes: Long?): String {
    if (bytes == null) return "不可用"
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < byteUnits.lastIndex) {
        value /= 1024
        unit++
    }
    return if (unit == 0) "$bytes B" else String.format(Locale.ROOT, "%.2f %s", value, byteUnits[unit])
}

private fun formatUptime(seconds: Long?): String {
    if (seconds == null) return "不可用"
    val days = seconds / 86400
    val hours = seconds / 3600 % 24
    val minutes = seconds / 60 % 60
    return when {
        days > 0 -> "$days 天 $hours 小时"
        hours > 0 -> "$hours 小时 $minutes 分钟"
        minutes > 0 -> "$minutes 分钟"
        else -> "$seconds 秒"
    }
}
