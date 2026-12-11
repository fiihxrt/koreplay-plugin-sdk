# 猫源 ZIP 导入 · 1.0.0

从「设置 → 其他 → 猫源 ZIP 导入」进入。Koreplay 本体目前不支持直接导入本地猫源 ZIP（解压后选目录、在线 URL 可以），这个插件补这一层：选择本地 `.zip` 猫源包，校验通过后解压为本地 Node 猫源目录，并记住 zip 路径，之后覆盖同一 zip 文件即可一键重新导入新版。

## 导入与校验

点「选择 ZIP 导入」用系统文件选择器选 `.zip` 文件。导入前按猫源包的通行规则校验，任一不通过都会拒绝导入并在页面日志里说明原因：

- 包内必须有唯一的 `index.js` 和 `index.config.js`，且两者同目录；
- 包内有 `index.js.md5` / `index.config.js.md5` 时，校验文件 md5 与 sidecar 一致，不一致拒绝导入；
- 拒绝 zip 路径越界（`../` 等）和重复条目。

校验通过后先解压到临时目录，成功后整体替换目标目录；导入失败不会破坏已有的猫源。目标目录固定为应用外部文件目录下的 `cat-source`（正式版为 `Android/data/com.koreplay.mobile/files/cat-source`），页面上会显示实际路径。导入过程逐步显示在页面日志里，同时输出到 logcat（tag `CatZip`）。

## 首次使用与一键重新导入

插件记住所选 zip 的 Uri 并持久化读权限。首次导入后，需要在 Koreplay 接口配置里把本地接口目录手动选为页面显示的猫源目录一次；之后更新猫包只需覆盖同一路径的 zip 文件，回到本页点「一键重新导入新版」覆盖解压，再刷新接口即可，不用重新选目录。zip 路径失效（文件被移动或权限被收回）时导入会报错，重新选择一次即可。

## 限制

- SDK 没有站源/接口注册 API，插件不能直接把猫源注册成接口，只能解压到固定目录、复用现有本地目录接口机制，首次需手动选一次目录。
- 只处理本地 zip 文件，不下载在线包、不修改包内内容。

## 构建与验证

```powershell
.\gradlew.bat :plugins:catzip:test :plugins:catzip:preparePlugin
```

送审 ZIP 位于 `plugins/catzip/build/distribution/catzip-1.0.0.unsigned.zip`。用 `dev-host` 运行「设置 → 其他 → 猫源 ZIP 导入」验证文件选择、导入日志和一键重新导入。单元测试在 `src/test`，覆盖合法包带 md5 导入、md5 不一致拒绝、缺失/重复/路径越界拒绝。
