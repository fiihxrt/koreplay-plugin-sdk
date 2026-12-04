package com.github.tvbox.osc.mobile.ext.ssh

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun HostLibrary(
    hosts: List<HostProfile>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onConnect: (HostProfile) -> Unit,
    onSave: (HostProfile) -> Unit,
    onDelete: (HostProfile) -> Unit,
    onBack: () -> Unit,
    hasSavedPassword: (HostProfile) -> Boolean,
    onSaveCredentials: (HostProfile, String, Boolean) -> Boolean,
    editRequest: String? = null,
    clearEditRequest: () -> Unit = {},
    pulses: Map<String, HostPulseState> = emptyMap(),
) {
    var query by rememberSaveable { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    var importText by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(editRequest) {
        val requestedId = editRequest ?: return@LaunchedEffect
        if (hosts.any { it.id == requestedId }) {
            focus.clearFocus()
            deleteId = null
            adding = false
            editId = requestedId
        }
        clearEditRequest()
    }
    LaunchedEffect(toast) {
        if (toast != null) {
            kotlinx.coroutines.delay(2200)
            toast = null
        }
    }
    val editing = hosts.firstOrNull { it.id == editId }
    val closeEditor = {
        adding = false
        editId = null
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            if (adding || editing != null) {
                key(editId) {
                    val savedPassword = remember { editing?.let(hasSavedPassword) ?: false }
                    HostEditor(
                        profile = editing,
                        hasSavedPassword = savedPassword,
                        onDismiss = closeEditor,
                        onSave = { profile, password, rememberPassword ->
                            val saved = onSaveCredentials(profile, password, rememberPassword)
                            if (saved) {
                                if (!profile.matchesQuery(query.trim())) query = ""
                                if (!profile.favorite) favoritesOnly = false
                                onSelect(profile.id)
                            }
                            saved
                        },
                    )
                }
                return@Box
            }

            val needle = query.trim()
            val visible = hosts.filter { (!favoritesOnly || it.favorite) && it.matchesQuery(needle) }
            val add = {
                focus.clearFocus()
                editId = null
                adding = true
            }
            val toggleFavorite = { profile: HostProfile -> onSave(profile.copy(favorite = !profile.favorite)) }
            BackHandler(onBack = onBack)
            Column(Modifier.fillMaxSize()) {
                HostToolbar("主机库", onBack) {
                    Box {
                        SshIconButton(Icons.Rounded.MoreVert, "更多操作", { showMenu = true }, size = 40.dp)
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(text = { Text("导出到剪贴板") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                                enabled = hosts.isNotEmpty(), onClick = {
                                    showMenu = false
                                    clipboard.setText(AnnotatedString(exportHostsJson(hosts)))
                                    toast = "已导出 ${hosts.size} 台主机到剪贴板"
                                })
                            DropdownMenuItem(text = { Text("从剪贴板导入") }, leadingIcon = { Icon(Icons.Rounded.ContentPaste, null) },
                                onClick = {
                                    showMenu = false
                                    val text = clipboard.getText()?.text.orEmpty()
                                    importText = text
                                })
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    SshButton(text = "添加主机", onClick = add, icon = Icons.Rounded.Add, height = 40.dp)
                }
                if (hosts.isEmpty()) {
                    EmptyLibrary(Icons.Rounded.Dns, "还没有主机", "添加主机", add)
                    return@Column
                }
                HostList(
                    hosts = visible,
                    total = hosts.size,
                    favorites = hosts.count { it.favorite },
                    query = query,
                    onQuery = { query = it },
                    favoritesOnly = favoritesOnly,
                    onFilter = { favoritesOnly = it },
                    listState = listState,
                    modifier = Modifier.fillMaxSize(),
                    onConnect = { profile -> focus.clearFocus(); onSelect(profile.id); onConnect(profile) },
                    onFavorite = toggleFavorite,
                    onWake = { profile -> sendWakeOnLan(profile.macAddress).fold(
                        { toast = "已向 ${profile.name} 发送网络唤醒信号" },
                        { toast = "网络唤醒发送失败" },
                    ) },
                    onEdit = { profile -> focus.clearFocus(); editId = profile.id },
                    onDelete = { profile -> focus.clearFocus(); deleteId = profile.id },
                    pulses = pulses,
                )
            }
            toast?.let { message ->
                Box(Modifier.fillMaxWidth().fillMaxHeight().padding(bottom = 28.dp), contentAlignment = Alignment.BottomCenter) {
                    Surface(shape = RoundedCornerShape(999.dp), color = sshPalette().label.copy(alpha = 0.92f)) {
                        Text(message, color = MaterialTheme.colorScheme.surface, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                    }
                }
            }
        }
    }
    hosts.firstOrNull { it.id == deleteId }?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("删除主机？") },
            text = { Text("将从主机库移除“${profile.name}”（${profile.endpoint()}）。") },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    deleteId = null
                    onDelete(profile)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    importText?.let { text ->
        val parsed = remember(text) { runCatching { parseHostsJson(text) }.getOrDefault(emptyList()) }
        AlertDialog(
            onDismissRequest = { importText = null },
            title = { Text("从剪贴板导入主机") },
            text = { Text(if (parsed.isEmpty()) "剪贴板内容不是有效的主机导出数据（不会导入已保存的密码，需要重新填写）。" else "检测到 ${parsed.size} 台主机，是否导入？不会包含密码，需要在编辑中重新填写。") },
            dismissButton = { TextButton(onClick = { importText = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = parsed.isNotEmpty(), onClick = {
                    parsed.forEach(onSave)
                    toast = "已导入 ${parsed.size} 台主机"
                    importText = null
                }) { Text("导入") }
            },
        )
    }
}

private fun HostProfile.endpoint(): String {
    val address = if (':' in host && !host.startsWith('[')) "[$host]" else host
    return "$user@$address:$port"
}

private fun HostProfile.matchesQuery(needle: String): Boolean = needle.isEmpty() ||
    name.contains(needle, ignoreCase = true) || endpoint().contains(needle, ignoreCase = true) ||
    group.contains(needle, ignoreCase = true)

@Composable
internal fun HostToolbar(title: String, onBack: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SshIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack, size = 44.dp)
        Spacer(Modifier.width(4.dp))
        Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold)
        action()
    }
    SshHairline()
}

