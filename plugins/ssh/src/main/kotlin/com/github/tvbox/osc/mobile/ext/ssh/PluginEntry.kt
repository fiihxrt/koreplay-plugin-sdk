package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.delay
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import kotlin.reflect.KClass
import com.github.tvbox.osc.mobile.extension.ExtensionPage
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.LocalExtensionNavigator
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.SettingsEntry

class PluginEntry : MobileExtension {
    override fun register(registry: ExtensionRegistry) {
        registry.settingsEntry(SettingsEntry(id = "ssh.settings", group = "其他", title = "SSH 管理",
            icon = Icons.Rounded.Dns, iconColor = Color(0xff397e77), order = 34,
            value = { "主机与远程文件" }, onClick = { it.openPage("ssh.workspace") }))
        registry.page(ExtensionPage("ssh.workspace") { back ->
            val context = LocalContext.current
            val activity = remember(context) { generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<ComponentActivity>().firstOrNull() }
            val ws = remember(activity, context) {
                if (activity == null) SshWorkspace(context.applicationContext)
                else {
                    val factory = object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T =
                            SshWorkspaceModel(context.applicationContext) as T
                    }
                    ViewModelProvider(activity.viewModelStore, factory)[SshWorkspaceModel::class.java].workspace
                }
            }
            DisposableEffect(ws) { onDispose { if (activity == null) ws.close() } }
            WorkspaceScreen(ws, activity?.lifecycle, back)
        })
    }
}

private class SshWorkspaceModel(context: Context) : ViewModel() {
    val workspace = SshWorkspace(context)
    override fun onCleared() = workspace.close()
}

