package com.github.tvbox.osc.mobile.ext.ssh

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.util.ArrayDeque
import java.util.zip.GZIPInputStream

/** Screen-owned controls. The foreground console binds them on the main thread. */
internal class TerminalConsoleControls {
    internal var dispatch: ((String) -> Unit)? = null
    var ctrlArmed by mutableStateOf(false)
        private set

    fun copyScreen() { dispatch?.invoke("copy") }
    fun clearScrollback() { dispatch?.invoke("clear") }
    fun arrow(direction: Char) { if (direction in 'A'..'D') dispatch?.invoke("arrow $direction") }
    fun armCtrl() { dispatch?.invoke("ctrl") }

    internal fun toggleCtrl() { ctrlArmed = !ctrlArmed }
    internal fun disarm() { ctrlArmed = false }

    internal fun consumeAscii(code: Int): Byte {
        if (!ctrlArmed) return code.toByte()
        disarm()
        return when (code.toChar()) {
            in 'a'..'z', in '@'..'_' -> code and 31
            ' ', '2', '`' -> 0
            in '3'..'7' -> code - '3'.code + 27
            '/' -> 31
            '?', '8' -> 127
            else -> code
        }.toByte()
    }
}

@Composable
internal fun TerminalConsole(
    terminal: TerminalSession, modifier: Modifier, keyboardRequest: Int, controls: TerminalConsoleControls,
) {
    val generation = terminal.generation
    key(terminal, generation) {
        AndroidView(
            factory = { ConsoleSlot(it, terminal, generation, keyboardRequest) },
            modifier = modifier,
            onRelease = { it.release() },
            update = { it.update(controls, terminal.phase, keyboardRequest) },
        )
    }
}

private const val ORIGIN = "https://ssh-console.invalid"
private const val PAGE = "$ORIGIN/terminal"
private const val BLOCK = 16 * 1024
private const val MAX_BLOCKS = 32
private const val COPY_LIMIT = 128 * 1024

private val terminalHtml: ByteArray by lazy {
    val compressed = Base64.decode(TerminalPageData.encoded(), Base64.DEFAULT)
    GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
}

// Keep one detached renderer briefly. Its parser, alternate screen, partial UTF-8,
// scroll position and display subscription all survive a trip to another tab.
private object ParkedConsole {
    private val main = Handler(Looper.getMainLooper())
    private var saved: ConsoleView? = null
    private val expire = Runnable { val old = saved; saved = null; old?.dispose() }

    fun take(context: Context, terminal: TerminalSession, generation: Int): ConsoleView {
        val old = saved
        if (old != null && old.terminal === terminal) {
            main.removeCallbacks(expire)
            saved = null
            if (old.context === context && old.generation == generation) return old
            old.dispose()
        }
        return ConsoleView(context, terminal, generation)
    }

    fun park(view: ConsoleView) {
        main.removeCallbacks(expire)
        expire.run()
        if (view.terminal.generation != view.generation || view.terminal.phase == TerminalPhase.CLOSED) {
            view.dispose()
        } else {
            saved = view
            main.postDelayed(expire, 45_000L)
        }
    }

    fun forget(view: ConsoleView) {
        if (saved === view) { main.removeCallbacks(expire); saved = null }
    }
}

private class ConsoleSlot(
    context: Context, private val terminal: TerminalSession, private val generation: Int, keyboardRequest: Int,
) : FrameLayout(context) {
    private var console: ConsoleView? = null
    private val startupTimeout = Runnable {
        console?.let { if (!it.ready) showFailure("终端显示启动超时") }
    }
    private var controls: TerminalConsoleControls? = null
    private var lastKeyboard = keyboardRequest
    private var released = false
    private val action: (String) -> Unit = { command ->
        if (command == "ctrl") {
            if (console != null && terminal.phase == TerminalPhase.ACTIVE) controls?.toggleCtrl()
        } else {
            if (command.startsWith("arrow ")) controls?.disarm()
            console?.command(command)
        }
    }

    init {
        setBackgroundColor(Color.rgb(16, 20, 24))
        mount()
    }

    private fun mount() {
        if (released || generation != terminal.generation) return
        removeAllViews()
        val view = try {
            ParkedConsole.take(context, terminal, generation)
        } catch (_: Exception) {
            showFailure("无法启动终端显示")
            return
        }
        console = view
        view.slot = this
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.command("measure")
        if (!view.ready) postDelayed(startupTimeout, 10_000L)
    }

    fun rendererReady() { removeCallbacks(startupTimeout) }

    fun rendererFailed(view: ConsoleView) {
        if (!released && console === view) showFailure("终端显示已中断")
    }

    private fun showFailure(message: String) {
        removeCallbacks(startupTimeout)
        val old = console
        console = null
        removeAllViews()
        old?.dispose()
        controls?.disarm()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(TextView(context).apply {
                text = message
                setTextColor(Color.WHITE)
            })
            addView(Button(context).apply {
                text = "重试显示"
                setOnClickListener { mount() }
            })
        }
        addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun update(next: TerminalConsoleControls, phase: TerminalPhase, keyboardRequest: Int) {
        if (controls !== next) {
            unbind()
            controls = next
            next.disarm()
            next.dispatch = action
        }
        if (phase != TerminalPhase.ACTIVE) next.disarm()
        console?.syncPhase(phase)
        if (lastKeyboard != keyboardRequest) {
            lastKeyboard = keyboardRequest
            console?.command("focus")
        }
    }

    override fun onDetachedFromWindow() {
        controls?.disarm()
        super.onDetachedFromWindow()
    }

    fun typed() { controls?.disarm() }
    fun ascii(code: Int): Byte = controls?.consumeAscii(code) ?: code.toByte()

    private fun unbind() {
        controls?.let { if (it.dispatch === action) { it.disarm(); it.dispatch = null } }
        controls = null
    }

    fun release() {
        released = true
        unbind()
        removeCallbacks(startupTimeout)
        console?.let { view ->
            view.leaveForeground()
            removeView(view)
            ParkedConsole.park(view)
        }
        console = null
    }
}

