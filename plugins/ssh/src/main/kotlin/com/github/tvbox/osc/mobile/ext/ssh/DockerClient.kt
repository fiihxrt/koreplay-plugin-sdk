package com.github.tvbox.osc.mobile.ext.ssh

import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelExec
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.JSchException
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class DockerContainer(val id: String, val name: String, val image: String, val state: String, val status: String) {
    val running get() = state == "running"
    val stopped get() = state == "exited" || state == "created" || state == "dead"

    fun allows(action: DockerAction): Boolean = when (action) {
        DockerAction.START -> state == "created" || state == "exited"
        DockerAction.STOP, DockerAction.RESTART -> running
    }
}

internal enum class DockerAction(val label: String, internal val arguments: String) {
    START("启动", "start"), STOP("停止", "stop --time 10"), RESTART("重启", "restart --time 10"),
}

internal data class DockerLogs(val text: String, val truncated: Boolean)

private val fullId = Regex("[0-9a-f]{64}")
private const val LOG_BYTES = 64 * 1024
private const val LIST_FORMAT = "'{{.ID}}|{{.Names}}|{{.Image}}|{{.State}}|{{.Status}}'"

// A user's default Docker context can point at a different host. Use a local Unix socket,
// including a rootless daemon, so the host named in the confirmation is the one being managed.
private val localDocker = """
    case "${'$'}{DOCKER_HOST:-}" in
      unix://*) socket="${'$'}DOCKER_HOST" ;;
      *) if [ -n "${'$'}{XDG_RUNTIME_DIR:-}" ] && [ -S "${'$'}XDG_RUNTIME_DIR/docker.sock" ]; then
           socket="unix://${'$'}XDG_RUNTIME_DIR/docker.sock"
         else socket=unix:///var/run/docker.sock; fi ;;
    esac
    unset DOCKER_CONTEXT
    LC_ALL=C exec docker --host "${'$'}socket" container
""".trimIndent()

/** Blocking operations on an already authenticated session. Each request owns only its exec channel. */
internal class DockerClient(private val session: Session) {
    private val changing = AtomicBoolean(false)

    fun list(): List<DockerContainer> {
        val result = execute("ls --all --no-trunc --format $LIST_FORMAT", 256 * 1024)
        val ids = HashSet<String>()
        return result.text.lineSequence().filter { it.isNotBlank() }.map { line ->
            val parts = line.split('|', limit = 5)
            if (parts.size != 5 || !fullId.matches(parts[0]) || !ids.add(parts[0]) ||
                parts.drop(1).any { it.isBlank() || it.any(Char::isISOControl) }) {
                throw IOException("Docker 返回的容器列表格式异常")
            }
            DockerContainer(parts[0], parts[1], parts[2], parts[3], parts[4])
        }.toList()
    }

    fun logs(id: String): DockerLogs {
        requireId(id)
        // Docker emits container stderr on CLI stderr. Merge at the source to keep the order.
        val result = execute("logs --tail 100 --timestamps $id 2>&1", LOG_BYTES, allowTruncated = true)
        return DockerLogs(result.text, result.truncated)
    }

    fun perform(id: String, action: DockerAction) {
        requireId(id)
        if (!changing.compareAndSet(false, true)) throw IOException("当前主机已有容器操作正在执行")
        try {
            execute("${action.arguments} $id", 4096, timeoutSeconds = 25)
        } finally {
            changing.set(false)
        }
    }

    private fun requireId(id: String) {
        require(fullId.matches(id)) { "容器标识无效" }
    }

    private data class Reply(val text: String, val truncated: Boolean)

    private fun execute(arguments: String, limit: Int, timeoutSeconds: Long = 10, allowTruncated: Boolean = false): Reply {
        if (!session.isConnected) throw IOException("SSH 会话已断开")
        val started = System.nanoTime()
        val channel = try {
            session.openChannel("exec") as? ChannelExec ?: throw IOException("无法打开 SSH 执行通道")
        } catch (e: JSchException) {
            throw IOException("无法打开 SSH 执行通道", e)
        }
        val output = CappedOutput(limit)
        val errors = CappedOutput(8192)
        try {
            channel.setInputStream(null)
            channel.setOutputStream(output)
            channel.setErrStream(errors)
            channel.setCommand("$localDocker $arguments")
            channel.connect(3_000)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(timeoutSeconds)) {
                    throw IOException("Docker 请求超时，请刷新以确认容器状态")
                }
                if (!session.isConnected) throw IOException("SSH 会话已断开，请重新连接")
                val closed = channel.isClosed
                if (errors.truncated) throw IOException("Docker 错误输出超过 8 KiB")
                if (output.truncated && !allowTruncated) throw IOException("Docker 输出超过 ${limit / 1024} KiB，请求已结束")
                if (closed) break
                if (output.truncated) return Reply(output.text(), true)
                Thread.sleep(30)
            }
            val status = channel.exitStatus
            if (status != 0 || channel.exitSignal != null) {
                val diagnostic = errors.text().ifBlank { if (allowTruncated) output.text() else "" }
                throw commandFailure(status, diagnostic)
            }
            return Reply(output.text(), output.truncated)
        } catch (e: JSchException) {
            throw IOException("SSH 未能完成 Docker 请求，请检查连接及执行权限", e)
        } finally {
            channel.disconnect()
        }
    }
}

private fun commandFailure(code: Int, diagnostic: String): IOException {
    val text = diagnostic.lowercase(java.util.Locale.ROOT)
    val message = when {
        code == 127 -> "未找到 Docker 命令，请确认此主机已安装 Docker CLI"
        code == 126 || "permission denied" in text || "access denied" in text || "authorization denied" in text ->
            "当前 SSH 账号没有操作 Docker 的权限"
        "cannot connect" in text || "connection refused" in text || "no such file or directory" in text && "docker.sock" in text ->
            "无法连接本机 Docker 服务，请检查守护进程和套接字"
        "no such container" in text -> "容器已不存在，请刷新列表"
        code < 0 -> "未收到 Docker 的退出状态，请刷新确认结果"
        else -> "Docker 请求失败（退出码 $code）" + diagnostic.lineSequence().firstOrNull { it.isNotBlank() }
            .orEmpty().filterNot(Char::isISOControl).take(200).let { if (it.isEmpty()) "" else "\n$it" }
    }
    return IOException(message)
}

// JSch writes from its shared session reader. Discard excess bytes without blocking or throwing there.
private class CappedOutput(private val limit: Int) : OutputStream() {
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
