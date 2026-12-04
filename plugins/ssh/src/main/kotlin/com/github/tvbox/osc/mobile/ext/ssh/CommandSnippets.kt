package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelExec
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.JSchException
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** A saved shell command shortcut, shared across every host (the command itself decides what it touches). */
internal data class CommandSnippet(val id: String, val label: String, val command: String)

internal fun snippetError(label: String, command: String): String? = when {
    label.isBlank() -> "请输入名称"
    label.any(Char::isISOControl) -> "名称不能包含控制字符"
    command.isBlank() -> "请输入命令"
    command.any { it.isISOControl() && it != '\n' && it != '\t' } -> "命令不能包含控制字符"
    else -> null
}

/** Simple SharedPreferences-backed store, one JSON array under a single key \u2014 consistent with how
 * the rest of this plugin persists small settings, and avoids a new storage dependency. */
internal class SnippetStore(context: Context) {
    private val prefs = context.getSharedPreferences("ssh.snippets", Context.MODE_PRIVATE)

    fun load(): List<CommandSnippet> {
        val text = prefs.getString(KEY, null) ?: return defaults
        return runCatching {
            val array = JSONArray(text)
            (0 until array.length()).mapNotNull { index ->
                val entry = array.optJSONObject(index) ?: return@mapNotNull null
                val id = entry.optString("id").ifBlank { return@mapNotNull null }
                val label = entry.optString("label")
                val command = entry.optString("command")
                if (snippetError(label, command) != null) null else CommandSnippet(id, label, command)
            }
        }.getOrDefault(defaults)
    }

    fun save(snippets: List<CommandSnippet>) {
        val array = JSONArray()
        for (snippet in snippets) array.put(JSONObject().apply {
            put("id", snippet.id); put("label", snippet.label); put("command", snippet.command)
        })
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "snippets.v1"
        val defaults = listOf(
            CommandSnippet(UUID.randomUUID().toString(), "磁盘占用", "df -h"),
            CommandSnippet(UUID.randomUUID().toString(), "内存占用", "free -h"),
            CommandSnippet(UUID.randomUUID().toString(), "占用内存最高的进程", "ps aux --sort=-%mem | head -n 10"),
        )
    }
}

internal data class SnippetResult(val text: String, val truncated: Boolean, val exitCode: Int)

private const val SNIPPET_OUTPUT_LIMIT = 48 * 1024

private class CappedSnippetOutput(private val limit: Int) : OutputStream() {
    private val bytes = ByteArrayOutputStream()
    @Volatile var truncated = false
        private set

    @Synchronized override fun write(b: Int) {
        if (bytes.size() < limit) bytes.write(b) else truncated = true
    }

    @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
        val count = minOf(len, limit - bytes.size())
        bytes.write(b, off, count)
        if (count < len) truncated = true
    }

    @Synchronized fun text(): String = bytes.toString("UTF-8")
}

/** Runs an arbitrary user-authored shell command on an already connected session. Unlike
 * [readServerMetrics] and [DockerClient], the command text is user input, so this only caps
 * output size and enforces a timeout \u2014 it does not otherwise constrain what runs. */
internal fun runSnippetCommand(session: Session, command: String, timeoutSeconds: Long = 20): SnippetResult {
    if (!session.isConnected) throw IOException("SSH 会话已断开")
    val channel = try {
        session.openChannel("exec") as? ChannelExec ?: throw IOException("无法打开 SSH 执行通道")
    } catch (e: JSchException) {
        throw IOException("无法打开 SSH 执行通道", e)
    }
    val output = CappedSnippetOutput(SNIPPET_OUTPUT_LIMIT)
    val started = System.nanoTime()
    try {
        channel.setPty(false)
        channel.setInputStream(null)
        channel.setOutputStream(output)
        channel.setErrStream(output)
        channel.setCommand(command)
        channel.connect(3_000)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(timeoutSeconds)) throw IOException("命令执行超时")
            if (!session.isConnected) throw IOException("SSH 会话已断开")
            if (channel.isClosed) break
            if (output.truncated) break
            Thread.sleep(30)
        }
        return SnippetResult(output.text(), output.truncated, if (output.truncated) 0 else channel.exitStatus)
    } catch (e: JSchException) {
        throw IOException("命令未能执行，请检查连接", e)
    } finally {
        channel.disconnect()
    }
}
