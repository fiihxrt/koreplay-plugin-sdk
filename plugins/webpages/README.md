# 网页

入口和浏览界面位于 `src/main/kotlin`，网络传输位于 `src/main/java`，网页桥接位于 `src/main/js/bridge.js`。运行根工程的 `dev-host`，从底部「网页」进入。首次使用时添加自己的链接。

- 切到其他标签或打开播放页后再返回，当前网页、滚动位置、输入内容和浏览历史都会保留。点顶栏刷新会重新请求当前页面，关闭宿主窗口会释放浏览会话。
- 顶部站点名打开切换面板。站点菜单支持设为默认、编辑和移除。
- 普通模式下，网页内容可以滚到宿主悬浮底栏下方，底栏仍可直接点按。网页自己的底部按钮可用 `bottom: var(--fm-safe-bottom, 0px)` 避让，也可从 `fm.ui.getViewport()` 读取 `safeBottom`。全屏时该值为零，网页工具球提供返回、刷新、切站和退出。
- `fm.pan.play` 将原始分享链接交给宿主当前配置的推送源，`fm.vodInline` 处理选集和解析器返回的媒体地址及请求头。

在仓库根目录运行 `node --test plugins/webpages/src/test/js/bridge.test.cjs` 验证桥接，运行 `gradlew.bat :plugins:webpages:preparePlugin` 生成审核包。模块的 `build.gradle` 会把同一份桥接脚本嵌入调试 APK 使用的类和送审 DEX。发行流程见[审核包提交指南](../../docs/distribution.md)。
