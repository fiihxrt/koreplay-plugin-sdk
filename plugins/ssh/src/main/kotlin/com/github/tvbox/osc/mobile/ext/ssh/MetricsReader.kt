package com.github.tvbox.osc.mobile.ext.ssh

import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelExec
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.JSchException
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class ServerMetrics(
    val sampledAtMillis: Long,
    val kernelName: String?,
    val hostname: String?,
    val memoryTotalBytes: Long?,
    val memoryAvailableBytes: Long?,
    val uptimeSeconds: Long?,
    val loadAverages: List<Double>?,
    val cpuUsedFraction: Double? = null,
    val rootDisk: RootDiskMetrics? = null,
) {
    val memoryUsedFraction: Double? get() {
        val total = memoryTotalBytes ?: return null
        val available = memoryAvailableBytes ?: return null
        if (total <= 0 || available !in 0..total) return null
        return (total - available).toDouble() / total
    }
}

internal data class RootDiskMetrics(
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val usedPercent: Int,
)

private const val START = "SSH_METRICS_BEGIN"
private const val END = "SSH_METRICS_END"

// Fixed exec request. No profile fields, paths or other caller input enter the command.
private val metricsCommand = """
    printf '\n%s\n' '$START'
    printf 'kernel='; uname -s
    printf '\nhost='; uname -n
    printf '\n'; cat /proc/meminfo
    printf '\nuptime='; cat /proc/uptime
    printf '\nload='; cat /proc/loadavg
    printf '\ncpu1='; head -n 1 /proc/stat
    printf '\ncpu2='; sleep 1 && head -n 1 /proc/stat
    printf '\nroot_disk\n'; LC_ALL=C df -Pk /
    printf '\n%s\n' '$END'
""".trimIndent()

private const val STREAM_LIMIT = 16 * 1024

// The shared JSch reader must never wait for the sampling worker to drain a pipe.
private class LimitedOutput : ByteArrayOutputStream() {
    @Volatile var exceeded = false
        private set

    @Synchronized override fun write(b: Int) {
        if (count >= STREAM_LIMIT) exceeded = true
        if (!exceeded) super.write(b)
    }

    @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
        if (len > STREAM_LIMIT - count) exceeded = true
        if (!exceeded) super.write(b, off, len)
    }
}

/** Blocking call for the connection worker. Sampling time uses the client's wall clock. */
internal fun readServerMetrics(session: Session): ServerMetrics {
    if (!session.isConnected) throw IOException("SSH 会话已断开")
    val channel = try {
        session.openChannel("exec") as? ChannelExec
    } catch (e: JSchException) {
        throw IOException("无法打开 SSH 采样通道", e)
    } ?: throw IOException("无法打开 SSH 采样通道")
    try {
        val stdout = LimitedOutput()
        val stderr = LimitedOutput()
        channel.setPty(false)
        channel.setInputStream(null)
        channel.setOutputStream(stdout)
        channel.setErrStream(stderr)
        channel.setCommand(metricsCommand)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        channel.connect(3_000)
        while (session.isConnected && !channel.isClosed && !stdout.exceeded && !stderr.exceeded) {
            if (System.nanoTime() - deadline >= 0) break
            Thread.sleep(40)
        }
        if (System.nanoTime() - deadline >= 0) throw IOException("读取主机指标超时")
        if (stdout.exceeded || stderr.exceeded) throw IOException("主机采样输出超出大小限制")
        if (!session.isConnected) throw IOException("采样期间 SSH 会话已断开")
        if (channel.exitStatus > 0 || channel.exitSignal != null) throw IOException("主机未能执行只读采样命令（需要兼容 Linux 的命令环境）")
        return parseServerMetrics(stdout.toString("UTF-8"), System.currentTimeMillis())
    } catch (e: JSchException) {
        throw IOException("无法启动 SSH 采样通道，请检查连接和远端命令执行权限", e)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("主机采样已取消", e)
    } finally {
        channel.disconnect()
    }
}