@Composable
private fun WorkspaceScreen(workspace: SshWorkspace, lifecycle: Lifecycle?, leave: () -> Unit) {
    val palette = sshPalette()
    val tab = workspace.active
    var foreground by remember(lifecycle) { mutableStateOf(lifecycle == null || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { owner, _ -> foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(foreground) {
        if (foreground) while (true) {
            workspace.tabs.forEach { it.checkConnection() }
            delay(2_000)
        }
    }
    val navigator = LocalExtensionNavigator.current
    var confirm by remember(tab) { mutableStateOf<String?>(null) }
    var terminalExpanded by remember(tab) { mutableStateOf(false) }
    val focusTerminal = terminalExpanded && tab?.section == HostSection.TERMINAL
    val pageState = rememberSaveableStateHolder()
    fun back() {
        when {
            focusTerminal -> terminalExpanded = false
            tab == null -> leave()
            tab.section == HostSection.FILES && tab.document != null && tab.busy -> Unit
            tab.section == HostSection.FILES && tab.document != null && tab.dirty -> confirm = "draft"
            tab.section == HostSection.FILES && tab.document != null -> tab.closeDocument()
            tab.section != HostSection.FILES -> tab.section = HostSection.FILES
            else -> workspace.active = null
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        if (workspace.tabs.isNotEmpty() && !focusTerminal) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SessionChip(selected = tab == null, label = "主机库", dotColor = null, onClick = { workspace.active = null })
                workspace.tabs.forEach { session ->
                    val (label, dotColor) = when {
                        session.busy || session.pendingKey != null -> "处理中" to palette.warn
                        session.online -> "在线" to palette.good
                        else -> "离线" to palette.tertiary
                    }
                    SessionChip(
                        selected = tab === session,
                        label = session.profile.name.ifBlank { session.profile.host },
                        dotColor = dotColor,
                        onClick = { workspace.active = session },
                    )
                }
            }
            SshHairline()
        }
        if (tab == null) {
            LaunchedEffect(foreground) {
                if (foreground) while (true) {
                    workspace.refreshPulses()
                    delay(15_000)
                }
            }
            pageState.SaveableStateProvider("hosts") {
                HostLibrary(workspace.hosts, workspace.selectedHost, { workspace.selectedHost = it }, workspace::open,
                    workspace::save, workspace::remove, leave, workspace::hasSavedPassword, workspace::saveCredentials,
                    workspace.editRequest, { workspace.editRequest = null }, pulses = workspace.pulses.states)
            }
        } else key(tab) {
            val doc = tab.document
            val pickTarget = rememberDownloadTarget(tab.downloads)
            val pickUpload = rememberUploadPicker(tab.uploads)
            LaunchedEffect(tab.section, tab.busy, tab.online, doc?.path, tab.changedDirectory) { tab.refreshChangedDirectory() }
            val hasWorkspace = tab.listing != null
            LaunchedEffect(tab, foreground, tab.section, tab.online) {
                if (foreground && tab.online && tab.section == HostSection.OVERVIEW) while (true) {
                    tab.sample()
                    delay(10_000)
                }
            }
            LaunchedEffect(tab, tab.section, tab.online) {
                if (tab.online && tab.section == HostSection.TERMINAL && tab.terminal?.phase == TerminalPhase.IDLE) tab.ensureTerminalStarted()
            }
            @Composable
            fun OfflineBanner() {
                if (!tab.online && tab.section != HostSection.CONTAINERS && (tab.section != HostSection.FILES || doc != null)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (tab.busy) "正在重新连接…" else "SSH 会话已断开", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        SshSoftPill(text = "重新连接", onClick = { workspace.reconnect(tab.profile) })
                    }
                }
            }
            @Composable
            fun TabBody() { when {
                hasWorkspace && tab.section == HostSection.CONTAINERS && tab.online && tab.docker != null ->
                    DockerPanel(tab.profile, tab.docker!!) { tab.section = HostSection.FILES }
                hasWorkspace && tab.section == HostSection.TERMINAL ->
                    TerminalScreen(tab.profile, tab.online, tab.terminal, focusTerminal, { terminalExpanded = !terminalExpanded }, tab::ensureTerminalStarted, ::back)
                hasWorkspace && tab.section == HostSection.TRANSFERS -> TransferWorkspace(tab)
                hasWorkspace && tab.section == HostSection.OVERVIEW -> ServerOverview(
                    tab.profile, tab.metrics, tab.sampling, tab.metricsError, tab.online, tab::sample,
                    workspace.snippets, tab.snippetRunning, tab.snippetResult, tab.snippetError,
                    onRunSnippet = tab::runSnippet, onAddSnippet = workspace::addSnippet, onDeleteSnippet = workspace::removeSnippet,
                    onDismissSnippetResult = tab::clearSnippetResult,
                )
                doc != null && tab.section == HostSection.FILES -> CodeEditor(doc, tab.draft, tab.busy, tab.error, { tab.draft = it }, tab::save, ::back, tab.editorSession)
                hasWorkspace && tab.online && tab.section == HostSection.FILES -> RemoteFilesScreen(tab.profile, tab.listing, tab.busy, tab.error, tab::open,
                    { tab.list(tab.listing!!.path.substringBeforeLast('/').ifEmpty { "/" }) }, { tab.list(tab.listing!!.path) }, { confirm = "disconnect" },
                    { file -> tab.showUploads = false; pickTarget(file) }, tab::changeEntry, tab::createFile, { tab.error = null },
                    { directory -> tab.showUploads = true; pickUpload(directory) })
                else -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (tab.busy) CircularProgressIndicator(Modifier.size(28.dp))
                    Spacer(Modifier.height(12.dp)); Text(tab.profile.name, style = MaterialTheme.typography.headlineSmall)
                    Text("${tab.profile.host} · ${tab.profile.port}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    Text(tab.error ?: if (tab.busy) "正在连接服务器…" else if (tab.pendingKey != null) "等待核对主机指纹" else "会话已断开")
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SshSoftPill(text = if (tab.busy) "取消连接" else "关闭会话", onClick = { workspace.disconnect(tab) })
                        if (!tab.busy && tab.pendingKey == null) SshSoftPill(text = "重新连接", onClick = { workspace.reconnect(tab.profile) })
                        if (!tab.busy && workspace.hosts.any { it.id == tab.profile.id }) SshSoftPill(text = "编辑主机", onClick = { workspace.edit(tab.profile) })
                    }
                }
            } }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 760.dp
                if (wide && hasWorkspace && !focusTerminal) {
                    Row(Modifier.fillMaxSize()) {
                        HostSectionRail(tab, Modifier.width(112.dp).fillMaxHeight())
                        VerticalDivider(color = sshPalette().separator)
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            OfflineBanner()
                            Box(Modifier.weight(1f).fillMaxWidth()) { TabBody() }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        if (hasWorkspace && !focusTerminal) SectionBar(tab)
                        OfflineBanner()
                        Box(Modifier.weight(1f).fillMaxWidth()) { TabBody() }
                    }
                }
            }
            val video = tab.media
            LaunchedEffect(video) {
                if (video != null) {
                    tab.media = null
                    val title = video.first.replace(Regex("[#$\\p{Cntrl}]"), " ").ifBlank { "远程视频" }
                    navigator.openVod("push_fallback", "$title\$${video.second}", title, "")
                }
            }
            val first = tab.pendingKey
            if (first != null) AlertDialog(onDismissRequest = { workspace.disconnect(tab) }, title = { Text("核对服务器指纹") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("首次连接 ${tab.profile.host}:${tab.profile.port}。请与服务器管理员提供的指纹核对后继续。")
                    Text(first.algorithm, style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(first.fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                } }, confirmButton = { TextButton(onClick = tab::acceptKey) { Text("信任并连接") } },
                dismissButton = { TextButton(onClick = { workspace.disconnect(tab) }) { Text("取消") } })
            tab.blockedKey?.let { changed ->
                AlertDialog(onDismissRequest = { workspace.disconnect(tab) }, title = { Text("主机指纹已变更") },
                    text = { SelectionContainer { Text("连接已停止。请与管理员核实。\n\n已记录\n${changed.expected}\n\n本次收到\n${changed.actual.fingerprint}") } },
                    confirmButton = { TextButton(onClick = { workspace.disconnect(tab) }) { Text("关闭会话") } })
            }
            if (confirm != null) AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (confirm == "draft") "放弃未保存的修改？" else "断开这台主机？") },
                text = { Text(if (confirm == "draft") "远端文件将保留上次保存的内容。" else "将关闭 ${tab.profile.name} 的会话。其他主机会继续连接。") },
                confirmButton = { TextButton(onClick = { if (confirm == "draft") tab.closeDocument() else workspace.disconnect(tab); confirm = null }) { Text(if (confirm == "draft") "放弃修改" else "断开") } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
        }
    }
    workspace.libraryError?.let { message ->
        AlertDialog(onDismissRequest = { workspace.libraryError = null }, title = { Text("主机资料") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { workspace.libraryError = null }) { Text("关闭") } })
    }
    workspace.credentialsFor?.let { profile -> PasswordDialog(profile, { workspace.credentialsFor = null }) { workspace.connect(profile, it.toByteArray(Charsets.UTF_8)) } }
}