private class OutputBlock(val replay: Boolean) {
    val data = ByteArray(BLOCK)
    var used = 0
}

@Suppress("SetJavaScriptEnabled", "DEPRECATION")
private class ConsoleView(context: Context, val terminal: TerminalSession, val generation: Int) : WebView(context) {
    var slot: ConsoleSlot? = null
    private var port: WebMessagePort? = null
    private var disposed = false
    var ready = false
        private set
    private var busy = false
    private var replaying = false
    private var gap = false
    private var inputEnabled: Boolean? = null
    private var requestedFocus = false
    private var copyPending = false
    private var attaching = false
    private var phase = terminal.phase
    private val toolbar = ArrayDeque<String>()
    private val pending = ArrayDeque<OutputBlock>()
    private val display: (ByteArray, Boolean) -> Unit = { bytes, replay ->
        if (!disposed && terminal.generation == generation) {
            // The session may replace the whole transcript again if its reader
            // overtakes the display offset. Discard the superseded pending tail.
            if (replay && !attaching) { pending.clear(); gap = true }
            enqueue(bytes, replay)
        }
    }

    init {
        setBackgroundColor(Color.rgb(16, 20, 24))
        isFocusableInTouchMode = true
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        settings.apply {
            javaScriptEnabled = true
            // Requests must reach shouldInterceptRequest on OEM WebViews as well. Every request
            // receives a local response; only the exact main-document URL returns content.
            blockNetworkLoads = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            domStorageEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setSupportZoom(false)
            disabledActionModeMenuItems = WebSettings.MENU_ITEM_SHARE or WebSettings.MENU_ITEM_WEB_SEARCH or WebSettings.MENU_ITEM_PROCESS_TEXT
        }
        setDownloadListener { _, _, _, _, _ -> }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                // Never surface page/terminal content through host logs or error UI.
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR && message.sourceId() == PAGE) {
                    post { if (!disposed) fail() }
                }
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) post { if (!disposed) fail() }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldOverrideUrlLoading(view: WebView, url: String) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.isForMainFrame && request.method == "GET" && request.url.toString() == PAGE) {
                    return WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream(terminalHtml))
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != PAGE || disposed || port != null) return
                val channel = createWebMessageChannel()
                port = channel[0]
                channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(port: WebMessagePort, message: WebMessage) {
                        if (!disposed && terminal.generation == generation) receive(message.data ?: return)
                    }
                })
                postWebMessage(WebMessage("terminal-port", arrayOf(channel[1])), Uri.parse(ORIGIN))
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail()
                return true
            }
        }
        loadUrl(PAGE)
    }

    private fun fail() {
        val owner = slot
        if (owner == null) dispose() else owner.rendererFailed(this)
    }

    private fun postMessage(text: String) { port?.postMessage(WebMessage(text)) }

    private fun enqueue(bytes: ByteArray, replay: Boolean) {
        var offset = (bytes.size - BLOCK * MAX_BLOCKS).coerceAtLeast(0)
        if (offset > 0) { pending.clear(); gap = true }
        while (offset < bytes.size) {
            var block = pending.peekLast()
            if (block == null || block.used == BLOCK || block.replay != replay) {
                if (pending.size == MAX_BLOCKS) { pending.removeFirst(); gap = true }
                block = OutputBlock(replay)
                pending.addLast(block)
            }
            val n = minOf(BLOCK - block.used, bytes.size - offset)
            System.arraycopy(bytes, offset, block.data, block.used, n)
            block.used += n
            offset += n
        }
        pump()
    }

    // At most one write is in Chromium. ACK means xterm has parsed those bytes,
    // so the replay boundary also covers asynchronously generated device replies.
    private fun pump() {
        if (!ready || disposed || attaching) return
        val block = pending.peekFirst()
        val readingHistory = if (busy) replaying else block?.replay == true
        val enabled = terminal.phase == TerminalPhase.ACTIVE && !readingHistory
        if (inputEnabled != enabled) {
            inputEnabled = enabled
            postMessage(if (enabled) "active" else "readonly")
        }
        if (enabled && requestedFocus && slot != null && isAttachedToWindow) {
            requestedFocus = false
            requestFocus()
            postMessage("focus")
        }
        if (busy) return
        if (gap) { postMessage("gap"); gap = false }
        // A button observes the last parsed screen and mode. During startup wait
        // for all replay bytes, then service buttons even under continuous output.
        if (!readingHistory) {
            while (!toolbar.isEmpty()) {
                val command = toolbar.removeFirst()
                if (command == "copy") copyPending = true
                postMessage(command)
            }
        }
        if (block == null || (!block.replay && terminal.phase == TerminalPhase.CONNECTING)) return
        pending.removeFirst()
        busy = true
        replaying = block.replay
        val data = Base64.encodeToString(block.data, 0, block.used, Base64.NO_WRAP)
        postMessage((if (block.replay) "replay " else "live ") + data)
    }

    fun syncPhase(next: TerminalPhase) {
        if (phase != next) {
            phase = next
            if (next == TerminalPhase.ACTIVE) command("measure")
        }
        pump()
    }

    fun command(command: String) {
        if (disposed || terminal.generation != generation) return
        when (command) {
            "focus" -> { requestedFocus = true; pump() }
            "measure" -> if (ready) postMessage(command)
            else -> if (slot != null && toolbar.size < 32) {
                if (command == "copy" && (copyPending || toolbar.contains(command))) return
                toolbar.addLast(command)
                pump()
            }
        }
    }

    private fun receive(message: String) {
        when {
            message == "ready" -> {
                if (ready) return
                ready = true
                if (slot == null) postMessage("blur") else slot?.rendererReady()
                // A broken page must not mark unseen SSH output as displayed.
                // Attach only once the parser can accept synchronous replay + live bytes.
                attaching = true
                try { terminal.attachDisplay(display) } finally { attaching = false }
                pump()
            }
            message == "failed" -> fail()
            message == "ack" -> { busy = false; replaying = false; pump() }
            message == "ime" -> if (slot != null && isAttachedToWindow && terminal.phase == TerminalPhase.ACTIVE) {
                requestFocus()
                context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
            message.startsWith("size ") -> {
                if (slot == null) return
                val v = message.substring(5).split(' ')
                if (v.size != 4) return
                val cols = v[0].toIntOrNull() ?: return
                val rows = v[1].toIntOrNull() ?: return
                val width = v[2].toIntOrNull() ?: return
                val height = v[3].toIntOrNull() ?: return
                if (cols > 0 && rows > 0 && width > 0 && height > 0) terminal.resize(cols, rows, width, height)
            }
            message.startsWith("copy ") || message.startsWith("copy-tail ") -> {
                if (!copyPending || slot == null) return
                copyPending = false
                val text = message.substringAfter(' ')
                if (text.isEmpty() || text.length > COPY_LIMIT) return
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("SSH 终端", text))
                if (message.startsWith("copy-tail ")) Toast.makeText(context, "已复制最近 128K 字符", Toast.LENGTH_SHORT).show()
            }
            message == "typed" -> slot?.typed()
            message.startsWith("key ") && terminal.phase == TerminalPhase.ACTIVE -> {
                val code = message.substring(4).toIntOrNull() ?: return
                if (code in 0..127) slot?.let { terminal.sendRaw(byteArrayOf(it.ascii(code))) }
            }
            message.startsWith("input ") && terminal.phase == TerminalPhase.ACTIVE -> {
                if (message.length !in 7..(6 + (BLOCK + 2) / 3 * 4)) return
                val bytes = Base64.decode(message.substring(6), Base64.NO_WRAP)
                terminal.sendRaw(bytes)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pump()
        command("measure")
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val original = super.onCreateInputConnection(outAttrs) ?: return null
        outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : InputConnectionWrapper(original, false) {
            // With an empty textarea Chromium can drop a surrounding-text delete
            // without producing any DOM event. Send ordinary WebView key events via
            // the same IME connection so xterm sees them in normal keyboard order.
            private fun emptyDelete(before: Int, after: Int): Boolean {
                if (before !in 1..128 || after != 0 || !getSelectedText(0).isNullOrEmpty() ||
                    getTextBeforeCursor(1, 0)?.length != 0 || getTextAfterCursor(1, 0)?.length != 0) return false
                repeat(before) {
                    original.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                    original.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
                }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
                emptyDelete(beforeLength, afterLength) || super.deleteSurroundingText(beforeLength, afterLength)

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
                emptyDelete(beforeLength, afterLength) || super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }
    }

    fun leaveForeground() {
        requestedFocus = false
        copyPending = false
        toolbar.clear()
        slot = null
        if (!disposed) { if (ready) postMessage("blur"); clearFocus() }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        ParkedConsole.forget(this)
        if (ready) terminal.detachDisplay(display)
        port?.close()
        port = null
        pending.clear()
        slot = null
        destroy()
    }
}