/**
 * Lays hosts out as a responsive grid of cards (1 column on a phone, 2-3 on a wide landscape
 * screen) instead of a fixed single-column list paired with a separate master-detail panel.
 * Removing the detail panel is the point: it only ever repeated what the card's own expand
 * affordance already shows, while adding an extra "select, then connect" step. Tapping a card's
 * body connects immediately, matching the one-tap flow a server-management app's list should
 * have; secondary actions (edit, delete, wake) live behind the card's own overflow menu so the
 * primary tap target never has more than a star and a chevron sharing it.
 */
@Composable
private fun HostList(
    hosts: List<HostProfile>, total: Int, favorites: Int,
    query: String, onQuery: (String) -> Unit, favoritesOnly: Boolean, onFilter: (Boolean) -> Unit,
    listState: LazyListState, modifier: Modifier,
    onConnect: (HostProfile) -> Unit, onFavorite: (HostProfile) -> Unit, onWake: (HostProfile) -> Unit,
    onEdit: (HostProfile) -> Unit, onDelete: (HostProfile) -> Unit,
    pulses: Map<String, HostPulseState> = emptyMap(),
) {
    var expandedIds by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val focus = LocalFocusManager.current
    val groups = hosts.groupBy { it.group }
    val showGroups = groups.keys.any { it.isNotBlank() }
    BoxWithConstraints(modifier) {
        val columns = when {
            maxWidth < 560.dp -> 1
            maxWidth < 1060.dp -> 2
            else -> 3
        }
        LazyColumn(
            Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("搜索主机") }, placeholder = { Text("名称、地址、用户或分组") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = if (query.isEmpty()) null else ({
                            androidx.compose.material3.IconButton(onClick = { onQuery("") }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.Close, "清除搜索")
                            }
                        }),
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SshSoftPill(text = "全部 $total", onClick = { onFilter(false) }, selected = !favoritesOnly)
                        SshSoftPill(text = "收藏 $favorites", onClick = { onFilter(true) }, selected = favoritesOnly, icon = Icons.Rounded.Star)
                    }
                }
            }
            if (hosts.isEmpty()) {
                item(key = "empty") {
                    val searching = query.isNotBlank()
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (searching) "没有匹配的主机" else "还没有收藏的主机", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { if (searching) onQuery("") else onFilter(false) }) {
                            Text(if (searching) "清除搜索" else "查看全部主机")
                        }
                    }
                }
            }
            for ((group, profiles) in groups) {
                if (showGroups) item(key = "group:$group") {
                    Text(group.ifBlank { "未分组" }, Modifier.padding(start = 4.dp, top = 8.dp),
                        style = MaterialTheme.typography.labelLarge, color = sshPalette().secondary)
                }
                val rows = profiles.chunked(columns)
                items(rows.size, key = { "row:$group:${rows[it].first().id}" }) { rowIndex ->
                    val rowProfiles = rows[rowIndex]
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                        for (profile in rowProfiles) {
                            Box(Modifier.weight(1f)) {
                                HostRow(
                                    profile = profile,
                                    pulse = pulses[profile.id],
                                    expanded = profile.id in expandedIds,
                                    onToggleExpand = { expandedIds = if (profile.id in expandedIds) expandedIds - profile.id else expandedIds + profile.id },
                                    onConnect = { onConnect(profile) },
                                    onFavorite = { onFavorite(profile) },
                                    onWake = { onWake(profile) },
                                    onEdit = { onEdit(profile) },
                                    onDelete = { onDelete(profile) },
                                )
                            }
                        }
                        repeat(columns - rowProfiles.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/**
 * Collapsed by default (name, endpoint, a one-line status glance) — tapping the body connects
 * right away; tapping the chevron expands live CPU/memory/disk details in place
 * without opening a connection.
 * Edit, delete and wake-on-LAN sit behind the card's own overflow menu, since they're reached far
 * less often than connecting or glancing at load.
 */
@Composable
private fun HostRow(
    profile: HostProfile, pulse: HostPulseState?, expanded: Boolean, onToggleExpand: () -> Unit,
    onConnect: () -> Unit, onFavorite: () -> Unit, onWake: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit,
) {
    val palette = sshPalette()
    var showMenu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = palette.fill, contentColor = palette.label) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 76.dp).sshClick(onClick = onConnect)
                    .padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HostGlyph(Icons.Rounded.Dns)
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(profile.endpoint(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                        color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!expanded) HostPulseSummary(pulse)
                }
                if (pulse != null) SshIconButton(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if (expanded) "收起详情" else "展开详情", onToggleExpand, size = 40.dp,
                )
                FavoriteButton(profile, onFavorite)
                Box {
                    SshIconButton(Icons.Rounded.MoreVert, "更多操作：${profile.name}", { showMenu = true }, size = 40.dp)
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        if (profile.macAddress.isNotBlank()) DropdownMenuItem(
                            text = { Text("网络唤醒") }, leadingIcon = { Icon(Icons.Rounded.Bolt, null) },
                            onClick = { showMenu = false; onWake() },
                        )
                        DropdownMenuItem(text = { Text("编辑") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                            onClick = { showMenu = false; onEdit() })
                        DropdownMenuItem(text = { Text("删除") }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = palette.bad) },
                            onClick = { showMenu = false; onDelete() })
                    }
                }
            }
            if (expanded && pulse != null) HostRowExpandedDetail(pulse)
        }
    }
}

