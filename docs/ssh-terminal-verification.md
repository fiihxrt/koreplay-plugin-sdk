# 终端输入验证记录

验证日期：2026-12-04。使用 MuMu、SDK 调试宿主和设备内 WebView 110.0.5481.154.1，验证当前 0.3.0 代码。本轮补充回归用例与横竖屏参数，验证之前的终端加载和输入改动。

## 已通过

| 范围 | 结果 |
| --- | --- |
| 插件 JVM 单元测试 | 29 项通过 |
| 终端集成测试 | 竖屏 5 项、横屏 5 项通过 |
| 正常设置入口导航 | 竖屏 1 项、横屏 1 项通过 |
| 调试宿主、设备测试 APK 与送审 ZIP 构建 | 通过 |

终端集成测试使用本机随机端口、临时密码和主机密钥，经过 adb reverse 连接隔离的 Paramiko 测试端点。服务端通过 SFTP 暴露该连接收到的原始字节，校验输入顺序和重复发送。端点模拟回显、中断、EOF 和窗口尺寸事件，不运行操作系统 Shell。

覆盖的行为包括：

- 本地终端页面能加载出 xterm 输入区域；点击正文及「键盘」按钮能取得 Android 输入焦点。
- 未按回车时 ASCII 输入已到达服务器；拼音组合过程不提前发送，提交中文只发送一次；远端 UTF-8 回显能推进 xterm 光标并返回正确位置。
- 两种 Android 退格接口各发送一次 DEL；输入法回车及工具栏回车各发送一次 CR；多行提交将 LF、CRLF 规范为 CR。
- Ctrl 只作用于下一字符；使用工具栏 Tab 后解除待组合 Ctrl；Esc、方向键、Ctrl+C、Ctrl+D 按预期顺序发送。
- PTY 先于 Shell 协商，窗口尺寸变化能送达，之后的输入不会等待窗口变更确认。
- Shell 退出后，原 SFTP 通道仍可读取文件；仅显式「重新打开」创建新 Shell，并能再次输入。
- 服务端拒绝 PTY 或协商途中断开 TCP 时，终端结束等待并显示失败。
- 从设置进入主机、展开及恢复导航、退出后切换文件和终端、重新打开，在横竖屏均通过。

新增的键盘按钮用例会在 Compose 点击后等待 UI 空闲，再校验 WebView 焦点，避免测试时钟尚未应用状态变化造成误判。

## 模拟器限制与真机验证

当前模拟器的输入法未显示可点按的字母键。临时开启连接实体键盘时显示软键盘后，系统报告输入法已显示，截图仍未出现键盘；使用原生 EditText 对照也有相同现象。因此，通过的是 Android InputConnection 输入链路，不能记为真实软键盘触屏点按通过。

严格要求点按字母键时，现有 ptyRequireSoftKey=true 会明确失败，不会用 InputConnection 回退冒充通过。临时强制显示键盘并延长停留的诊断运行曾出现一次首字符等待超时；该运行不计入通过结果，普通横竖屏完整测试均通过。

2026-12-04，使用者反馈已完成真机验证。终端输入的真机验证据此记录为完成；未提供具体机型、输入法及逐项结果，不扩展为多设备兼容性结论。上述模拟器限制保留为自动化验证的历史记录。

本轮已恢复模拟器原有的软键盘显示设置，清理本轮建立的端口映射。没有对真实服务器执行写操作。

## 复现与证据

先构建：

~~~powershell
./gradlew.bat :plugins:ssh:test :plugins:ssh:preparePlugin :dev-host:assembleDebug :dev-host:assembleDebugAndroidTest --offline --console=plain
~~~

安装调试宿主和设备测试 APK 后，运行 dev-host/src/androidTest/fixtures/ssh_pty.py。它会输出本次专用的端口映射和 instrumentation 参数。使用这些临时参数分别执行 SshTerminalIntegrationTest 和 SshTerminalNavigationTest，并分别传入 -e ptyOrientation portrait 与 -e ptyOrientation landscape。完成后删除对应 adb reverse 映射。

本轮日志保存在 plugins/ssh/build/reports/terminal-verification/2026-12-04/。包含构建结果、横竖屏各五项终端测试、横竖屏设置入口测试及原生输入框对照截图。

## 正式打包

0.3.0 已于 2026-12-04 按固定正式本体 1.0.9（版本码 10009）签发 arm64-v8a 与 armeabi-v7a 两个包，位于相邻私有签发工程的 dist/ssh/0.3.0/host-1.0.9/。两份均通过官方验包脚本的签名、密文完整性与 835 个导入符号检查；签名与受信任宿主证书匹配，清单中各 DEX 的摘要与本轮送审包一致。目录内另附 SHA256SUMS.txt。使用者已于同日反馈完成真机验证。
