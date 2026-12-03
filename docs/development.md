# 开发与调试

## 一个插件的最小结构

```text
plugins/notes/
  plugin.json
  src/main/kotlin/com/github/tvbox/osc/mobile/ext/notes/
    PluginEntry.kt
    PluginScreen.kt
```

`newPlugin` 创建上面这些文件。模块目录、`pluginId` 和入口包名的最后一段使用同一个 ID。例如 `notes` 对应 `com.github.tvbox.osc.mobile.ext.notes.PluginEntry`。入口使用无参构造，实现 `MobileExtension`。Gradle 按 `plugins/*/plugin.json` 发现模块，编译调试 APK 时生成带类型检查的入口列表。插件增删后重新 Sync；只改页面时直接 Run 或 Debug。

默认入口为 `tab`。选择 `settings` 会生成设置行和可返回的独立页；选择 `both` 会让两处共用 `PluginScreen`。可以在生成的 `register()` 里增减登记项。`register()` 只登记 UI 和回调，网络、文件等工作跟随页面生命周期执行。

## 调试工作流

| 操作 | 预期行为 |
| --- | --- |
| Android Studio 选择 `dev-host` 点击 Debug | 安装 `com.koreplay.pluginstudio`，可以在 `plugins/` 内的 Kotlin 和 Java 源码设断点。注册入口的断点在冷启动时命中 |
| 首页 → 计算器 → 计算 | 在 `CalculatorEngine.evaluate` 中检查表达式；继续执行可看到结果 |
| 设置 → 其他 → 计算器 Demo | 设置行显示最近一次计算结果，点开独立页可继续编辑同一份草稿。系统返回或页面返回均回到设置 |
| 首页 → 影片详情 → Demo | 调试应用把示例影片传给插件登记的详情页签；可以打开插件提供的覆盖层并返回 |
| 首页 → 影片详情 → 发送 15 秒示例进度 | 已注册的监听器收到同一个进度对象；切到计算器能看到回调结果 |
| 网页 → 添加网页 | 在独立调试数据中保存链接，调试实际 WebView 和页面切换。导航到播放、推送时可在示例详情或接收页核对参数 |

使用横屏时导航切到侧边栏。Tab 接收宿主为导航预留的底部高度。独立整页由宿主导航栈管理，插件可以继续登记多个整页。页面之间需要联动时，将业务状态放在插件自己的状态对象或持久层，弹窗和输入焦点等状态留在页面。计算器的内存草稿和结果在应用进程退出后清空；网页收藏存储在调试应用自己的数据中。

## 测试与交付前检查

```powershell
.\gradlew.bat :plugins:demo:test
node --test plugins/webpages/src/test/js/bridge.test.cjs
.\gradlew.bat :dev-host:connectedDebugAndroidTest
.\gradlew.bat :plugins:demo:preparePlugin
```

设备测试覆盖导航与设置页的共享结果，以及详情页、覆盖层、播放监听器的联动。测试报告在 `dev-host/build/reports/androidTests/connected/`。只构建可安装调试包可运行 `:dev-host:assembleDebug`，输出在 `dev-host/build/outputs/apk/debug/`。

宿主已经打包 Compose、Activity 和公开扩展 API。像网页插件这样依赖其他宿主已有运行库时，用该插件自己的 `build.gradle` 为调试 APK 声明 `runtimeOnly`。公开 SDK 的库统一作为插件的 `compileOnly` 依赖。新库最终必须能在目标正式宿主上解析；`preparePlugin` 会实际检查 DEX 引用。

## 常见问题

- Android Studio 找不到可运行模块时，确认打开的是包含根 `settings.gradle` 的目录，并完成 Gradle Sync。
- 命令行找不到 SDK 时，设置 `ANDROID_HOME` 或填写本机 `local.properties` 的 `sdk.dir`。用 `gradlew.bat --version` 检查 JDK；项目 Gradle Daemon 使用 21。
- 新模块没有出现时，检查 `plugin.json` 的 ID 与目录一致，并确认入口位于 `src/main/kotlin` 或 `src/main/java`。`gradlew.bat projects` 会列出识别出的模块。
- 调试成功但 DEX 校验报告缺少符号时，根据错误中的类名和方法签名调整调用，或由维护者刷新 SDK。可运行的 Debug APK 和目标正式版的导出符号需要分别验证。