@Composable
private fun HostRowExpandedDetail(pulse: HostPulseState) {
    val palette = sshPalette()
    val metrics = pulse.metrics
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, bottom = 14.dp, top = 2.dp)) {
        when {
            pulse.loading && metrics == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                SshStatusDot(palette.tertiary, size = 6.dp)
                Spacer(Modifier.width(6.dp))
                Text("正在检测主机状态…", style = MaterialTheme.typography.bodySmall, color = palette.secondary)
            }
            metrics != null && metrics.kernelName == "Linux" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricDetailRow(Icons.Rounded.Speed, "CPU", metrics.cpuUsedFraction)
                MetricDetailRow(Icons.Rounded.Layers, "内存", metrics.memoryUsedFraction)
                metrics.rootDisk?.let { MetricDetailRow(Icons.Rounded.SdStorage, "磁盘", it.usedPercent / 100.0) }
                metrics.uptimeSeconds?.let { uptime ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Schedule, null, Modifier.size(16.dp), tint = palette.tertiary)
                            Spacer(Modifier.width(8.dp))
                            Text("运行时间", style = MaterialTheme.typography.bodySmall, color = palette.secondary)
                        }
                        Text(formatUptimeShort(uptime), style = MaterialTheme.typography.bodySmall, color = palette.label)
                    }
                }
            }
            pulse.online == true && metrics == null -> Text("暂无主机指标，稍后会自动重试", style = MaterialTheme.typography.bodySmall, color = palette.tertiary)
            metrics != null -> Text("仅支持读取 Linux 主机指标", style = MaterialTheme.typography.bodySmall, color = palette.tertiary)
            pulse.online == false -> Text(pulse.error ?: "暂时无法读取主机指标", style = MaterialTheme.typography.bodySmall, color = palette.tertiary)
            else -> Text("暂无主机指标", style = MaterialTheme.typography.bodySmall, color = palette.tertiary)
        }
    }
}

