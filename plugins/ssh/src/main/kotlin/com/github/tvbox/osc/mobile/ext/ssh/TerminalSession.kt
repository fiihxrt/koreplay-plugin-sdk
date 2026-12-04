package com.github.tvbox.osc.mobile.ext.ssh

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelShell
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal enum class TerminalPhase { IDLE, CONNECTING, ACTIVE, EXITED, FAILED, CLOSED }

private data class TerminalSize(val columns: Int, val rows: Int, val width: Int, val height: Int)

/** The host tab owns the PTY. Attaching a display or opening the keyboard never starts another shell. */
internal class TerminalSession {
    private class Attempt(val session: Session) {
        @Volatile var channel: ChannelShell? = null
        var input: OutputStream? = null // accessed only by the writer
        val queuedBytes = AtomicInteger()
        var appliedSize: TerminalSize? = null // writer only
    }

    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "SSH terminal input") }
    @Volatile private var current: Attempt? = null
    @Volatile private var size = TerminalSize(80, 24, 640, 384)
    private val transcript = TerminalTranscript()
    private var display: ((ByteArray, Boolean) -> Unit)? = null
    private var displayed = 0L
    private var flushScheduled = false
    var phase by mutableStateOf(TerminalPhase.IDLE)
        private set
    var generation by mutableStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var exitCode by mutableStateOf<Int?>(null)
        private set

    // All state transitions and display callbacks run on the main thread. Only the ring is shared
    // with JSch's session reader, which must never wait on rendering or another SSH request.
    fun start(session: Session) {
        if (phase != TerminalPhase.IDLE && phase != TerminalPhase.EXITED && phase != TerminalPhase.FAILED) return
        val attempt = Attempt(session)
        current = attempt
        main.removeCallbacks(flush)
        synchronized(transcript) { transcript.reset(); displayed = 0L; flushScheduled = false }
        display?.invoke(ByteArray(0), true)
        generation++
        phase = TerminalPhase.CONNECTING
        exitCode = null
        error = null
        writer.execute {
            try {
                val ch = session.openChannel("shell") as? ChannelShell ?: throw IOException("无法建立 Shell 通道")
                attempt.channel = ch
                if (current !== attempt) { ch.disconnect(); return@execute }
                val initial = size
                ch.setPty(true)
                ch.setPtyType("xterm-256color", initial.columns, initial.rows, initial.width, initial.height)
                ch.setInputStream(null, true)
                val sink = Sink(attempt)
                ch.setOutputStream(sink, true)
                ch.setExtOutputStream(sink, true)
                ch.connect(8_000)
                if (current !== attempt) { ch.disconnect(); return@execute }
                attempt.input = ch.outputStream
                attempt.appliedSize = initial
                main.post {
                    if (current === attempt) {
                        phase = TerminalPhase.ACTIVE
                        scheduleResize()
                        checkChannel.run()
                    }
                }
            } catch (ex: Exception) {
                attempt.channel?.disconnect()
                main.post { if (current === attempt) finish(attempt, connectError(ex)) }
            }
        }
    }

    private fun connectError(ex: Exception): String = when {
        ex.message?.contains("timeout", ignoreCase = true) == true -> "打开终端超时，请重新打开"
        ex.message?.contains("channel request", ignoreCase = true) == true -> "服务器拒绝了交互终端请求，请检查该账号是否允许 PTY 和 Shell"
        else -> "无法打开终端，请检查 SSH 连接和账号的 Shell 权限"
    }

    private val checkChannel = object : Runnable {
        override fun run() {
            val attempt = current ?: return
            val ch = attempt.channel ?: return
            when {
                !attempt.session.isConnected -> finish(attempt, "SSH 连接已断开")
                ch.isClosed || !ch.isConnected -> finish(attempt, null)
                else -> main.postDelayed(this, 150)
            }
        }
    }

    private inner class Sink(private val attempt: Attempt) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            synchronized(transcript) {
                if (current !== attempt || len == 0) return
                transcript.append(b, off, len)
                if (display != null && !flushScheduled) {
                    flushScheduled = true
                    main.postDelayed(flush, 16)
                }
            }
        }
    }

    private val flush = Runnable { deliver() }

    private fun deliver() {
        val receiver: (ByteArray, Boolean) -> Unit
        val bytes: ByteArray
        val reset: Boolean
        synchronized(transcript) {
            flushScheduled = false
            receiver = display ?: return
            reset = displayed < transcript.first
            bytes = transcript.read(if (reset) transcript.first else displayed)
            displayed = transcript.end
        }
        if (bytes.isNotEmpty() || reset) receiver(bytes, reset)
    }

    fun attachDisplay(receiver: (ByteArray, Boolean) -> Unit) {
        main.removeCallbacks(flush)
        val past: ByteArray
        val unseen: ByteArray
        synchronized(transcript) {
            display = receiver
            flushScheduled = false
            past = transcript.read(transcript.first, displayed)
            unseen = transcript.read(displayed)
            displayed = transcript.end
        }
        // Restore prior output silently. Unseen bytes can contain a live device-status query
        // from a remote program waiting for its first reply while the WebView was mounting.
        receiver(past, true)
        if (unseen.isNotEmpty()) receiver(unseen, false)
    }

    fun detachDisplay(receiver: (ByteArray, Boolean) -> Unit) {
        synchronized(transcript) { if (display === receiver) display = null }
    }

    fun sendRaw(bytes: ByteArray) {
        val attempt = current ?: return
        if (phase != TerminalPhase.ACTIVE || bytes.isEmpty()) return
        // Limit queued paste data if a server stops reading. Never delay Android input on a socket write.
        if (bytes.size > 1024 * 1024 || attempt.queuedBytes.get() > 1024 * 1024 - bytes.size) {
            error = "终端输入过长，请分段粘贴"
            return
        }
        error = null
        val copy = bytes.copyOf()
        attempt.queuedBytes.addAndGet(copy.size)
        writer.execute {
            try {
                if (current !== attempt) return@execute
                val stream = attempt.input ?: throw IOException("输入通道已关闭")
                stream.write(copy)
                stream.flush()
            } catch (_: Exception) {
                main.post {
                    if (current === attempt) {
                        val remoteExit = attempt.session.isConnected && attempt.channel?.isClosed == true
                        finish(attempt, if (remoteExit) null else "终端输入通道已断开")
                    }
                }
            } finally {
                java.util.Arrays.fill(copy, 0.toByte())
                attempt.queuedBytes.addAndGet(-copy.size)
            }
        }
    }

    fun resize(cols: Int, rows: Int, pixelWidth: Int, pixelHeight: Int) {
        if (cols < 2 || rows < 1 || pixelWidth < 1 || pixelHeight < 1) return
        val next = TerminalSize(cols.coerceAtMost(1000), rows.coerceAtMost(1000), pixelWidth, pixelHeight)
        if (size != next) { size = next; scheduleResize() }
    }

    private val sendSize = Runnable {
        val attempt = current
        if (attempt != null && phase == TerminalPhase.ACTIVE) writer.execute {
            val next = size
            if (current === attempt && attempt.appliedSize != next) {
                attempt.channel?.setPtySize(next.columns, next.rows, next.width, next.height)
                attempt.appliedSize = next
            }
        }
    }

    private fun scheduleResize() {
        main.removeCallbacks(sendSize)
        if (phase == TerminalPhase.ACTIVE) main.postDelayed(sendSize, 60)
    }

    fun hostDisconnected() {
        val attempt = current
        if (attempt != null) finish(attempt, "SSH 连接已断开")
        else if (phase == TerminalPhase.IDLE) { error = "SSH 连接已断开"; phase = TerminalPhase.FAILED }
    }

    private fun finish(attempt: Attempt, failure: String?) {
        if (current !== attempt) return
        current = null
        main.removeCallbacks(checkChannel)
        main.removeCallbacks(sendSize)
        main.removeCallbacks(flush)
        deliver()
        val ch = attempt.channel
        exitCode = ch?.exitStatus?.takeIf { it >= 0 }
        error = failure
        phase = if (failure == null) TerminalPhase.EXITED else TerminalPhase.FAILED
        if (ch != null && ch.isConnected) disconnect(ch)
    }

    private fun disconnect(ch: ChannelShell) { Thread({ ch.disconnect() }, "SSH terminal close").start() }

    fun close() {
        if (phase == TerminalPhase.CLOSED) return
        val attempt = current
        current = null
        main.removeCallbacksAndMessages(null)
        phase = TerminalPhase.CLOSED
        synchronized(transcript) { display = null; transcript.reset(); flushScheduled = false }
        attempt?.channel?.let(::disconnect)
        writer.shutdown()
    }
}
