package com.github.tvbox.osc.mobile.ext.ssh

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun RemoteFilesScreen(
    profile: HostProfile,
    listing: RemoteListing?,
    busy: Boolean,
    error: String?,
    onOpen: (RemoteFile) -> Unit,
    onUp: () -> Unit,
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit,
    onDownload: (RemoteFile) -> Unit,
    onChangeEntry: (RemoteFile?, String, () -> Unit) -> Unit,
    onCreateFile: (String, () -> Unit) -> Unit,
    clearError: () -> Unit,
    onUpload: (String) -> Unit,
) {
    val path = listing?.path
    var menu by remember { mutableStateOf(false) }
    var naming by rememberSaveable(path) { mutableStateOf(false) }
    var creatingFile by rememberSaveable(path) { mutableStateOf(false) }
    var renamePath by rememberSaveable(path) { mutableStateOf<String?>(null) }
    var name by rememberSaveable(path) { mutableStateOf("") }
    var searching by rememberSaveable(path) { mutableStateOf(false) }
    var query by rememberSaveable(path) { mutableStateOf("") }
    val files = remember(listing, query) { listing?.files.orEmpty().filter { it.name.contains(query, ignoreCase = true) } }
    fun editName(file: RemoteFile?, newFile: Boolean = false) {
        creatingFile = newFile
        clearError()
        renamePath = file?.path
        name = file?.name.orEmpty()
        naming = true
        menu = false
    }
    RemotePane(busy, error, toolbar = {
        SshIconButton(Icons.Rounded.ArrowUpward, "上一级", onUp, enabled = !busy && !path.isNullOrBlank() && path.any { it != '/' }, size = 40.dp)
        Spacer(Modifier.width(4.dp))
        RemotePath(path ?: "远程目录", Modifier.weight(1f))
        SshIconButton(Icons.Rounded.Refresh, "刷新目录", onRefresh, enabled = !busy, size = 40.dp)
        Spacer(Modifier.width(4.dp))
        Box {
            SshIconButton(Icons.Rounded.MoreVert, "文件操作", { menu = true }, size = 40.dp)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("筛选文件") }, onClick = { menu = false; searching = true })
                DropdownMenuItem(text = { Text("新建文件") }, enabled = path != null && !busy, onClick = { editName(null, true) })
                DropdownMenuItem(text = { Text("新建目录") }, enabled = path != null && !busy, onClick = { editName(null) })
                if (path != null) DropdownMenuItem(text = { Text("上传文件") }, onClick = { menu = false; onUpload(path) })
                HorizontalDivider()
                DropdownMenuItem(text = { Text("断开连接") }, onClick = { menu = false; onDisconnect() })
            }
        }
    }) {
        if (searching) {
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), label = { Text("按文件名筛选") },
                trailingIcon = { TextButton(onClick = { query = ""; searching = false }) { Text("完成") } })
        }
        if (listing != null && files.isNotEmpty()) {
            key(profile, listing.path) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(files, key = { it.path }) { file ->
                        RemoteFileRow(file, enabled = !busy, onOpen = onOpen, onDownload = onDownload, onRename = { editName(it) })
                    }
                }
            }
        } else {
            val message = when {
                busy -> "正在读取远程目录…"
                error != null -> null
                listing == null -> "尚未读取目录"
                query.isNotEmpty() -> "没有匹配的文件"
                else -> "此目录为空"
            }
            if (message != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(message, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (naming) {
        val original = listing?.files?.firstOrNull { it.path == renamePath }
        AlertDialog(onDismissRequest = { if (!busy) naming = false },
            title = { Text(when { creatingFile -> "新建文件"; renamePath == null -> "新建目录"; else -> "重命名" }) },
            text = { Column {
                OutlinedTextField(name, { name = it }, enabled = !busy, label = { Text("名称") }, singleLine = true,
                    supportingText = { if (name.isNotEmpty() && !validEntryName(name)) Text("请输入单个有效名称，最多 255 字节") })
                if (error != null) RemoteError(error)
            } },
            confirmButton = { TextButton(enabled = !busy && validEntryName(name) && (renamePath == null || (original != null && name != original.name)),
                onClick = { if (creatingFile) onCreateFile(name) { naming = false } else onChangeEntry(original, name) { naming = false } }) { Text(if (renamePath == null) "创建" else "保存名称") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { naming = false }) { Text("取消") } })
    }
}

@Composable
private fun RemotePane(
    busy: Boolean,
    error: String?,
    toolbar: @Composable RowScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        // The session bar above this pane owns the top inset.
        val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        Column(Modifier.fillMaxSize().windowInsetsPadding(insets).padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                content = toolbar)
            HorizontalDivider()
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error != null) RemoteError(error)
            content()
        }
    }
}

