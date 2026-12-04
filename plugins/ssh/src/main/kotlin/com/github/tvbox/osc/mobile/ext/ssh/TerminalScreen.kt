package com.github.tvbox.osc.mobile.ext.ssh

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun TerminalScreen(
    profile: HostProfile, online: Boolean, terminal: TerminalSession?, expanded: Boolean,
    onExpand: () -> Unit, onRestart: () -> Unit, onBack: () -> Unit,
) {
    val colors = sshPalette()
    val phase = terminal?.phase ?: TerminalPhase.IDLE
    val interactive = online && phase == TerminalPhase.ACTIVE
    val controls = remember(terminal, terminal?.generation) { TerminalConsoleControls() }
    var keyboardRequest by remember(controls) { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    fun sendKey(value: Byte) {
        controls.disarm()
        terminal?.sendRaw(byteArrayOf(value))
    }
    val status = when {
        !online -> "主机离线"
        phase == TerminalPhase.ACTIVE -> "已连接"
        phase == TerminalPhase.CONNECTING -> "正在打开终端…"
        phase == TerminalPhase.EXITED -> terminal?.exitCode?.let { "Shell 已退出 · $it" } ?: "Shell 已退出"
        phase == TerminalPhase.FAILED -> "终端连接失败"
        phase == TerminalPhase.CLOSED -> "终端已关闭"
        else -> "准备连接…"
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SshIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack)
            Column(Modifier.weight(1f)) {
                Text(profile.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    SshStatusDot(when { interactive -> colors.good; phase == TerminalPhase.FAILED -> colors.bad; else -> colors.tertiary }, size = 6.dp)
                    Text(status, style = MaterialTheme.typography.labelSmall, color = colors.secondary)
                }
            }
            if (online && (phase == TerminalPhase.EXITED || phase == TerminalPhase.FAILED)) {
                TextButton(onClick = onRestart) { Text("重新打开") }
            } else {
                TextButton(enabled = interactive, onClick = { keyboardRequest++ }) { Text("键盘") }
            }
            Box {
                SshIconButton(Icons.Rounded.MoreVert, "终端选项", { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (expanded) "恢复导航" else "展开终端") }, onClick = { menu = false; onExpand() })
                    DropdownMenuItem(text = { Text("复制终端文本") }, onClick = { menu = false; controls.copyScreen() })
                    DropdownMenuItem(text = { Text("清除滚动历史") }, onClick = { menu = false; controls.clearScrollback() })
                }
            }
        }
        terminal?.error?.let {
            Text(it, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), color = colors.bad,
                style = MaterialTheme.typography.bodySmall)
        }
        if (phase == TerminalPhase.CONNECTING) LinearProgressIndicator(Modifier.fillMaxWidth()) else SshHairline()
        if (terminal != null) key(terminal, terminal.generation) {
            TerminalConsole(terminal, Modifier.fillMaxWidth().weight(1f), keyboardRequest, controls)
        } else Spacer(Modifier.weight(1f))
        SshHairline()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            KeyCap("Esc", interactive) { sendKey(27) }
            KeyCap("Tab", interactive) { sendKey(9) }
            KeyCap("Ctrl", interactive, selected = controls.ctrlArmed) { controls.armCtrl(); keyboardRequest++ }
            KeyCap("Ctrl+C", interactive) { sendKey(3) }
            KeyCap("Ctrl+D", interactive) { sendKey(4) }
            KeyCap("↑", interactive, "方向上") { controls.arrow('A') }
            KeyCap("↓", interactive, "方向下") { controls.arrow('B') }
            KeyCap("←", interactive, "方向左") { controls.arrow('D') }
            KeyCap("→", interactive, "方向右") { controls.arrow('C') }
            KeyCap("Enter", interactive) { sendKey(13) }
        }
    }
}

@Composable
private fun KeyCap(label: String, enabled: Boolean, description: String = label, selected: Boolean? = null, onClick: () -> Unit) {
    val palette = sshPalette()
    Box(Modifier.height(42.dp).widthIn(min = 42.dp).clip(RoundedCornerShape(8.dp))
        .background(if (selected == true) palette.accentSoft else palette.fill)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = description; if (selected != null) stateDescription = if (selected) "已锁定下一键" else "未锁定" }
        .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
            color = when { !enabled -> palette.tertiary; selected == true -> palette.accent; else -> palette.label })
    }
}