@Composable
private fun MetricDetailRow(icon: ImageVector, label: String, fraction: Double?) {
    val palette = sshPalette()
    val color = palette.levelColor(fraction)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = palette.tertiary)
        Spacer(Modifier.width(8.dp))
        Text(label, Modifier.width(44.dp), style = MaterialTheme.typography.bodySmall, color = palette.secondary)
        Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(999.dp)).background(palette.fillStrong)) {
            if (fraction != null) Box(
                Modifier.fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f)).height(6.dp)
                    .clip(RoundedCornerShape(999.dp)).background(color),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            fraction?.let { "${Math.round(it * 1000) / 10.0}%" } ?: "--",
            Modifier.width(44.dp), style = MaterialTheme.typography.bodySmall, color = palette.label,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

private fun formatUptimeShort(seconds: Long): String {
    val days = seconds / 86400
    val hours = seconds / 3600 % 24
    return when {
        days > 0 -> "$days 天 $hours 小时"
        hours > 0 -> "$hours 小时"
        else -> "${seconds / 60} 分钟"
    }
}

/**
 * Compact status line for a host card, using metrics that [HostPulseController]
 * safely probes in the background
 * (only already-trusted, password-saved hosts; see that class for the full rationale).
 */
@Composable
private fun HostPulseSummary(pulse: HostPulseState?) {
    if (pulse == null) return
    val palette = sshPalette()
    val metrics = pulse.metrics
    val (dot, text) = when {
        pulse.loading && metrics == null -> palette.tertiary to "检测中…"
        pulse.online == true && metrics != null && metrics.kernelName == "Linux" -> {
            val cpu = metrics.cpuUsedFraction?.let { "CPU ${Math.round(it * 100)}%" }
            val mem = metrics.memoryUsedFraction?.let { "内存 ${Math.round(it * 100)}%" }
            palette.good to listOfNotNull(cpu, mem).ifEmpty { listOf("在线") }.joinToString(" · ")
        }
        pulse.online == true -> palette.good to "在线"
        pulse.online == false -> palette.tertiary to "离线"
        else -> return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SshStatusDot(dot, size = 6.dp)
        Spacer(Modifier.width(5.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HostGlyph(icon: ImageVector) {
    Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(sshPalette().fillStrong),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(23.dp), tint = sshPalette().secondary)
    }
}

@Composable
private fun FavoriteButton(profile: HostProfile, onClick: () -> Unit) {
    SshIconButton(
        if (profile.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
        if (profile.favorite) "取消收藏${profile.name}" else "收藏${profile.name}",
        onClick, size = 44.dp,
        tint = if (profile.favorite) sshPalette().warn else sshPalette().label,
    )
}

@Composable
private fun EmptyLibrary(icon: ImageVector, title: String, actionLabel: String? = null, onAction: () -> Unit = {}) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HostGlyph(icon)
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (actionLabel != null) SshButton(text = actionLabel, onClick = onAction)
        }
    }
}
