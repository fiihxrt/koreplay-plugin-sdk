package com.github.tvbox.osc.mobile.ext.webpages

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.key
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.github.tvbox.osc.mobile.extension.ExtensionNavigator

/** Behavioral port of the old SiteLibrary.java: owns the site list, the active browser, and the
 * add/edit/switch/options flows. Not itself a Composable so [PluginEntry] can call [back] from a
 * plain OnBackPressedCallback. */
internal class SiteLibraryState(
    private val context: Context,
    var navigator: ExtensionNavigator,
    private val surfaceColor: Int,
) {
    private val prefs = context.getSharedPreferences("webpages.library", Context.MODE_PRIVATE)
    val sites = mutableStateListOf<Site>().also { it.addAll(Sites.load(context)) }
    var defaultUrl by mutableStateOf(prefs.getString("default", "") ?: "")
        private set
    var active by mutableStateOf<Site?>(null)
        private set
    var controller by mutableStateOf<BrowserController?>(null)
        private set
    var showSwitcher by mutableStateOf(false)
    var optionsTarget by mutableStateOf<Int?>(null)
    var editTarget by mutableStateOf<Int?>(null)
    var parentBack: (() -> Unit)? = null

    init {
        var first = find(defaultUrl) ?: Sites.selected(context)
        if (first == null && sites.isNotEmpty()) first = sites[0]
        display(first)
    }

    private fun find(url: String): Site? = sites.find { it.url.toString() == url }

    private fun setDefault(s: Site?) {
        defaultUrl = s?.url?.toString() ?: ""
        prefs.edit().putString("default", defaultUrl).apply()
    }

    fun loadSelection() {
        var s = Sites.selected(context)
        if (s == null) s = find(defaultUrl)
        if (s == null && sites.isNotEmpty()) s = sites[0]
        display(s)
    }

    fun display(site: Site?) {
        if (controller != null && site != null && active == site) return
        val reopenFull = controller?.isFull() == true
        controller?.close()
        controller = null
        active = site
        if (site == null) return
        Sites.select(context, site)
        if (defaultUrl.isEmpty() || find(defaultUrl) == null) setDefault(site)
        val next = BrowserController(
            host = context,
            site = site,
            navigator = { navigator },
            switchSite = { showSwitcher = true },
            exit = { fallbackBack() },
            surfaceColor = surfaceColor,
        )
        controller = next
        if (reopenFull) next.setFullPage(true)
    }

    fun back() {
        val c = controller
        if (c == null) fallbackBack() else c.goBack()
    }

    private fun fallbackBack() {
        parentBack?.invoke()
    }

    fun close() {
        controller?.close()
        controller = null
    }

    fun setAsDefault(s: Site) = setDefault(s)

    fun removeSite(index: Int) {
        val s = sites[index]
        sites.removeAt(index)
        Sites.save(context, sites)
        if (s.url.toString() == defaultUrl) setDefault(sites.firstOrNull())
        loadSelection()
    }

    /** Validates and saves one or more pasted lines (add) or a single edited entry. Returns an
     * error message to show, or null on success. */
    fun save(index: Int, title: String, urlsText: String): String? {
        val editing = index >= 0
        val lines = urlsText.trim().split(Regex("\\r?\\n+"))
        if (lines.size > 1 && (editing || title.isNotEmpty())) return "单条链接可设置名称"
        val next = sites.toMutableList()
        var additions = 0
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val url = Sites.parse(line) ?: return "请输入有效的 HTTP 或 HTTPS 地址"
            var duplicate = false
            for (i in next.indices) if (i != index && next[i].url == url) { duplicate = true; break }
            if (duplicate) continue
            val site = Site(if (title.isEmpty()) url.host() else title, url)
            if (editing) next[index] = site else next.add(site)
            additions++
        }
        if (additions == 0) return if (urlsText.trim().isEmpty()) "请输入网页地址" else "这个网页已经添加"
        val previous = if (editing) sites[index] else null
        Sites.save(context, next)
        sites.clear()
        sites.addAll(next)
        if (!editing && active == null) Sites.select(context, next[0])
        if (editing && active != null && previous != null && active!!.url == previous.url)
            Sites.select(context, next[index])
        if (editing && previous != null && previous.url.toString() == defaultUrl) setDefault(next[index])
        loadSelection()
        return null
    }
}

