# 扩展接口与运行边界

**API 定义**在 [MobileExtension.kt](../sdk/api-source/MobileExtension.kt)。调试 APK 链接随 SDK 导出的 `sdk/libs/koreplay-api.jar`，插件源码和正式版共享 `MobileExtension`、`ExtensionRegistry`、`LocalExtensionNavigator` 及登记项类型。调试宿主启动时调用各插件的 `register`，底部导航和设置从登记结果读取，顺序由 `order` 决定。

| 登记项 | 宿主如何消费 | 在调试宿主中验证 |
| --- | --- | --- |
| `navTab(NavTab)` | 读取可见性、标题、图标、顺序及启动偏好，调用页面并传入底部预留高度 | 底栏和横屏侧栏；点选后执行插件的真实页面代码 |
| `settingsEntry(SettingsEntry)` | 按 `group` 和顺序呈现标题、图标、动态值，将导航器传给 `onClick` | 设置页点击、动态值与跨入口状态 |
| `page(ExtensionPage)` | 按页面 ID 执行 `content(onBack)` | 从 Tab、设置或另一个扩展页进入；返回原来的页面 |
| `detailTab(DetailTab)` | 将影片 ID、来源、标题、明暗状态和 `showOverlay` 传给插件 | 首页的影片详情，或 `openVod` 路由 |
| `tmdbAction(TmdbAction)` | 传入 TMDB ID、影片类型、覆盖层与关闭回调 | 首页的 TMDB 面板，或 `openTmdbDetail` 路由 |
| `playbackListener` | 业务播放器发送进度 | 开发者点击按钮发送带 15 秒位置的示例事件 |
| `playSource` | 读取插件首选播放站源 | 首页显示首个有效偏好 |

入口 ID 使用插件前缀，例如 `notes.tab`、`notes.settings`、`notes.page`。回调内可用 `LocalExtensionNavigator.current`，设置回调直接使用宿主传入的导航器。`openPage` 的 ID 需事先登记；`back()` 在扩展整页中返回。`openSearch`、`openTmdbDetail`、`openVod` 在调试 APK 中打开对应的参数调试页。Android 分享进入调试应用后显示收到的文本。

调试宿主使用示例影片和手动触发的进度事件。正式站源配置、账号、网盘解析、真实媒体解码及加密插件的安装加载，需要在对应正式版本体中验证。插件与宿主共享进程和 Android 权限；正式插件交付的是 DEX 载荷。新增权限、Manifest 组件、Android XML 资源或 `.so` 需要宿主及打包协议支持。

## 两个实际模块

- [计算器入口](../plugins/demo/src/main/kotlin/com/github/tvbox/osc/mobile/ext/demo/PluginEntry.kt) 登记 Tab、设置与页面。[CalculatorScreen.kt](../plugins/demo/src/main/kotlin/com/github/tvbox/osc/mobile/ext/demo/CalculatorScreen.kt) 演示共享状态，[ContentExamples.kt](../plugins/demo/src/main/kotlin/com/github/tvbox/osc/mobile/ext/demo/ContentExamples.kt) 演示详情与播放回调。
- [网页入口](../plugins/webpages/src/main/kotlin/com/github/tvbox/osc/mobile/ext/webpages/PluginEntry.kt) 是只有 Tab 的完整插件。站点由用户添加，Touch、全屏和返回行为可直接在调试宿主上测试。[模块说明](../plugins/webpages/README.md) 记录网页桥接和专属测试入口。
