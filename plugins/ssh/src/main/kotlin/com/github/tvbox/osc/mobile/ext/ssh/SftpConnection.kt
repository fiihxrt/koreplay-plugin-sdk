package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.HostKey
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.HostKeyRepository
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.JSch
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.File
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.SftpException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

internal fun validEntryName(name: String) = name.isNotBlank() && name != "." && name != ".." &&
    '/' !in name && name.none(Char::isISOControl) && name.toByteArray(Charsets.UTF_8).size <= 255

internal enum class RemoteKind { DIRECTORY, FILE, LINK, OTHER }
internal data class RemoteFile(val name: String, val path: String, val kind: RemoteKind, val size: Long, val modified: Long)
internal data class RemoteListing(val path: String, val files: List<RemoteFile>)
internal data class TextDocument(val path: String, val text: String, val digest: String, val bom: Boolean = false, val crlf: Boolean = false)
internal data class ServerKey(val algorithm: String, val fingerprint: String)
internal class UnknownServer(val key: ServerKey) : IOException()
internal class ChangedServer(val actual: ServerKey, val expected: String) : IOException()

private const val TEXT_LIMIT = 512 * 1024L
private const val MEDIA_LIMIT = 128 * 1024 * 1024L
private val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "m4v", "ts", "m2ts", "avi", "flv", "mpeg", "mpg", "wmv", "3gp")
internal fun isRemoteVideo(name: String) = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in videoExtensions
private fun fingerprint(bytes: ByteArray): String = "SHA256:" + Base64.encodeToString(
    MessageDigest.getInstance("SHA-256").digest(bytes), Base64.NO_WRAP or Base64.NO_PADDING)