private val whitespace = Regex("\\s+")
private val decimal = Regex("[0-9]+(?:\\.[0-9]+)?")

internal fun parseServerMetrics(output: String, sampledAtMillis: Long): ServerMetrics {
    val lines = output.lines()
    val start = lines.indexOf(START)
    var end = start + 1
    while (end < lines.size && lines[end] != END) end++
    if (start < 0 || end == lines.size) throw IOException("未收到完整的主机采样，请确认远端支持只读命令执行")
    val fields = lines.subList(start + 1, end)
    fun field(prefix: String) = fields.firstOrNull { it.startsWith(prefix) }?.substring(prefix.length)?.trim()
    fun name(prefix: String) = field(prefix)?.takeIf { value ->
        value.length in 1..255 && value.none {
            Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt()
        }
    }
    val kernel = name("kernel=")
    val host = name("host=")
    if (kernel != "Linux") return ServerMetrics(sampledAtMillis, kernel, host, null, null, null, null)

    fun bytes(prefix: String): Long? {
        val parts = field(prefix)?.split(whitespace) ?: return null
        if (parts.size != 2 || parts[1] != "kB") return null
        return kibToBytes(parts[0])
    }
    val total = bytes("MemTotal:")?.takeIf { it > 0 }
    val available = bytes("MemAvailable:")?.takeIf { total == null || it <= total }
    val uptime = field("uptime=")?.split(whitespace, limit = 2)?.first()?.takeIf(decimal::matches)?.substringBefore('.')?.toLongOrNull()
    val loads = field("load=")?.split(whitespace, limit = 4)?.take(3)?.mapNotNull { token ->
        token.takeIf(decimal::matches)?.toDoubleOrNull()?.takeIf(Double::isFinite)
    }?.takeIf { it.size == 3 }
    val cpu = cpuUsage(field("cpu1="), field("cpu2="))
    // POSIX df -P emits one header and one row for the requested filesystem.
    val diskHeader = fields.indexOf("root_disk")
    val disk = if (diskHeader >= 0) fields.getOrNull(diskHeader + 2)?.let(::parseRootDisk) else null
    return ServerMetrics(sampledAtMillis, kernel, host, total, available, uptime, loads, cpu, disk)
}

private fun kibToBytes(text: String): Long? =
    text.toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 1024 }?.times(1024)

private fun cpuUsage(first: String?, second: String?): Double? {
    fun counters(line: String?): List<Long>? {
        val parts = line?.split(whitespace) ?: return null
        if (parts.first() != "cpu" || parts.size < 5) return null
        // guest and guest_nice are already included in user and nice.
        return parts.subList(1, minOf(parts.size, 9)).map { it.toLongOrNull()?.takeIf { tick -> tick >= 0 } ?: return null }
    }
    val before = counters(first) ?: return null
    val after = counters(second) ?: return null
    if (before.size != after.size) return null
    var busy = 0.0
    var total = 0.0
    for (index in before.indices) {
        val delta = after[index] - before[index]
        if (delta < 0) return null // Counter reset, hotplug or a regressing iowait counter.
        total += delta
        if (index != 3 && index != 4) busy += delta // Exclude idle and iowait.
    }
    return if (total > 0) busy / total else null
}

private fun parseRootDisk(row: String): RootDiskMetrics? {
    // Count from the mount point so a filesystem name containing spaces is harmless.
    val fields = row.trim().split(whitespace)
    if (fields.size < 6 || fields.last() != "/") return null
    val index = fields.size - 5
    val total = kibToBytes(fields[index])?.takeIf { it > 0 } ?: return null
    val used = kibToBytes(fields[index + 1])?.takeIf { it <= total } ?: return null
    val available = kibToBytes(fields[index + 2])?.takeIf { it <= total } ?: return null
    val capacity = fields[index + 3]
    if (!capacity.endsWith('%')) return null
    val percent = capacity.substring(0, capacity.length - 1).toIntOrNull()?.takeIf { it in 0..100 } ?: return null
    return RootDiskMetrics(total, used, available, percent)
}
