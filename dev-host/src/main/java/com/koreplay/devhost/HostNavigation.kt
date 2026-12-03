package com.koreplay.devhost

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.materials.HazeMaterials
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.github.tvbox.osc.mobile.extension.*

private data class Tab(val id: String, val label: String, val icon: ImageVector, val active: ImageVector, val order: Int, val plugin: NavTab? = null)

@Composable
internal fun HostNavigation(registry: ExtensionRegistry, shared: String?, consume: () -> Unit) {
    val controller = rememberNavController()
    val navigate = remember(controller, registry) {
        object : ExtensionNavigator {
            override fun openPage(id: String) {
                if (registry.page(id) != null) controller.navigate("page/${Uri.encode(id)}")
            }
            override fun back() {
                if (controller.currentDestination?.route == "page/{id}") controller.popBackStack()
            }
            override fun openSearch(keyword: String) { controller.navigate("search?q=${Uri.encode(keyword)}") }
            override fun openTmdbDetail(tmdbId: Int, isMovie: Boolean) { controller.navigate("tmdb/$tmdbId/$isMovie") }
            override fun openVod(sourceKey: String, vodId: String, name: String, pic: String) {
                controller.navigate("vod?source=${Uri.encode(sourceKey)}&id=${Uri.encode(vodId)}&name=${Uri.encode(name)}&pic=${Uri.encode(pic)}")
            }
        }
    }
    LaunchedEffect(shared) {
        if (shared != null) { controller.navigate("share?url=${Uri.encode(shared)}"); consume() }
    }
    CompositionLocalProvider(LocalExtensionNavigator provides navigate) {
        Surface(Modifier.fillMaxSize()) {
            NavHost(controller, startDestination = "tabs") {
                composable("tabs") { TabShell(registry, navigate) }
                composable("page/{id}") { entry ->
                    registry.page(entry.arguments?.getString("id").orEmpty())?.content?.invoke(navigate::back)
                }
                composable("search?q={q}") { entry ->
                    DebugPage("搜索", { controller.popBackStack() }) {
                        Text("关键词：${entry.arguments?.getString("q").orEmpty()}")
                        Button(onClick = { navigate.openVod("sample", "sample-1", "示例影片", "") }) { Text("打开示例详情") }
                    }
                }
                composable("vod?source={source}&id={id}&name={name}&pic={pic}") { entry ->
                    val args = entry.arguments
                    VodPreview(registry, args?.getString("source").orEmpty(), args?.getString("id").orEmpty(),
                        args?.getString("name").orEmpty(), args?.getString("pic").orEmpty()) { controller.popBackStack() }
                }
                composable("tmdb/{id}/{movie}") { entry ->
                    TmdbPreview(registry, entry.arguments?.getString("id")?.toIntOrNull() ?: 0,
                        entry.arguments?.getString("movie").toBoolean()) { controller.popBackStack() }
                }
                composable("share?url={url}") { entry -> DebugPage("收到推送", { controller.popBackStack() }) { Text(entry.arguments?.getString("url").orEmpty()) } }
            }
        }
    }
}

@Composable
private fun TabShell(registry: ExtensionRegistry, navigator: ExtensionNavigator) {
    val tabs = (listOf(Tab("home", "首页", Icons.Outlined.Home, Icons.Outlined.Home, 0),
        Tab("settings", "设置", Icons.Outlined.Settings, Icons.Outlined.Settings, 100)) +
        registry.navTabs.filter { it.visible() }.map { Tab(it.id, it.label, it.icon, it.activeIcon, it.order, it) }).sortedBy { it.order }
    var selected by rememberSaveable { mutableStateOf(tabs.firstOrNull { it.plugin?.openAtStartup?.invoke() == true }?.id ?: "home") }
    val current = tabs.firstOrNull { it.id == selected } ?: tabs.first { it.id == "home" }
    BackHandler(current.id != "home") { selected = "home" }
    val state = rememberSaveableStateHolder()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = maxWidth > maxHeight
        val backdrop = rememberHazeState()
        var barHeight by remember { mutableIntStateOf(0) }
        val bottom = if (rail) 0.dp else with(LocalDensity.current) { barHeight.toDp() }
        Row(Modifier.fillMaxSize()) {
            if (rail) NavigationRail { tabs.forEach { tab -> NavigationRailItem(selected = current.id == tab.id,
                onClick = { selected = tab.id }, icon = { Icon(if (current.id == tab.id) tab.active else tab.icon, tab.label) }, label = { Text(tab.label) }) } }
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().hazeSource(backdrop)) {
                    state.SaveableStateProvider(current.id) {
                        when (current.id) {
                            "home" -> DebugPage("插件调试", bottom = bottom) {
                                Text("内容扩展", style = MaterialTheme.typography.titleMedium)
                                Button(onClick = { navigator.openVod("sample", "sample-1", "示例影片", "") }) { Text("影片详情") }
                                Button(onClick = { navigator.openTmdbDetail(550, true) }) { Text("TMDB 面板") }
                                registry.preferredPlaySource()?.let { Text("首选站源：${it.sourceName}") }
                            }
                            "settings" -> DebugPage("设置", bottom = bottom) {
                                for ((group, entries) in registry.settingsEntries.groupBy { it.group }) {
                                    Text(group, style = MaterialTheme.typography.titleMedium)
                                    for (row in entries) SettingsRow(row, navigator)
                                }
                            }
                            else -> current.plugin?.content?.invoke(bottom)
                        }
                    }
                }
                if (!rail) NavigationBar(
                    modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeight = it.height }
                        .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(40.dp))
                        .hazeBlur(HazeInput.Sources(backdrop), HazeMaterials.regular(MaterialTheme.colorScheme.surface)),
                    containerColor = Color.Transparent,
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    tabs.forEach { tab -> NavigationBarItem(selected = current.id == tab.id, onClick = { selected = tab.id },
                        icon = { Icon(if (current.id == tab.id) tab.active else tab.icon, null) }, label = { Text(tab.label, maxLines = 1) }) }
                }
            }
        }
    }
}