@Composable
private fun RemotePath(path: String, modifier: Modifier) {
    key(path) {
        Text(path, modifier = modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
            maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RemoteError(message: String) {
    Box(Modifier.padding(vertical = 4.dp).heightIn(max = 90.dp).verticalScroll(rememberScrollState())
        .semantics { liveRegion = LiveRegionMode.Polite }) {
        SshWarningStrip(message.ifBlank { "远程操作失败" })
    }
}

private enum class EntryType(val label: String, val icon: ImageVector) {
    DIRECTORY("目录", Icons.Rounded.Folder),
    VIDEO("视频", Icons.Rounded.Movie),
    TEXT("文本文档", Icons.Rounded.Description),
    FILE("文件", Icons.AutoMirrored.Rounded.InsertDriveFile),
    LINK("符号链接", Icons.Rounded.Link),
    OTHER("特殊文件", Icons.AutoMirrored.Rounded.InsertDriveFile),
}

private val textExtensions = setOf(
    "txt", "md", "log", "csv", "tsv", "json", "xml", "html", "css", "yaml", "yml", "toml", "ini", "conf", "cfg",
    "properties", "env", "sh", "py", "js", "kt", "java", "sql", "srt", "vtt", "m3u", "m3u8",
)
private val textNames = setOf("readme", "license", "changelog", "dockerfile", "makefile", ".gitignore", ".editorconfig", ".bashrc")

private fun entryType(file: RemoteFile): EntryType = when (file.kind) {
    RemoteKind.DIRECTORY -> EntryType.DIRECTORY
    RemoteKind.LINK -> EntryType.LINK
    RemoteKind.OTHER -> EntryType.OTHER
    RemoteKind.FILE -> {
        val name = file.name.lowercase(Locale.ROOT)
        val extension = name.substringAfterLast('.', "")
        when {
            isRemoteVideo(name) -> EntryType.VIDEO
            extension in textExtensions || name in textNames -> EntryType.TEXT
            else -> EntryType.FILE
        }
    }
}

private val modifiedFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

@Composable
private fun RemoteFileRow(
    file: RemoteFile, enabled: Boolean, onOpen: (RemoteFile) -> Unit, onDownload: (RemoteFile) -> Unit,
    onRename: (RemoteFile) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val type = remember(file.name, file.kind) { entryType(file) }
    val tint = if (type == EntryType.DIRECTORY) colors.primary else colors.onSurfaceVariant
    val zone = ZoneId.systemDefault()
    val timestamp = remember(file.modified, zone) {
        try {
            modifiedFormat.format(Instant.ofEpochSecond(file.modified).atZone(zone))
        } catch (_: DateTimeException) {
            "时间未知"
        }
    }
    val details = buildString {
        append(type.label)
        if (file.kind == RemoteKind.FILE && file.size >= 0) {
            append(" · ").append(Formatter.formatShortFileSize(context, file.size))
        }
        append(" · ").append(timestamp)
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).sshRowClick(enabled = enabled) { onOpen(file) }
        .heightIn(min = 56.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).padding(start = 4.dp).background(tint.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            Icon(type.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = tint)
        }
        Column(Modifier.weight(1f)) {
            Text(file.name, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(details, style = MaterialTheme.typography.bodySmall, color = sshPalette().secondary)
        }
        if (file.kind == RemoteKind.FILE) {
            SshIconButton(Icons.Rounded.Download, "下载 ${file.name}", { onDownload(file) }, size = 40.dp)
        }
        var actions by remember(file.path) { mutableStateOf(false) }
        Box {
            SshIconButton(Icons.Rounded.MoreVert, "更多操作 ${file.name}", { actions = true }, enabled = enabled, size = 40.dp)
            DropdownMenu(expanded = actions, onDismissRequest = { actions = false }) {
                DropdownMenuItem(text = { Text("重命名") }, onClick = { actions = false; onRename(file) })
            }
        }
    }
}
