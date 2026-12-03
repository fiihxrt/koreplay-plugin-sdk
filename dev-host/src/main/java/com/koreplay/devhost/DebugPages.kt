package com.koreplay.devhost

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.tvbox.osc.mobile.extension.*

@Composable
internal fun DebugPage(title: String, back: (() -> Unit)? = null, bottom: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp).padding(top = 16.dp, bottom = bottom + 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (back != null) TextButton(onClick = back) { Text("返回") }
        Text(title, style = MaterialTheme.typography.headlineMedium)
        content()
    }
}

@Composable
internal fun SettingsRow(row: SettingsEntry, navigator: ExtensionNavigator) {
    ListItem(headlineContent = { Text(row.title) }, leadingContent = { Icon(row.icon, null, tint = row.iconColor) },
        supportingContent = { row.value()?.let { Text(it) } }, modifier = Modifier.clickable { row.onClick(navigator) })
}

@Composable
private fun Overlay(content: @Composable (OverlayHost) -> Unit) {
    var layer by remember { mutableStateOf<(@Composable (() -> Unit) -> Unit)?>(null) }
    Box(Modifier.fillMaxSize()) {
        content { layer = it }
        layer?.let { body -> Surface(Modifier.fillMaxSize().systemBarsPadding()) { body { layer = null } } }
    }
    BackHandler(layer != null) { layer = null }
}

@Composable
internal fun VodPreview(registry: ExtensionRegistry, source: String, id: String, name: String, pic: String, back: () -> Unit) {
    Overlay { show ->
        val title = name.ifBlank { "示例影片" }
        val context = DetailTabContext(title, id, "2026", source, true, null, isSystemInDarkTheme(), "$source/$id", show)
        var tabId by rememberSaveable { mutableStateOf("") }
        val tab = registry.detailTabs.find { it.id == tabId }
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
            TextButton(onClick = back) { Text("返回") }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            PrimaryScrollableTabRow(selectedTabIndex = (registry.detailTabs.indexOf(tab) + 1).coerceAtLeast(0)) {
                Tab(selected = tab == null, onClick = { tabId = "" }, text = { Text("简介") })
                registry.detailTabs.forEach { item -> Tab(item == tab, onClick = { tabId = item.id }, text = { Text(item.title) }) }
            }
            if (tab != null) tab.content(context) else {
                Text("站源：$source\n影片 ID：$id", modifier = Modifier.padding(vertical = 16.dp))
                Button(onClick = {
                    val progress = PlaybackProgress(null, title, source, source, id, pic, "示例集", 0, 15_000, 60_000)
                    registry.playbackListeners.forEach { it.onProgress(progress) }
                }) { Text("发送 15 秒示例进度") }
            }
        }
    }
}

@Composable
internal fun TmdbPreview(registry: ExtensionRegistry, id: Int, movie: Boolean, back: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Overlay { show ->
        DebugPage("TMDB $id", back) {
            for (action in registry.tmdbActions) Button(onClick = { selected = action.id }) { Text(action.label) }
            registry.tmdbActions.find { it.id == selected }?.panel?.invoke(TmdbPanelContext("示例影片", null, null,
                id, "2026", movie, { selected = null }, show))
        }
    }
}
