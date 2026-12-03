# 网页

入口位于 `src/main/kotlin`，Android 浏览器实现位于 `src/main/java`，网页桥接位于 `src/main/js/bridge.js`。运行根工程的 `dev-host`，从底部「网页」进入。首次使用时添加自己的链接。

- 顶部站点名打开切换面板。站点菜单支持设为默认、编辑和移除。
- 普通模式由顶栏提供刷新和全屏。全屏工具球支持返回、刷新、切站和退出。
- `fm.pan.play` 将原始分享链接交给宿主当前配置的推送源，`fm.vodInline` 处理选集和解析器返回的媒体地址及请求头。

在仓库根目录运行 `node --test plugins/webpages/src/test/js/bridge.test.cjs` 验证桥接，运行 `gradlew.bat :plugins:webpages:preparePlugin` 生成审核包。模块的 `build.gradle` 会把同一份桥接脚本嵌入调试 APK 使用的类和送审 DEX。发行流程见[审核包提交指南](../../docs/distribution.md)。
