@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.koreplay.devhost

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.HostProfile
import com.github.tvbox.osc.mobile.ext.ssh.TerminalPhase
import com.github.tvbox.osc.mobile.ext.ssh.TerminalScreen
import com.github.tvbox.osc.mobile.ext.ssh.TerminalSession
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.HostKeyRepository
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.JSch
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Start src/androidTest/fixtures/ssh_pty.py on the host. Use its printed runner arguments and adb
 * reverse on the scheduled device. Host address and test usernames are intentionally fixed here.
 * The fixture supplies a fresh host key, password, port and per-transport /events SFTP file.
 * The shell models canonical echo, interrupt, VEOF and exit. SSH/SFTP, the client's xterm parser,
 * Android editor connection and TCP teardown all run through their respective implementations.
 */
class SshTerminalIntegrationTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val deadline = 12_000L

    @Test fun negotiatedPtyStreamsBeforeEnterAndRemoteEofLeavesOriginalSftpUsable() = connected("pty") { session, sftp, terminal ->
        val display = ByteArrayOutputStream()
        fun text() = synchronized(display) { display.toString("UTF-8") }
        val connection = events(sftp).single()
        val pending = "partial-${UUID.randomUUID()}"
        main {
            terminal.attachDisplay { bytes, reset -> synchronized(display) {
                if (reset) display.reset()
                display.write(bytes)
            } }
            terminal.resize(97, 41, 971, 617)
            terminal.start(session)
        }
        await("shell banner on display") { "READY\r\n" in text() }
        awaitPhase(terminal, TerminalPhase.ACTIVE)
        val opened = events(sftp)
        assertEquals("pty xterm-256color 97 41 971 617", opened.single { it.startsWith("pty ") })
        assertTrue("PTY must precede shell", opened.indexOfFirst { it.startsWith("pty ") } < opened.indexOfFirst { it.startsWith("shell ") })
        main { terminal.resize(119, 37, 1190, 740) }
        await("window-change on the server") { "resize 119 37 1190 740" in events(sftp) }

        main { terminal.sendRaw(pending.toByteArray()) }
        await("remote echo before Enter", 3_000) { pending in text() }
        assertEquals("server received just the partial line", pending.toByteArray().hex(), received(events(sftp)))
        main { terminal.sendRaw(byteArrayOf(3)) }
        await("remote interrupt prompt") { "^C\r\nPROMPT\r\n" in text() }
        val next = "next-雪"
        main { terminal.sendRaw(next.toByteArray() + byteArrayOf(4)) }
        await("VEOF delivers pending bytes without closing") { "READ=$next\r\n" in text() }
        assertEquals(TerminalPhase.ACTIVE, main { terminal.phase })
        main { terminal.sendRaw(byteArrayOf(4)) }
        await("remote EOF marker") { "EOF\r\n" in text() }
        awaitPhase(terminal, TerminalPhase.EXITED)
        assertEquals(0, main { terminal.exitCode })

        val exited = events(sftp)
        assertEquals(connection, exited.first())
        assertTrue("original SFTP channel must still answer", "eof" in exited)
        assertEquals(listOf("interrupt ${pending.toByteArray().hex()}", "line ${next.toByteArray().hex()}", "eof"),
            exited.filter { it.startsWith("interrupt ") || it.startsWith("line ") || it == "eof" })
        assertEquals((pending.toByteArray() + byteArrayOf(3) + next.toByteArray() + byteArrayOf(4, 4)).hex(), received(exited))
        assertEquals(1, exited.count { it.startsWith("shell ") })

        main { terminal.start(session) } // explicit user-initiated reopen, same owner and transport
        awaitPhase(terminal, TerminalPhase.ACTIVE)
        val again = "reopened-${UUID.randomUUID()}"
        main { terminal.sendRaw((again + "\r").toByteArray()) }
        await("new shell responds to a fresh command") { "READ=$again\r\n" in text() }
        val reopened = events(sftp)
        assertEquals(connection, reopened.first())
        assertEquals(2, reopened.filter { it.startsWith("shell ") }.distinct().size)
        assertTrue("fresh command acknowledged on remote side", "line ${again.toByteArray().hex()}" in reopened)
    }

    @Test fun rejectedPtyEndsWaitAndRetainsSftp() = connected("reject") { session, sftp, terminal ->
        main { terminal.start(session) }
        awaitPhase(terminal, TerminalPhase.FAILED)
        val journal = events(sftp)
        assertTrue("fixture must actually reject the PTY", "pty-refused" in journal)
        assertFalse("shell requested after PTY was refused", journal.any { it.startsWith("shell-request ") })
    }

    @Test fun tcpLossDuringShellNegotiationEndsWait() = connected("drop") { session, sftp, terminal ->
        assertTrue(events(sftp).single().startsWith("connection "))
        main { terminal.start(session) }
        await("fixture dropped TCP before shell acknowledgement") { !session.isConnected }
        awaitPhase(terminal, TerminalPhase.FAILED)
    }

    @Test fun androidEditorDeliversInputToXtermAndRendersRemoteEcho() = connected("surface") { session, sftp, terminal ->
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            orient(scenario)
            val profile = HostProfile("pty-it", "PTY fixture", "127.0.0.1", session.port, "surface")
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                it.setContentView(ComposeView(it).apply { setContent {
                    MaterialTheme {
                        TerminalScreen(profile, true, terminal, expanded = true, onExpand = {},
                            onRestart = { terminal.start(session) }, onBack = {})
                    }
                } })
                terminal.start(session)
            }
            awaitPhase(terminal, TerminalPhase.ACTIVE)
            compose.waitForIdle()
            val web = readySurface(activity)
            tapSurface(web)
            val imm = requireNotNull(activity.getSystemService(InputMethodManager::class.java))
            await("tapped xterm owns the Android editor", detail = { page(web, "document.activeElement?.className") }) {
                main { imm.isAcceptingText && activity.currentFocus === web } &&
                    page(web, "document.activeElement === document.querySelector('.xterm-helper-textarea')") == "true"
            }
            val softKey = tapSoftA()
            if (!softKey) {
                assertFalse("IME must expose an A key when ptyRequireSoftKey=true", args.getString("ptyRequireSoftKey") == "true")
                commit(activity, "a")
            }
            instrumentation.sendStatus(2, Bundle().apply { putString("ptyInput", if (softKey) "system IME key tap" else "Android InputConnection.commitText") })
            await("first IME character at server without Enter", 3_000) { received(events(sftp)) in setOf("61", "41") }
            val first = received(events(sftp))
            val (input, inputHandler) = editor(activity)
            fun edit(action: () -> Boolean) {
                val event = FutureTask(Callable(action))
                assertTrue(inputHandler.post(event))
                assertTrue("Android editor rejected composition", event.get(3, TimeUnit.SECONDS))
            }
            edit { input.setComposingText("x", 1) }
            edit { input.setComposingText("xue", 1) }
            assertEquals("uncommitted pinyin reached remote PTY", first, received(events(sftp)))
            edit { input.commitText("雪", 1) }
            await("single committed Chinese character") { received(events(sftp)) == first + "雪".toByteArray().hex() }
            edit { input.commitText("!", 1) }
            await("remote UTF-8 echo advanced xterm cursor to row 4, column 6") {
                "cursor ${"\u001b[4;6R".toByteArray().hex()}" in events(sftp)
            }
            val echoed = first + "雪!".toByteArray().hex()
            assertEquals(echoed, received(events(sftp)))
            compose.onNodeWithContentDescription("Ctrl+C").performScrollTo().performClick()
            await("toolbar Ctrl+C discarded the IME line") { "interrupt $echoed" in events(sftp) }
            compose.onNodeWithContentDescription("Ctrl+D").performScrollTo().performClick()
            awaitPhase(terminal, TerminalPhase.EXITED)
            assertEquals(1, events(sftp).count { it.startsWith("shell ") })
            compose.onNodeWithText("重新打开").performClick()
            awaitPhase(terminal, TerminalPhase.ACTIVE)
            assertEquals(2, events(sftp).filter { it.startsWith("shell ") }.distinct().size)
            compose.waitForIdle()
            val reopened = "again-${UUID.randomUUID()}"
            val second = readySurface(activity)
            assertNotSame(web, second)
            tapSurface(second)
            await("new generation owns editor focus") { main { activity.currentFocus is WebView && activity.currentFocus !== web && imm.isAcceptingText } }
            commit(activity, reopened)
            await("fresh IME text on reopened shell") { received(events(sftp)).endsWith(reopened.toByteArray().hex()) }
        }
    }

    @Test fun androidEditorAndToolbarSendControlsExactlyOnce() = connected("pty") { session, sftp, terminal ->
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            orient(scenario)
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                it.setContentView(ComposeView(it).apply { setContent {
                    MaterialTheme {
                        TerminalScreen(HostProfile("control-it", "PTY controls", "127.0.0.1", session.port, "pty"),
                            true, terminal, expanded = true, onExpand = {},
                            onRestart = { terminal.start(session) }, onBack = {})
                    }
                } })
                terminal.start(session)
            }
            awaitPhase(terminal, TerminalPhase.ACTIVE)
            val web = readySurface(activity)
            compose.onNodeWithText("键盘").performClick()
            compose.waitForIdle()
            val imm = requireNotNull(activity.getSystemService(InputMethodManager::class.java))
            await("keyboard button focuses xterm") {
                main { activity.currentFocus === web && imm.isAcceptingText } &&
                    page(web, "document.activeElement === document.querySelector('.xterm-helper-textarea')") == "true"
            }
            var expected = ""
            fun expect(label: String, bytes: String) {
                expected += bytes
                await(label, 3_000, detail = { "expected=$expected actual=" + received(events(sftp)) }) {
                    received(events(sftp)) == expected
                }
            }
            fun edit(action: (android.view.inputmethod.InputConnection) -> Boolean) {
                val (connection, handler) = editor(activity)
                val result = FutureTask(Callable { action(connection) })
                assertTrue(handler.post(result))
                assertTrue("Android editor rejected edit", result.get(3, TimeUnit.SECONDS))
            }
            fun key(label: String) {
                compose.onNodeWithContentDescription(label).performScrollTo().performClick()
                compose.waitForIdle()
            }
            commit(activity, "ab")
            expect("ASCII commit appears before Enter", "6162")
            edit { it.deleteSurroundingText(1, 0) }
            expect("empty textarea backspace emits one DEL", "7f")
            edit { it.deleteSurroundingTextInCodePoints(1, 0) }
            expect("code point backspace emits one DEL", "7f")
            edit { it.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)) }
            edit { it.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)) }
            expect("IME Enter emits one CR", "0d")
            commit(activity, "first\n雪\r\nlast")
            expect("multiline IME commit normalizes newlines once", "first\r雪\rlast".toByteArray().hex())
            key("Ctrl")
            commit(activity, "c")
            expect("one-shot Ctrl+C", "03")
            commit(activity, "d")
            expect("Ctrl releases after one character", "64")
            key("Ctrl")
            key("Tab")
            expect("toolbar Tab sends once", "09")
            commit(activity, "a")
            expect("toolbar key releases armed Ctrl", "61")
            key("Esc")
            expect("toolbar Escape", "1b")
            for ((label, suffix) in listOf("方向上" to "41", "方向下" to "42", "方向左" to "44", "方向右" to "43")) {
                key(label)
                expect(label, "1b5b" + suffix)
            }
            key("Enter")
            expect("toolbar Enter", "0d")
            key("Ctrl+C")
            expect("toolbar interrupt", "03")
            key("Ctrl+D")
            expect("toolbar EOF", "04")
            awaitPhase(terminal, TerminalPhase.EXITED)
            assertEquals("all controls arrived once and in order", expected, received(events(sftp)))
            assertTrue("SFTP stays usable after controls and shell exit", "eof" in events(sftp))
        }
    }

    private fun orient(scenario: ActivityScenario<MainActivity>) {
        val orientation = args.getString("ptyOrientation") ?: return
        require(orientation in setOf("portrait", "landscape"))
        scenario.onActivity {
            it.requestedOrientation = if (orientation == "portrait") ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        await("requested orientation $orientation") {
            var matches = false
            scenario.onActivity {
                val area = Rect()
                it.window.decorView.getWindowVisibleDisplayFrame(area)
                matches = area.width() > 0 && area.height() > 0 &&
                    (area.height() > area.width()) == (orientation == "portrait")
            }
            matches
        }
    }

    private fun connected(mode: String, test: (Session, ChannelSftp, TerminalSession) -> Unit) {
        val supplied = listOf("ptyPort", "ptyPassword", "ptyPin").any(args::containsKey)
        val selected = args.getString("class").orEmpty().contains(javaClass.name)
        assumeTrue("Supply the loopback PTY fixture arguments", supplied || selected)
        val port = requireNotNull(args.getString("ptyPort")?.toIntOrNull()?.takeIf { it in 1..65535 }) { "Missing/invalid ptyPort" }
        val secret = requireNotNull(args.getString("ptyPassword")) { "Missing ptyPassword" }
        val pin = requireNotNull(args.getString("ptyPin")) { "Missing ptyPin" }
        require(pin.matches(Regex("SHA256:[A-Za-z0-9+/]{43}"))) { "Invalid fixture fingerprint" }
        val ssh = JSch()
        ssh.setHostKeyRepository(object : HostKeyRepository by ssh.hostKeyRepository {
            override fun check(host: String, key: ByteArray): Int {
                val digest = MessageDigest.getInstance("SHA-256").digest(key)
                val encoded = Base64.encodeToString(digest, Base64.NO_WRAP or Base64.NO_PADDING)
                return if (pin == "SHA256:$encoded") HostKeyRepository.OK else HostKeyRepository.CHANGED
            }
        })
        val session = ssh.getSession(mode, "127.0.0.1", port)
        try {
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setConfig("PreferredAuthentications", "password")
            session.setPassword(secret.toByteArray())
            session.timeout = 10_000
            session.connect(8_000)
            val sftp = session.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(8_000)
                val terminal = main { TerminalSession() }
                try { test(session, sftp, terminal) } finally { main { terminal.close() } }
            } finally { sftp.disconnect() }
        } finally { session.disconnect() }
    }

    private fun events(channel: ChannelSftp) = channel.get("/events").bufferedReader().use { it.readLines() }
    private fun received(events: List<String>) = events.filter { it.startsWith("rx ") }.joinToString("") { it.removePrefix("rx ") }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun awaitPhase(terminal: TerminalSession, expected: TerminalPhase) =
        await("phase $expected", detail = { main { "${terminal.phase} ${terminal.error.orEmpty()}" } }) {
            main { terminal.phase == expected }
        }

    private fun await(label: String, timeout: Long = deadline, detail: () -> String = { "" }, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (!ready()) {
            if (SystemClock.elapsedRealtime() >= end) fail("Timeout waiting for $label ${detail()}")
            SystemClock.sleep(25)
        }
    }

    private fun <T> main(block: () -> T): T {
        val work = FutureTask(Callable(block))
        instrumentation.runOnMainSync(work)
        return work.get()
    }

    private fun tapSurface(web: WebView) {
        val area = main {
            Rect().also { bounds ->
                assertTrue("terminal has no visible area", web.getGlobalVisibleRect(bounds))
                val origin = IntArray(2)
                web.rootView.getLocationOnScreen(origin)
                bounds.offset(origin[0], origin[1])
            }
        }
        tap(area)
    }

    private fun page(web: WebView, expression: String): String {
        val result = CompletableFuture<String>()
        main { web.evaluateJavascript(expression, result::complete) }
        return result.get(3, TimeUnit.SECONDS)
    }

    private fun readySurface(activity: MainActivity): WebView {
        var diagnostic = "No visible WebView"
        lateinit var surface: WebView
        await("visible xterm textarea", detail = { diagnostic }) {
            compose.waitForIdle()
            val candidate = main { activity.window.decorView.webView() } ?: return@await false
            val ready = page(candidate, "!!document.querySelector('.xterm-helper-textarea')") == "true"
            if (ready) surface = candidate else diagnostic = page(candidate,
                "[location.href,document.readyState,typeof Terminal,typeof FitAddon,document.getElementById('terminal')?.childElementCount,document.title,location.protocol === 'chrome-error:' ? document.body.innerText.slice(-500) : ''].join(' | ')")
            ready
        }
        return surface
    }

    private fun View.webView(): WebView? {
        if (this is WebView) return takeIf { isAttachedToWindow && isShown && width > 0 && height > 0 }
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).webView()?.let { return it }
        return null
    }

    private fun tap(bounds: Rect) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("system rejected touch", instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
        }
    }

    // A visible accessibility key is tapped at its actual screen coordinates. Some emulator IMEs
    // have no accessible keys. In that case use the focused Android editor's real InputConnection.
    private fun tapSoftA(): Boolean {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        val flags = info.flags
        info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        try {
            val end = SystemClock.elapsedRealtime() + 2_500
            do {
                val root = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.root
                val key = root?.let(::softA)
                if (key != null) { tap(key); return true }
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < end)
            return false
        } finally { info.flags = flags; automation.serviceInfo = info }
    }

    private fun softA(node: AccessibilityNodeInfo): Rect? {
        if (node.isVisibleToUser && listOf(node.text, node.contentDescription).any { it?.toString().equals("a", ignoreCase = true) }) {
            val bounds = Rect().also(node::getBoundsInScreen)
            if (!bounds.isEmpty) return bounds
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let(::softA)?.let { return it }
        return null
    }

    private fun editor(activity: MainActivity) = main {
            val editor = requireNotNull(activity.currentFocus) { "Terminal editor lost focus" }
            val connection = requireNotNull(editor.onCreateInputConnection(EditorInfo())) { "Focused editor has no Android InputConnection" }
            connection to (connection.handler ?: Handler(editor.context.mainLooper))
        }

    private fun commit(activity: MainActivity, text: String) {
        val (connection, handler) = editor(activity)
        val result = FutureTask(Callable { connection.commitText(text, 1) })
        assertTrue("editor handler stopped", handler.post(result))
        assertTrue("IME commit rejected", result.get(3, TimeUnit.SECONDS))
    }
}
