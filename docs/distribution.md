# 生成和提交插件审核包

Koreplay 正式版只接受官方签发的插件。希望分享给大家的插件通过 PR 提交源码。个人自用的插件通过私聊提交 `.unsigned.zip`。

## 生成审核包

1. 在 `plugins/<id>/plugin.json` 中核对 `pluginId`、本次发布的 `pluginVersion`、依赖和能力声明。
2. 在 `dev-host` 中验证页面、入口和返回行为，运行插件自己的测试。
3. 在仓库根目录运行下面的命令。把 `demo` 替换为自己的插件 ID。

```powershell
.\gradlew.bat :plugins:demo:preparePlugin
```

产物保存在 `plugins/demo/build/distribution/demo-<版本>.unsigned.zip`。任务会校验共享 SDK、编译当前模块，并检查 DEX 实际引用的接口。ZIP 包含 `plugin-request.json`、`classes*.dex` 和构建时使用的公开接口快照 `sdk-contracts.json`。

底部导航和设置入口都由 `PluginEntry.register()` 登记。打包时只选择插件模块，入口随代码编译进 DEX。

## 提交与发布

- 要**公开分享**，请向本仓库提交 PR，附上插件源码、用途和验证步骤。审核通过后，维护者签发并公开发布插件。
- 如果是**个人自用**，将上一步生成的原始 `.unsigned.zip` 私聊发给项目维护者。审核通过后，维护者通过私聊返还签好的插件，你可以在正式版的插件管理页安装。自用插件不会收录到公开仓库。

## 开发时如何在设备上验证

用 Android Studio 的 **Debug** 运行 `dev-host`，或执行 `:dev-host:installDebug`。调试宿主把插件源码直接编译进独立的调试应用，支持真机和模拟器断点。调试签名仅用于安装这个调试应用。正式环境的安装和真实播放等行为在官方签发后验证。