@Composable
private fun SessionChip(selected: Boolean, label: String, dotColor: Color?, onClick: () -> Unit) {
    val palette = sshPalette()
    Row(
        Modifier.heightIn(min = 38.dp)
            .sshClick(pressed = 0.95f, onClick = onClick)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) palette.accentSoft else palette.fill)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dotColor != null) { SshStatusDot(dotColor, size = 8.dp); Spacer(Modifier.width(7.dp)) }
        Text(label, color = if (selected) palette.accent else palette.label, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 164.dp))
    }
}

@Composable
private fun PasswordDialog(profile: HostProfile, dismiss: () -> Unit, connect: (String) -> Unit) {
    var password by remember(profile) { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text("连接到 ${profile.name}") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("${profile.host} · ${profile.port}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = password, onValueChange = { password = it }, label = {Text("密码")}, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(enabled = password.isNotEmpty(), onClick = { val entered = password; password = ""; connect(entered) }) { Text("连接") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

internal enum class HostSection(val title: String) { FILES("文件"), TERMINAL("终端"), OVERVIEW("概览"), CONTAINERS("容器"), TRANSFERS("传输") }

@Composable
private fun HostSectionRail(tab: SshTab, modifier: Modifier = Modifier) {
    val downloads by tab.downloads.items.collectAsState()
    val uploads by tab.uploads.items.collectAsState()
    val transfers = downloads.size + uploads.size
    val alert = tab.metrics?.let { (it.cpuUsedFraction ?: 0.0) >= 0.9 || (it.memoryUsedFraction ?: 0.0) >= 0.9 || (it.rootDisk?.usedPercent ?: 0) >= 90 } ?: false
    val palette = sshPalette()
    Column(modifier.padding(vertical = 14.dp, horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (section in HostSection.values()) {
            val selected = tab.section == section
            val badgeCount = if (section == HostSection.TRANSFERS && transfers > 0) transfers else null
            val showAlert = section == HostSection.OVERVIEW && alert
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .sshClick(pressed = 0.97f, onClick = { tab.section = section })
                    .background(if (selected) palette.accentSoft else Color.Transparent)
                    .padding(vertical = 10.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showAlert) { SshStatusDot(palette.bad, size = 6.dp); Spacer(Modifier.width(4.dp)) }
                    Text(section.title, style = MaterialTheme.typography.labelLarge,
                        color = if (selected) palette.accent else palette.secondary,
                        fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium)
                }
                if (badgeCount != null) Text("$badgeCount", style = MaterialTheme.typography.labelSmall, color = palette.secondary)
            }
        }
    }
}

@Composable
private fun SectionBar(tab: SshTab) {
    val downloads by tab.downloads.items.collectAsState()
    val uploads by tab.uploads.items.collectAsState()
    val transfers = downloads.size + uploads.size
    val alert = tab.metrics?.let { (it.cpuUsedFraction ?: 0.0) >= 0.9 || (it.memoryUsedFraction ?: 0.0) >= 0.9 || (it.rootDisk?.usedPercent ?: 0) >= 90 } ?: false
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        SshSegmentedTabs(
            items = HostSection.values().toList(),
            selected = tab.section,
            onSelect = { tab.section = it },
            label = { it.title },
            badge = { if (it == HostSection.TRANSFERS && transfers > 0) transfers else null },
            alert = { it == HostSection.OVERVIEW && alert },
        )
    }
}

@Composable
private fun TransferWorkspace(tab: SshTab) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SshSoftPill(text = "下载", onClick = { tab.showUploads = false }, selected = !tab.showUploads)
            SshSoftPill(text = "上传", onClick = { tab.showUploads = true }, selected = tab.showUploads)
        }
        if (tab.showUploads) UploadPanel(tab.uploads) else TransferPanel(tab.downloads)
    }
}
