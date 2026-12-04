package com.github.tvbox.osc.mobile.ext.ssh

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException

private enum class ContainerFilter(val label: String) { ALL("全部"), RUNNING("运行中"), STOPPED("已停止") }
private data class Confirmation(val container: DockerContainer, val action: DockerAction)

@Composable
internal fun DockerPanel(profile: HostProfile, client: DockerClient, onBack: () -> Unit) {
    key(profile.id, client) { DockerContent(profile, client, onBack) }
}

@Composable
private fun DockerContent(profile: HostProfile, client: DockerClient, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val address = if (':' in profile.host) "[${sshHost(profile.host)}]" else profile.host
    val endpoint = "$address:${profile.port}"
    var containers by remember { mutableStateOf<List<DockerContainer>?>(null) }
    var filter by remember { mutableStateOf(ContainerFilter.ALL) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var logTarget by remember { mutableStateOf<DockerContainer?>(null) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    var busy by remember { mutableStateOf(false) }
    var listError by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var actionFailed by remember { mutableStateOf(false) }

    suspend fun readList() {
        listError = null
        try {
            containers = runInterruptible(Dispatchers.IO) { client.list() }
        } catch (e: IOException) {
            containers = null
            listError = e.message ?: "读取容器列表失败"
        }
    }
    fun refresh() {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try { readList() } finally { busy = false }
        }
    }
    fun confirm(request: Confirmation) {
        if (busy || confirmation != request) return
        confirmation = null
        busy = true
        feedback = null
        scope.launch {
            try {
                try {
                    runInterruptible(Dispatchers.IO) { client.perform(request.container.id, request.action) }
                    actionFailed = false
                    feedback = "已${request.action.label} ${request.container.name}"
                } catch (e: IOException) {
                    actionFailed = true
                    feedback = e.message ?: "容器操作失败，请检查当前状态"
                }
                readList()
            } finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    val target = logTarget
    if (target != null) {
        DockerLogPage(target, client, onBack = { logTarget = null })
        return
    }
    BackHandler(onBack = onBack)
    val all = containers.orEmpty()
    val visible = when (filter) {
        ContainerFilter.ALL -> all
        ContainerFilter.RUNNING -> all.filter { it.running }
        ContainerFilter.STOPPED -> all.filter { it.stopped }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(profile.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(endpoint, Modifier.weight(1.5f, fill = false), style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
                RefreshContainers(!busy, ::refresh)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (containers != null) item(key = "filter") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (option in ContainerFilter.values()) {
                            SshSoftPill(text = option.label, onClick = { filter = option }, selected = filter == option)
                        }
                    }
                }
                feedback?.let { message -> item(key = "feedback") { DockerMessage(message, actionFailed) } }
                listError?.let { message -> item(key = "error") { DockerMessage(message, true) } }
                if (containers != null && visible.isEmpty()) item(key = "empty") {
                    DockerMessage(if (all.isEmpty()) "此主机没有容器" else "没有${filter.label}的容器")
                }
                items(visible, key = { it.id }) { container ->
                    DockerRow(container, expanded == container.id, !busy,
                        onExpand = { expanded = if (expanded == container.id) null else container.id },
                        onLogs = { if (!busy) logTarget = container },
                        onAction = { if (!busy) confirmation = Confirmation(container, it) })
                }
            }
        }
    }
    confirmation?.let { request ->
        val verb = request.action.label
        AlertDialog(onDismissRequest = { confirmation = null }, title = { Text("${verb}容器？") },
            text = { Text("主机：${profile.name}（$endpoint）\n容器：${request.container.name}\nID：${request.container.id.take(12)}") },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { confirm(request) }) { Text("确认$verb") } })
    }
}

@Composable
private fun DockerRow(container: DockerContainer, expanded: Boolean, enabled: Boolean, onExpand: () -> Unit,
    onLogs: () -> Unit, onAction: (DockerAction) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val actionRow = remember { BringIntoViewRequester() }
    var revealOnExpand by remember { mutableStateOf(false) }
    val (stateLabel, stateColor) = dockerStateLabel(container.state)
    SshCard {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (expanded) "收起详情" else "展开详情",
                onClick = {
                    revealOnExpand = !expanded
                    onExpand()
                }).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(container.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                    SshBadge(stateLabel, stateColor)
                }
                Text(container.image, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                    maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                if (expanded) Text("${container.id.take(12)} · ${container.status}",
                    style = MaterialTheme.typography.bodySmall, color = sshPalette().secondary)
            }
            if (expanded) {
                SshHairline()
                if (revealOnExpand) LaunchedEffect(actionRow) {
                    // Wait for the expanded actions to be placed before scrolling their bounds into view.
                    withFrameNanos { }
                    actionRow.bringIntoView(null)
                    revealOnExpand = false
                }
                Row(Modifier.fillMaxWidth().bringIntoViewRequester(actionRow)
                    .horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SshSoftPill(text = "近期日志", onClick = onLogs)
                    for (action in DockerAction.values()) if (container.allows(action)) {
                        SshSoftPill(text = action.label, onClick = { onAction(action) })
                    }
                }
            }
        }
    }
}

@Composable
private fun dockerStateLabel(state: String): Pair<String, androidx.compose.ui.graphics.Color> {
    val palette = sshPalette()
    return when (state) {
        "running" -> "运行中" to palette.good
        "exited" -> "已退出" to palette.tertiary
        "created" -> "已创建" to palette.secondary
        "dead" -> "已失效" to palette.bad
        "paused" -> "已暂停" to palette.warn
        "restarting" -> "正在重启" to palette.warn
        "removing" -> "正在移除" to palette.warn
        else -> state to palette.secondary
    }
}

@Composable
private fun DockerLogPage(container: DockerContainer, client: DockerClient, onBack: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<DockerLogs?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(container.id, revision) {
        try {
            result = runInterruptible(Dispatchers.IO) { client.logs(container.id) }
        } catch (e: IOException) {
            error = e.message ?: "读取日志失败"
        } finally { loading = false }
    }
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            HostToolbar("近期日志", onBack) {
                RefreshContainers(!loading) {
                    loading = true
                    result = null
                    error = null
                    revision++
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val lines = remember(result) { result?.text?.trimEnd('\n', '\r')?.takeIf { it.isNotEmpty() }?.lines().orEmpty() }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item { Text(container.name, style = MaterialTheme.typography.titleMedium) }
                item { Text(if (result?.truncated == true) "最近 100 行 · 已截取前 64 KiB" else "最近 100 行",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                error?.let { message -> item { DockerMessage(message, true) } }
                if (result != null && lines.isEmpty()) item { DockerMessage("此容器暂无日志") }
                items(lines) { line ->
                    SelectionContainer { Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun DockerMessage(message: String, error: Boolean = false) {
    Text(message, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) sshPalette().bad else sshPalette().secondary)
}

@Composable
private fun RefreshContainers(enabled: Boolean, onClick: () -> Unit) {
    SshIconButton(Icons.Rounded.Refresh, "刷新", onClick, enabled = enabled, size = 40.dp)
}
