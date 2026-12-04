@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.koreplay.devhost

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.HostPasswords
import com.github.tvbox.osc.mobile.ext.ssh.HostProfile
import com.github.tvbox.osc.mobile.ext.ssh.HostStore
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Uses the loopback-only ssh_pty.py fixture. The normal Settings entry owns the actual host tab. */
class SshTerminalNavigationTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun shellExitIsPreservedAcrossSectionsAndOnlyExplicitReopenCreatesAnotherShell() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("ptyPort"))
        val port = requireNotNull(args.getString("ptyPort")).toInt()
        val secret = requireNotNull(args.getString("ptyPassword")).toByteArray()
        val pin = requireNotNull(args.getString("ptyPin"))
        val id = UUID.randomUUID().toString()
        val host = HostProfile(id, "PTY-$id", "127.0.0.1", port, "pty", favorite = true)
        val store = HostStore(runner.targetContext)
        val vault = HostPasswords(runner.targetContext)
        val prefs = runner.targetContext.getSharedPreferences("ssh.hosts", Context.MODE_PRIVATE)
        val pinKey = "fingerprint/$port/127.0.0.1"
        val preexisting = prefs.contains(pinKey)
        try {
            assertTrue(store.trustFirst(host.host, host.port, pin))
            store.save(host)
            vault.set(host, secret)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val orientation = args.getString("ptyOrientation")
                if (orientation != null) {
                    activity.onActivity { it.requestedOrientation = if (orientation == "portrait") ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                    ui.waitUntil("requested app orientation $orientation", 12_000L) {
                        var matched = false
                        activity.onActivity {
                            val area = Rect(); it.window.decorView.getWindowVisibleDisplayFrame(area)
                            matched = area.width() > 0 && area.height() > 0 && (area.height() > area.width()) == (orientation == "portrait")
                        }
                        matched
                    }
                }
                clickText("设置")
                clickText("SSH 管理")
                val hostRow = hasText(host.name) and hasClickAction()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hostRow)
                click(hostRow)
                clickText("终端")
                await(hasText("已连接"))
                click(hasContentDescription("终端选项"))
                clickText("展开终端")
                ui.onAllNodes(hasText("文件") and hasClickAction()).assertCountEquals(0)
                click(hasContentDescription("返回"))
                val eof = hasContentDescription("Ctrl+D") and isEnabled()
                await(eof); ui.onNode(eof).performScrollTo().performClick()
                await(hasText("Shell 已退出", substring = true))
                clickText("文件")
                await(hasText("events"))
                clickText("终端")
                await(hasText("Shell 已退出", substring = true))
                clickText("重新打开")
                await(hasText("已连接"))
            }
        } finally {
            java.util.Arrays.fill(secret, 0.toByte())
            vault.remove(host)
            store.remove(id)
            if (!preexisting && prefs.getString(pinKey, null) == pin) assertTrue(prefs.edit().remove(pinKey).commit())
        }
    }

    private fun await(matcher: SemanticsMatcher) {
        ui.waitUntil(matcher.description, 12_000L) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(matcher: SemanticsMatcher) { await(matcher); ui.onNode(matcher).performClick() }
    private fun clickText(label: String) = click(hasText(label) and hasClickAction())
}
