package com.github.tvbox.osc.mobile.extension

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp

/**
 * 扩展插件的接入点（本体接口，所有插件共用）。
 *
 * 扩展插件的代码放在 `com.github.tvbox.osc.mobile.ext.<插件 id>` 包下，打包时自动成为一个独立插件。
 * 入口类固定为 `com.github.tvbox.osc.mobile.ext.<插件 id>.PluginEntry`，无参构造，实现本接口。
 * 界面插件启动时调用 [register]，插件在这里登记自己的设置项、页面、底部 tab 等；
 * 没装这个插件，界面里就没有这些入口。
 *
 * 这些类型属于本体对外接口：只能新增，不能改名、删除或改签名，否则已发布的插件会失效。
 */
interface MobileExtension {
    fun register(registry: ExtensionRegistry)
}

/** 本体（界面插件）提供给扩展的跳转能力 */
interface ExtensionNavigator {
    /** 打开扩展自己登记的整页（[ExtensionPage.id]） */
    fun openPage(id: String)

    /** 关闭当前扩展页 */
    fun back()

    /** 进搜索页并立即搜索 */
    fun openSearch(keyword: String)

    /** 打开 TMDB 影片页（不带站源关联） */
    fun openTmdbDetail(tmdbId: Int, isMovie: Boolean)

    /** 打开某个站源里的影片详情 */
    fun openVod(sourceKey: String, vodId: String, name: String, pic: String)
}

/** 扩展的 Composable 里用它拿跳转能力 */
val LocalExtensionNavigator = staticCompositionLocalOf<ExtensionNavigator> {
    error("ExtensionNavigator is provided by the UI plugin")
}

/**
 * 设置页的一行。[group] 是设置页分组标题（内容源 / 播放 / 个性化 / 服务与存储 / 其他），
 * 写其它名字会单独成组。同组内按 [order] 排在本体自带的行后面。
 */
class SettingsEntry(
    val id: String,
    val group: String,
    val title: String,
    val icon: ImageVector,
    val iconColor: Color,
    val order: Int = 0,
    /** 右侧灰字，每次设置页重组时读取 */
    val value: () -> String? = { null },
    val onClick: (ExtensionNavigator) -> Unit,
)

/** 扩展自己的整页，用 [ExtensionNavigator.openPage] 打开 */
class ExtensionPage(
    val id: String,
    /** true 时由本体铺上壁纸背景 */
    val wallpaper: Boolean = true,
    val content: @Composable (onBack: () -> Unit) -> Unit,
)

/** 底部（横屏为侧边）导航的一项。本体自带：首页 0、频道 30、短剧 40、设置 100 */
class NavTab(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val activeIcon: ImageVector,
    val order: Int,
    val visible: () -> Boolean = { true },
    /** 打开软件时直接进这个 tab（要求同时可见） */
    val openAtStartup: () -> Boolean = { false },
    /** [bottomPadding] 是底栏需要让出的高度 */
    val content: @Composable (bottomPadding: Dp) -> Unit,
)

/** 弹出一层盖住整页的内容；回调参数是关闭它的方法 */
typealias OverlayHost = (content: @Composable (dismiss: () -> Unit) -> Unit) -> Unit

/** 站源影片详情页的上下文 */
class DetailTabContext(
    val title: String,
    val vodId: String,
    val year: String,
    val sourceKey: String?,
    val isMovieHint: Boolean?,
    val tmdbId: String?,
    /** 沉浸式深色背景 */
    val dark: Boolean,
    /** 换剧时变化，可用作状态 key */
    val showKey: String,
    val showOverlay: OverlayHost,
)

/** 站源影片详情页的页签，排在「简介/剧情」之后、「推荐/快搜」之前 */
class DetailTab(
    val id: String,
    val title: String,
    val order: Int,
    val content: @Composable (DetailTabContext) -> Unit,
)

/** TMDB 影片页玻璃面板的上下文 */
class TmdbPanelContext(
    val title: String,
    /** 有站源关联时的影片 id */
    val vodId: String?,
    val sourceKey: String?,
    val tmdbId: Int,
    val year: String,
    val isMovie: Boolean,
    val dismiss: () -> Unit,
    val showOverlay: OverlayHost,
)

/** TMDB 影片页「播放」旁的玻璃按钮，点开是一个浮动面板 */
class TmdbAction(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val order: Int,
    val panel: @Composable (TmdbPanelContext) -> Unit,
)

/** 播放进度，详情页播放时周期性回调 */
class PlaybackProgress(
    val tmdbId: String?,
    val title: String,
    val sourceKey: String,
    val sourceName: String,
    val vodId: String,
    val pic: String,
    val episodeName: String?,
    val episodeIndex: Int?,
    val position: Long,
    val duration: Long,
)

fun interface PlaybackListener {
    fun onProgress(progress: PlaybackProgress)
}

/** TMDB 影片没有关联站源时，优先在这个站源里搜索播放 */
class PlaySourcePreference(val sourceKey: String, val sourceName: String)

/** 扩展登记的全部内容；界面插件按需读取 */
class ExtensionRegistry {
    private val settings = ArrayList<SettingsEntry>()
    private val pages = ArrayList<ExtensionPage>()
    private val tabs = ArrayList<NavTab>()
    private val detail = ArrayList<DetailTab>()
    private val tmdb = ArrayList<TmdbAction>()
    private val playback = ArrayList<PlaybackListener>()
    private val playSources = ArrayList<() -> PlaySourcePreference?>()

    fun settingsEntry(entry: SettingsEntry) { settings += entry }
    fun page(page: ExtensionPage) { pages += page }
    fun navTab(tab: NavTab) { tabs += tab }
    fun detailTab(tab: DetailTab) { detail += tab }
    fun tmdbAction(action: TmdbAction) { tmdb += action }
    fun playbackListener(listener: PlaybackListener) { playback += listener }
    fun playSource(provider: () -> PlaySourcePreference?) { playSources += provider }

    val settingsEntries: List<SettingsEntry> get() = settings.sortedBy { it.order }
    val navTabs: List<NavTab> get() = tabs.sortedBy { it.order }
    val detailTabs: List<DetailTab> get() = detail.sortedBy { it.order }
    val tmdbActions: List<TmdbAction> get() = tmdb.sortedBy { it.order }
    val playbackListeners: List<PlaybackListener> get() = playback.toList()

    fun page(id: String): ExtensionPage? = pages.firstOrNull { it.id == id }

    fun preferredPlaySource(): PlaySourcePreference? =
        playSources.firstNotNullOfOrNull { runCatching { it() }.getOrNull() }

    internal fun addAll(other: ExtensionRegistry) {
        settings += other.settings
        pages += other.pages
        tabs += other.tabs
        detail += other.detail
        tmdb += other.tmdb
        playback += other.playback
        playSources += other.playSources
    }
}