// JSch checks the negotiated server key here before it requests a password. An unknown
// key stops the handshake; approval always starts a new, pinned handshake.
private class PinnedKeys(val expected: String?) : HostKeyRepository {
    var seen: ServerKey? = null
    override fun check(host: String, key: ByteArray): Int {
        val observed = ServerKey(HostKey(host, key).type, fingerprint(key))
        seen = observed
        return when (expected) {
            null -> HostKeyRepository.NOT_INCLUDED
            observed.fingerprint -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }
    override fun getKnownHostsRepositoryID() = "SSH 管理"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    override fun add(key: HostKey, user: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
}

internal class SftpConnection {
    @Volatile private var session: Session? = null
    @Volatile private var closed = false
    private lateinit var channel: ChannelSftp
    val connected: Boolean get() = !closed && session?.isConnected == true && ::channel.isInitialized && channel.isConnected

    fun activeSession(): Session = session?.takeIf { connected } ?: throw IOException("SSH 会话已断开")

    fun newSftpChannel(): ChannelSftp = activeSession().openChannel("sftp") as ChannelSftp

    fun connect(profile: HostProfile, pin: String?, password: ByteArray): RemoteListing {
        val keys = PinnedKeys(pin)
        val ssh = JSch().apply { setHostKeyRepository(keys) }
        val current = ssh.getSession(profile.user, sshHost(profile.host), profile.port)
        session = current
        try {
            if (closed) throw IOException("连接已取消")
            current.setConfig("StrictHostKeyChecking", "yes")
            current.setConfig("PreferredAuthentications", "password")
            current.setPassword(password)
            current.setServerAliveInterval(20_000)
            current.setServerAliveCountMax(3)
            current.connect(12_000)
            if (closed) throw IOException("连接已取消")
            channel = current.openChannel("sftp") as ChannelSftp
            channel.connect(12_000)
            return list(channel.pwd())
        } catch (e: Exception) {
            current.disconnect()
            val observed = keys.seen
            if (observed != null && observed.fingerprint != pin) {
                if (pin == null) throw UnknownServer(observed)
                throw ChangedServer(observed, pin)
            }
            throw e
        } finally { java.util.Arrays.fill(password, 0.toByte()) }
    }

    fun close() {
        closed = true
        session?.disconnect()
    }

    // JSch accepts glob patterns in several SFTP v3 path arguments. Treat filenames
    // returned by the server literally, including spaces, brackets and asterisks.
    private fun literal(path: String) = path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")

    fun list(path: String): RemoteListing {
        val names = mutableListOf<RemoteFile>()
        channel.ls(literal(path), ChannelSftp.LsEntrySelector { entry ->
            val name = entry.filename
            if (name !in listOf(".", "..") && name.isNotEmpty() && '/' !in name && '\u0000' !in name) {
                if (names.size >= 10000) throw IOException("此目录超过 10,000 项，请打开较小的目录")
                val a = entry.attrs
                val kind = when { a.isLink -> RemoteKind.LINK; a.isDir -> RemoteKind.DIRECTORY; a.isReg -> RemoteKind.FILE; else -> RemoteKind.OTHER }
                names += RemoteFile(name, path.trimEnd('/') + "/" + name, kind, a.size, a.mTime.toLong() and 0xffffffffL)
            }
            ChannelSftp.LsEntrySelector.CONTINUE
        })
        return RemoteListing(path, names.sortedWith(compareBy<RemoteFile> { it.kind != RemoteKind.DIRECTORY }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
    }

    fun makeFile(parent: String, name: String): TextDocument {
        require(validEntryName(name)) { "请输入有效的文件名称" }
        val path = parent.trimEnd('/') + "/" + name
        try { channel.createEmptyExclusive(path) } catch (e: SftpException) { explainFileFailure(path, e) }
        return TextDocument(path, "", fingerprint(ByteArray(0)))
    }

    fun makeDirectory(parent: String, name: String) {
        require(validEntryName(name)) { "请输入有效的目录名称" }
        val path = parent.trimEnd('/') + "/" + name
        // JSch mkdir accepts a raw path. Rename and lstat take escaped paths.
        try { channel.mkdir(path) } catch (e: SftpException) { explainFileFailure(path, e) }
    }

    fun rename(file: RemoteFile, name: String) {
        require(validEntryName(name)) { "请输入有效的名称" }
        require(name != file.name) { "名称没有变化" }
        val target = file.path.substringBeforeLast('/') + "/" + name
        try { channel.renameNoReplace(literal(file.path), literal(target)) }
        catch (e: SftpException) { explainFileFailure(target, e) }
    }

    private fun explainFileFailure(target: String, cause: SftpException): Nothing {
        val exists = try { channel.lstat(literal(target)); true } catch (_: SftpException) { false }
        val message = when {
            exists -> "此目录已有同名项目，请换一个名称"
            cause.id == ChannelSftp.SSH_FX_PERMISSION_DENIED -> "当前账号没有修改此目录的权限"
            else -> "远端操作失败，请刷新目录并检查权限"
        }
        throw IOException(message, cause)
    }

    private fun readBytes(path: String): ByteArray {
        val file = channel.lstat(literal(path))
        if (!file.isReg || file.size > TEXT_LIMIT) throw IOException("文本编辑支持 512 KiB 以内的普通文件")
        val output = ByteArrayOutputStream()
        channel.get(literal(path)).use { copy(it, output, TEXT_LIMIT) }
        return output.toByteArray()
    }

    fun readText(path: String): TextDocument {
        val bytes = readBytes(path)
        val decoded = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: java.nio.charset.CharacterCodingException) { throw IOException("此文件不是 UTF-8 文本") }
        if (decoded.any { it < ' ' && it !in "\n\t\r" }) throw IOException("此文件含二进制内容，无法作为文本编辑")
        val plain = decoded.removePrefix("\uFEFF")
        val dos = "\r\n" in plain && '\n' !in plain.replace("\r\n", "")
        return TextDocument(path, if (dos) plain.replace("\r\n", "\n") else plain, fingerprint(bytes), decoded.startsWith('\uFEFF'), dos)
    }

    fun save(document: TextDocument, draft: String): TextDocument {
        // Require atomic replacement. Never truncate the live file for an in-place edit.
        if (channel.getExtension("posix-rename@openssh.com") != "1") throw IOException("服务器不支持原子替换，已保留远端原件")
        val text = if (document.crlf) draft.replace("\r\n", "\n").replace("\n", "\r\n") else draft
        val data = ((if (document.bom) "\uFEFF" else "") + text).toByteArray(Charsets.UTF_8)
        if (data.size > TEXT_LIMIT) throw IOException("保存内容超过 512 KiB")
        val target = literal(document.path)
        val attrs = channel.lstat(target)
        if (!attrs.isReg || (attrs.permissions and 0xe00) != 0) throw IOException("只支持编辑无特殊权限的普通文件")
        val staging = document.path.substringBeforeLast('/') + "/.koreplay-edit-" + UUID.randomUUID()
        val temp = literal("$staging/content")
        val dir = literal(staging)
        channel.mkdir(staging)
        try {
            channel.chmod(448, dir)
            channel.put(data.inputStream(), temp)
            val staged = channel.lstat(temp)
            if (staged.getUId() != attrs.getUId() || staged.getGId() != attrs.getGId()) throw IOException("替换会改变文件属主或组，已保留原件")
            channel.chmod(attrs.permissions and 511, temp)
            val latest = channel.lstat(target)
            if (!latest.isReg || latest.getUId() != attrs.getUId() || latest.getGId() != attrs.getGId() || latest.permissions != attrs.permissions ||
                fingerprint(readBytes(document.path)) != document.digest) throw IOException("远端文件已被修改。请保留草稿并重新打开文件")
            channel.rename(temp, target)
        } finally {
            runCatching { channel.rm(temp) }
            runCatching { channel.rmdir(dir) }
        }
        return document.copy(text = draft, digest = fingerprint(data))
    }

    fun cacheVideo(context: Context, file: RemoteFile): String {
        val path = literal(file.path)
        val stat = channel.lstat(path)
        if (!stat.isReg || stat.size !in 1..MEDIA_LIMIT) throw IOException("视频预览支持 128 MiB 以内的普通文件")
        val directory = File(context.cacheDir, "ssh-media")
        val local = synchronized(cacheReservations) {
            directory.mkdirs()
            val now = System.currentTimeMillis()
            directory.listFiles()?.filter { it !in cacheReservations && now - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
            val stored = directory.listFiles()?.filterNot { it in cacheReservations }?.sumOf { it.length() } ?: 0L
            val reserved = cacheReservations.values.fold(0L) { total, size -> total + size }
            if (directory.usableSpace < reserved + stat.size + 8 * 1024 * 1024 || stored + reserved + stat.size > 256 * 1024 * 1024L)
                throw IOException("视频缓存空间不足，请稍后再试或清理应用缓存")
            File.createTempFile("sftp-", "." + file.name.substringAfterLast('.').lowercase(java.util.Locale.ROOT), directory)
                .also { cacheReservations[it] = stat.size }
        }
        try {
            val bytes = channel.get(path).use { input -> local.outputStream().use { out -> copy(input, out, stat.size) } }
            if (bytes != stat.size) throw IOException("视频传输不完整，请重试")
            return Uri.fromFile(local).toString()
        } catch (e: Exception) {
            local.delete()
            throw e
        } finally { synchronized(cacheReservations) { cacheReservations.remove(local) } }
    }

    private companion object {
        // Transfers from different SSH sessions share the application's disk budget.
        val cacheReservations = mutableMapOf<File, Long>()
    }

    private fun copy(input: InputStream, output: OutputStream, limit: Long): Long {
        val buf = ByteArray(32768)
        var total = 0L
        while (true) {
            if (closed) throw IOException("连接已关闭")
            val n = input.read(buf)
            if (n < 0) return total
            total += n
            if (total > limit) throw IOException("传输内容超过文件大小限制")
            output.write(buf, 0, n)
        }
    }
}