@Composable
internal fun SiteLibraryScreen(state: SiteLibraryState, modifier: Modifier = Modifier) {
    val palette = modernPalette()
    val config = LocalConfiguration.current
    val wide = config.orientation == Configuration.ORIENTATION_LANDSCAPE && config.screenWidthDp >= 700

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.modernClick(pressed = 0.97f) { state.showSwitcher = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(palette.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Public, null, tint = palette.accent, modifier = Modifier.size(17.dp))
                }
                Text(
                    state.active?.title ?: "网页",
                    color = palette.label,
                    fontSize = ModernTokens.Headline,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 10.dp).widthIn(max = 200.dp),
                )
                Icon(Icons.Rounded.KeyboardArrowDown, null, tint = palette.tertiary,
                    modifier = Modifier.size(20.dp).padding(start = 2.dp))
            }
            Spacer(Modifier.weight(1f))
            val enabled = state.active != null
            ModernIconButton(Icons.Rounded.Refresh, "刷新网页", { state.controller?.reload() }, enabled = enabled)
            Spacer(Modifier.width(6.dp))
            ModernIconButton(Icons.Rounded.Fullscreen, "进入全屏", { state.controller?.setFullPage(true) }, enabled = enabled)
        }
        Hairline()
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val controller = state.controller
            if (controller != null) {
                key(controller) {
                    AndroidView(factory = { controller.frame }, modifier = Modifier.fillMaxSize())
                }
            } else {
                EmptySiteState(onAdd = { state.editTarget = -1 })
            }
        }
    }

    ModernSheetHost(
        visible = state.showSwitcher,
        onDismiss = { state.showSwitcher = false },
        wide = wide,
        title = "切换站点",
        subtitle = if (state.sites.isEmpty()) null else "共 ${state.sites.size} 个站点",
        trailing = { ModernSoftPill("添加", { state.showSwitcher = false; state.editTarget = -1 }, icon = Icons.Rounded.Add) },
    ) {
        SiteSwitcherList(
            state = state,
            onPick = { s -> state.showSwitcher = false; state.display(s) },
            onManage = { i -> state.showSwitcher = false; state.optionsTarget = i },
        )
    }
    val optionsIndex = state.optionsTarget
    val optionsSite = optionsIndex?.let { state.sites.getOrNull(it) }
    ModernSheetHost(
        visible = optionsSite != null,
        onDismiss = { state.optionsTarget = null },
        wide = wide,
        title = optionsSite?.title ?: "",
        subtitle = optionsSite?.url?.host(),
    ) {
        if (optionsIndex != null && optionsSite != null) {
            OptionsContent(
                state = state,
                index = optionsIndex,
                site = optionsSite,
                onDismiss = { state.optionsTarget = null },
                onEdit = { state.optionsTarget = null; state.editTarget = optionsIndex },
            )
        }
    }
    val editIndex = state.editTarget
    if (editIndex != null) {
        EditSiteDialog(state = state, index = editIndex, onDismiss = { state.editTarget = null })
    }
}

@Composable
private fun EmptySiteState(onAdd: () -> Unit) {
    val palette = modernPalette()
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(palette.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Public, null, tint = palette.accent, modifier = Modifier.size(30.dp))
        }
        Text("添加第一个网页", color = palette.label, fontSize = ModernTokens.LargeTitle, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 20.dp, bottom = 7.dp))
        Text("支持单个链接，也可以每行粘贴一个。", color = palette.secondary, fontSize = ModernTokens.Subhead)
        ModernButton("添加网页", onAdd, icon = Icons.Rounded.Add, modifier = Modifier.padding(top = 24.dp))
    }
}

