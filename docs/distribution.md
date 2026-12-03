# 生成和提交插件审核包

第三方开发者交付 `.unsigned.zip` 和对应源码。正式版只接受官方签发的插件。送审 ZIP、自签包以及调试宿主的 APK 都无法作为插件安装到正式版。官方在独立环境里完成审核、正式签名和发布。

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

将原始 ZIP 和对应版本的源码交给官方审核。源码可以用仓库链接和精确的提交号标识，并注明如何验证本次改动。官方核对插件身份、依赖、接口和目标正式版的兼容性，通过审核后签发适配的正式插件包。用户在正式应用的插件管理页安装官方发布的版本。

## 开发时如何在设备上验证

用 Android Studio 的 **Debug** 运行 `dev-host`，或执行 `:dev-host:installDebug`。调试宿主把插件源码直接编译进独立的调试应用，支持真机和模拟器断点。调试签名仅用于安装这个调试应用。正式环境的安装和真实播放等行为在官方签发后验证。
