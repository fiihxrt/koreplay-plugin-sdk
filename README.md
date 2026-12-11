# Koreplay 插件开发工程

在 Android Studio 打开仓库根目录，选择 **dev-host**，按 Run 或 Debug。计算器和网页会出现在同一个调试应用里。日常开发只需要这个仓库、JDK 21 和 Android SDK Platform 37。调试包使用自己的应用 ID、数据和调试签名，可以与正式版并存。

## 让大家使用，还是只给自己用？

- 想**分享给大家**，请向本仓库提交 Pull Request（PR），附上插件源码，并说明它能做什么、怎么验证。审核通过后，由维护者签发并公开发布，供大家安装。
- 如果**只给自己用**，把生成的 `.unsigned.zip` 待签名压缩包私聊发给项目维护者。审核通过后，维护者会私下把签好的插件发回给你。自用插件不会收录到公开仓库，也不用提 PR。

两种方式都需要官方签名才能在 Koreplay 正式版安装。开发阶段可以直接用 `dev-host` 在手机或模拟器上调试。[如何生成待签名 ZIP](docs/distribution.md)

## 第一次运行

1. 在 Android Studio 的 SDK Manager 安装 Android SDK Platform 37，在 Gradle 设置中选择 JDK 21。
2. 打开包含 `settings.gradle` 的目录，等待 Gradle Sync 完成。首次同步会下载 Android、Kotlin 和 Compose 的依赖。
3. 选中 Android 应用模块 `dev-host` 以及 API 26 或更高版本的模拟器或手机，点击 **Debug**。
4. 进入底部「计算器」，在 `CalculatorEngine.evaluate` 内设断点，点「计算」。默认表达式的结果为 `20`。继续执行后，进入「设置 → 其他 → 计算器 Demo」，可以看到上次结果并打开相同的计算器页面。

命令行也可以运行。以下示例在仓库根目录执行，macOS 和 Linux 将 `gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat :dev-host:installDebug
adb shell am start -n com.koreplay.pluginstudio/com.koreplay.devhost.MainActivity
```

在根目录运行 `gradlew.bat :build` 可以同时构建调试 APK、运行插件单元测试、校验 DEX 接口并生成各插件的待审核包。设备测试单独运行。

## 写自己的插件

```powershell
.\gradlew.bat newPlugin -Pid=notes -Ptitle=笔记 -Pentry=both
```

重新 Sync，然后编辑 `plugins/notes/src/main/kotlin/com/github/tvbox/osc/mobile/ext/notes/PluginScreen.kt`。生成的 `PluginEntry.kt` 已经接好入口。`entry` 可以选 `tab`、`settings` 或 `both`。这个选项只影响生成的起始代码，后续直接修改 `PluginEntry.register()`。每个插件自动加入调试宿主，使用仓库中同一份 SDK 和构建工具。

## 目录

| 位置 | 放什么 |
| --- | --- |
| `plugins/<id>/` | 一个插件。`plugin.json` 声明身份，`src/main` 放实现，`src/test` 放测试 |
| `plugins/demo/` | 计算器示例。Tab 和设置页共用草稿与上次结果，另有详情页签和播放回调示例 |
| `plugins/webpages/` | 网页插件。Kotlin 注册入口，Java 管理 WebView，JS 实现网页桥接 |
| [`plugins/ssh/`](plugins/ssh/README.md) | 设置页的 SSH 管理工具。支持多主机会话、交互终端、资源概览、Docker 容器管理、远程代码编辑和 SFTP 上传下载 |
| [`plugins/catzip/`](plugins/catzip/README.md) | 设置页的猫源 ZIP 导入工具。校验 index.js/index.config.js 与 md5 后解压为本地 Node 猫源目录，记住 zip 路径可一键重新导入新版 |
| `dev-host/` | 可安装的 Android 调试宿主、真实 Compose 导航和设备测试 |
| `sdk/` | 共享的宿主 API、编译依赖、发行接口快照和 DEX 编译器 |
| `gradle/plugin/` | 共享的编译、DEX 接口校验、审核包生成和脚手架任务 |
| `tools/templates/` | 新建插件时使用的页面与入口模板 |

## 开发文档

- [开发与调试](docs/development.md) 涵盖模块结构、断点、设备测试与典型操作。
- [扩展接口与运行边界](docs/extension-api.md) 说明入口、回调、状态和调试数据。
- [生成和提交审核包](docs/distribution.md) 说明提交材料、官方签发和设备验证。