/** Shared chrome for both sheet shapes: a bottom sheet in portrait/narrow windows, a right-docked
 * panel in wide landscape ones — bold title row with a close button either way, grip handle only
 * where the sheet itself is draggable. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ModernSheetHost(
    visible: Boolean,
    onDismiss: () -> Unit,
    wide: Boolean,
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!visible) return
    val palette = modernPalette()
    if (wide) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.30f))
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            )
            Surface(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(0.92f).width(380.dp),
                shape = RoundedCornerShape(topStart = ModernTokens.SheetRadius, bottomStart = ModernTokens.SheetRadius),
                color = palette.card,
            ) {
                Column(Modifier.fillMaxSize()) {
                    SheetHeader(title, subtitle, trailing, onDismiss)
                    Hairline()
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), content = content)
                }
            }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.card,
            dragHandle = null,
            shape = RoundedCornerShape(topStart = ModernTokens.SheetRadius, topEnd = ModernTokens.SheetRadius),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally).padding(top = 7.dp)
                        .size(width = 36.dp, height = 5.dp).clip(RoundedCornerShape(999.dp)).background(palette.fillStrong),
                )
                SheetHeader(title, subtitle, trailing, onDismiss)
                Column(
                    Modifier.padding(horizontal = 12.dp).heightIn(max = 460.dp),
                    content = content,
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String?, trailing: (@Composable () -> Unit)?, onClose: () -> Unit) {
    val palette = modernPalette()
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = palette.label, fontSize = ModernTokens.LargeTitle, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = palette.secondary, fontSize = ModernTokens.Footnote,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (trailing != null) {
            trailing()
            Spacer(Modifier.width(8.dp))
        }
        ModernIconButton(Icons.Rounded.Close, "关闭", onClose, size = 30.dp, iconSize = 14.dp, tint = palette.secondary)
    }
}

@Composable
private fun SiteSwitcherList(
    state: SiteLibraryState,
    onPick: (Site) -> Unit,
    onManage: (Int) -> Unit,
) {
    val palette = modernPalette()
    LazyColumn {
        items(state.sites.size) { i ->
            val s = state.sites[i]
            val selected = state.active?.url == s.url
            Row(
                Modifier.fillMaxWidth().height(64.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) palette.accentSoft else Color.Transparent)
                    .modernClick(pressed = 0.98f) { onPick(s) }
                    .padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    InitialAvatar(s.title, size = 38.dp)
                    if (selected) {
                        Box(
                            Modifier.align(Alignment.BottomEnd).size(16.dp).clip(CircleShape)
                                .background(palette.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Check, null, tint = palette.onAccent, modifier = Modifier.size(10.dp))
                        }
                    }
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(s.title, color = palette.label, fontSize = ModernTokens.Body,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (s.title != s.url.host()) {
                        Text(s.url.host(), color = palette.secondary, fontSize = ModernTokens.Footnote,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
                    }
                }
                if (s.url.toString() == state.defaultUrl) {
                    Text("默认", color = palette.accent, fontSize = ModernTokens.Footnote, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(end = 4.dp))
                }
                ModernIconButton(Icons.Rounded.MoreVert, "管理 ${s.title}", { onManage(i) }, size = 32.dp, iconSize = 17.dp,
                    tint = palette.tertiary)
            }
        }
    }
}

@Composable
private fun OptionsContent(state: SiteLibraryState, index: Int, site: Site, onDismiss: () -> Unit, onEdit: () -> Unit) {
    var confirmRemove by remember { mutableStateOf(false) }
    Column {
        OptionRow(Icons.Rounded.Star, "设为默认站点", Color(0xFFFF9500)) {
            state.setAsDefault(site)
            onDismiss()
        }
        Hairline(start = 56.dp)
        OptionRow(Icons.Rounded.Edit, "编辑名称和地址", Color(0xFF0A84FF)) { onEdit() }
        Hairline(start = 56.dp)
        OptionRow(Icons.Rounded.Delete, "移除站点", Color(0xFFFF3B30), destructive = true) { confirmRemove = true }
    }
    if (confirmRemove) {
        ModernConfirmDialog(
            title = "移除\u201c${site.title}\u201d？",
            message = "这不会影响已经打开的其他标签页。",
            confirmLabel = "移除",
            destructive = true,
            onDismiss = { confirmRemove = false },
            onConfirm = {
                confirmRemove = false
                onDismiss()
                state.removeSite(index)
            },
        )
    }
}

@Composable
private fun OptionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tileColor: Color, destructive: Boolean = false, onClick: () -> Unit) {
    val palette = modernPalette()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).rowClick(onClick = onClick)
            .padding(start = 14.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(tileColor), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
        Text(
            label,
            color = if (destructive) Color(0xFFFF3B30) else palette.label,
            fontSize = ModernTokens.Body,
            modifier = Modifier.padding(start = 14.dp),
        )
    }
}

/** Centered iOS-flavored confirm dialog: title + message, hairline-split Cancel/Confirm. */
@Composable
private fun ModernConfirmDialog(
    title: String,
    message: String?,
    confirmLabel: String,
    destructive: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = modernPalette()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.width(280.dp)
                .shadow(18.dp, RoundedCornerShape(20.dp), ambientColor = Color.Black.copy(alpha = 0.22f), spotColor = Color.Black.copy(alpha = 0.26f))
                .clip(RoundedCornerShape(20.dp)).background(palette.card),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, color = palette.label, fontSize = ModernTokens.Headline, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center)
                if (!message.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(message, color = palette.secondary, fontSize = ModernTokens.Footnote, lineHeight = 17.sp,
                        textAlign = TextAlign.Center)
                }
            }
            ModernDialogActions("取消", confirmLabel, onDismiss, onConfirm, destructive = destructive)
        }
    }
}

@Composable
private fun EditSiteDialog(state: SiteLibraryState, index: Int, onDismiss: () -> Unit) {
    val palette = modernPalette()
    val editing = index >= 0
    val existing = if (editing) state.sites.getOrNull(index) else null
    var name by remember { mutableStateOf(existing?.title ?: "") }
    var urls by remember { mutableStateOf(existing?.url?.toString() ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 340.dp)
                .shadow(18.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black.copy(alpha = 0.22f), spotColor = Color.Black.copy(alpha = 0.26f))
                .clip(RoundedCornerShape(24.dp))
                .background(palette.card),
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(palette.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Public, null, tint = palette.accent, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(if (editing) "编辑网页" else "添加网页", color = palette.label, fontSize = ModernTokens.Headline,
                            fontWeight = FontWeight.Bold)
                        Text(
                            if (editing) "更新名称或地址" else "支持单个链接，也可以每行粘贴一个",
                            color = palette.secondary, fontSize = ModernTokens.Footnote,
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                ModernLabeledField(
                    label = "名称",
                    value = name,
                    onValueChange = { name = it },
                    placeholder = "可选，默认取自域名",
                    icon = Icons.Rounded.Edit,
                    singleLine = true,
                )
                Spacer(Modifier.height(12.dp))
                ModernLabeledField(
                    label = "地址",
                    value = urls,
                    onValueChange = { urls = it },
                    placeholder = if (editing) "网页地址" else "网页地址，每行一个",
                    icon = Icons.Rounded.Link,
                    singleLine = editing,
                    minLines = if (editing) 1 else 3,
                    maxLines = 6,
                    isError = error != null,
                )
                if (error != null) {
                    Text(error!!, color = Color(0xFFFF3B30), fontSize = ModernTokens.Footnote, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp))
                }
            }
            ModernDialogActions(
                dismissLabel = "取消",
                confirmLabel = "保存",
                onDismiss = onDismiss,
                onConfirm = {
                    val failure = state.save(index, name.trim(), urls)
                    if (failure != null) error = failure else onDismiss()
                },
            )
        }
    }
}
