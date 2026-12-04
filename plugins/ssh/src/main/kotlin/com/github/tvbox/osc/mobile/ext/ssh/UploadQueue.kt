package com.github.tvbox.osc.mobile.ext.ssh

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.Session
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.SftpException
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class UploadStatus { QUEUED, UPLOADING, CANCELLING, PUBLISHING, DONE, CANCELLED, FAILED }

internal data class UploadItem(
    val id: Long, val directory: String, val name: String? = null,
    val status: UploadStatus = UploadStatus.QUEUED, val bytes: Long = 0, val size: Long? = null,
    val message: String? = null,
) {
    val finished get() = status == UploadStatus.DONE || status == UploadStatus.CANCELLED || status == UploadStatus.FAILED
}

/** One queue per session. onPublished runs on the upload worker after the server acknowledges the rename. */
internal class UploadQueue(
    context: Context,
    private val onPublished: (String) -> Unit = {},
    private val openChannel: () -> ChannelSftp,
) : Closeable {
    private val resolver = context.contentResolver
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "SSH uploads") }
    private val lock = Any()
    private val rows = MutableStateFlow<List<UploadItem>>(emptyList())
    val items: StateFlow<List<UploadItem>> get() = rows
    val pickerKey = UUID.randomUUID().toString()
    private var pendingDirectory: String? = null
    private var closed = false
    private var sequence = 0L

    private class Task(val id: Long, val directory: String, val uri: Uri) {
        val signal = CancellationSignal()
        @Volatile var cancelled = false
        var input: InputStream? = null
        var interruptibleChannel: ChannelSftp? = null
        fun checkActive() { if (cancelled) throw CancellationException() }
    }
    private val tasks = mutableMapOf<Long, Task>()

    fun selectSource(remoteDir: String): Boolean = synchronized(lock) {
        if (closed || pendingDirectory != null) return false
        if (!remoteDir.startsWith('/') || '\u0000' in remoteDir) {
            rows.value += UploadItem(++sequence, remoteDir, status = UploadStatus.FAILED, message = "远端目录无效，请刷新文件列表")
            return false
        }
        pendingDirectory = remoteDir
        true
    }

    fun sourceSelected(uri: Uri?, pickerError: String? = null): Unit = synchronized(lock) {
        val directory = pendingDirectory ?: return
        pendingDirectory = null
        if (closed) return
        val id = ++sequence
        if (pickerError != null || uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            val message = pickerError ?: if (uri == null) "已取消选择文件" else "请选择可读取的本地文档"
            val status = if (uri == null && pickerError == null) UploadStatus.CANCELLED else UploadStatus.FAILED
            rows.value += UploadItem(id, directory, status = status, message = message)
            return
        }
        val task = Task(id, directory, uri)
        tasks[id] = task
        rows.value += UploadItem(id, directory)
        worker.execute { transfer(task) }
    }

    // Caller holds lock. Only the worker or cancellation transition may update a row.
    private fun update(id: Long, transform: (UploadItem) -> UploadItem) {
        rows.value = rows.value.map { if (it.id == id) transform(it) else it }
    }

    fun cancel(id: Long) {
        val (task, channel, input) = synchronized(lock) {
            val task = tasks[id] ?: return
            when (rows.value.first { it.id == id }.status) {
                UploadStatus.QUEUED -> {
                    tasks.remove(id)
                    update(id) { it.copy(status = UploadStatus.CANCELLED) }
                    return
                }
                UploadStatus.UPLOADING -> {
                    task.cancelled = true
                    update(id) { it.copy(status = UploadStatus.CANCELLING) }
                }
                else -> return
            }
            Triple(task, task.interruptibleChannel, task.input)
        }
        Thread({
            runCatching { channel?.disconnect() }
            runCatching { task.signal.cancel() }
            runCatching { input?.close() }
        }, "Cancel SSH upload").start()
    }

    fun clearFinished() = synchronized(lock) { rows.value = rows.value.filterNot { it.finished } }

    override fun close() {
        val ids = synchronized(lock) {
            if (closed) return
            closed = true
            pendingDirectory = null
            tasks.keys.toList()
        }
        ids.forEach(::cancel)
        worker.shutdown()
    }

    private fun transfer(task: Task) {
        synchronized(lock) {
            if (task.id !in tasks) return
            update(task.id) { it.copy(status = UploadStatus.UPLOADING) }
        }
        var channel: ChannelSftp? = null
        var session: Session? = null
        var staging: UploadStaging? = null
        var failure: Exception? = null
        var published = false
        var inPut = false
        try {
            val (name, size) = documentInfo(task)
            synchronized(lock) {
                task.checkActive()
                update(task.id) { it.copy(name = name, size = size) }
            }
            val sftp = openChannel()
            channel = sftp
            session = sftp.session
            if (!sftp.isConnected) sftp.connect(12_000)
            task.checkActive()
            if (sftp.serverVersion != 3) throw IOException("此服务器未协商 SFTP v3，无法安全发布文件")
            val stage = UploadStaging(task.directory, name)
            staging = stage
            stage.create(sftp)
            task.checkActive()
            val asset = resolver.openAssetFileDescriptor(task.uri, "r", task.signal) ?: throw IOException("无法读取所选文件")
            asset.use {
                asset.createInputStream().use { input ->
                    synchronized(lock) {
                        task.checkActive()
                        task.input = input
                        task.interruptibleChannel = sftp
                    }
                    inPut = true
                    val count = stage.write(sftp, input, size, task::checkActive) { bytes ->
                        synchronized(lock) {
                            task.checkActive()
                            update(task.id) { it.copy(bytes = bytes) }
                        }
                    }
                    inPut = false
                    synchronized(lock) {
                        task.checkActive()
                        task.input = null
                        task.interruptibleChannel = null
                        update(task.id) { it.copy(bytes = count, status = UploadStatus.PUBLISHING) }
                    }
                }
            }
            stage.publish(sftp)
            published = true
            onPublished(task.directory)
        } catch (e: Exception) {
            failure = e
        } finally {
            synchronized(lock) { task.input = null; task.interruptibleChannel = null }
            val stage = staging
            var residue: String? = null
            if (stage != null && stage.owned) {
                // A cancelled put can leave outstanding replies. Recover only on the original authenticated session.
                val cleaned = !inPut && !task.cancelled && channel?.isConnected == true &&
                    runCatching { stage.remove(channel, published) }.isSuccess
                if (!cleaned) {
                    runCatching { channel?.disconnect() }
                    if (!recover(session, stage, published)) residue = stage.directory
                }
            } else if (stage != null && stage.creationUnconfirmed) residue = stage.directory
            runCatching { channel?.disconnect() }
            synchronized(lock) {
                val status = when {
                    published -> UploadStatus.DONE
                    task.cancelled -> UploadStatus.CANCELLED
                    else -> UploadStatus.FAILED
                }
                val reason = when (status) {
                    UploadStatus.FAILED -> failure?.localizedMessage?.take(200) ?: "上传失败"
                    UploadStatus.CANCELLED -> "已取消上传"
                    UploadStatus.DONE -> if (failure != null) "请手动刷新远端目录" else null
                    else -> null
                }
                val note = if (residue == null) reason else listOfNotNull(reason, "请检查远端暂存目录：$residue").joinToString("\n")
                tasks.remove(task.id)
                update(task.id) { it.copy(status = status, message = note) }
            }
        }
    }

    private fun documentInfo(task: Task): Pair<String, Long?> {
        val fields = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        resolver.query(task.uri, fields, null, null, null, task.signal)?.use { cursor ->
            if (!cursor.moveToFirst()) throw IOException("本地文件已不可用")
            val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val name = if (nameColumn < 0) null else cursor.getString(nameColumn)
            if (name.isNullOrBlank() || name == "." || name == ".." || '/' in name || name.any(Char::isISOControl)) {
                throw IOException("所选文档没有可用的文件名")
            }
            val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
            val size = if (sizeColumn < 0 || cursor.isNull(sizeColumn)) null else cursor.getLong(sizeColumn).takeIf { it >= 0 }
            return name to size
        }
        throw IOException("无法读取本地文件信息")
    }

    private fun recover(session: Session?, stage: UploadStaging, published: Boolean): Boolean {
        if (session?.isConnected != true) return false
        return runCatching {
            val cleanup = session.openChannel("sftp") as ChannelSftp
            try {
                cleanup.connect(8_000)
                stage.remove(cleanup, published)
            } finally { cleanup.disconnect() }
        }.isSuccess
    }
}

// mkdir takes a raw path in JSch. All other path calls below go through JSch's glob parser.
private fun literalUploadPath(path: String) = path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")

private class UploadStaging(parent: String, name: String) {
    private val prefix = parent.trimEnd('/') + "/"
    val directory = prefix + ".ssh-upload-" + UUID.randomUUID()
    private val dir = literalUploadPath(directory)
    private val payload = "$dir/data"
    private val target = literalUploadPath(prefix + name)
    var owned = false
        private set
    var creationUnconfirmed = false
        private set

    fun create(sftp: ChannelSftp) {
        if (targetExists(sftp)) throw IOException("目标目录已有同名文件，无法上传")
        creationUnconfirmed = true
        try {
            sftp.mkdir(directory)
            owned = true
        } catch (e: SftpException) {
            if (sftp.isConnected && e.id != ChannelSftp.SSH_FX_CONNECTION_LOST && e.cause == null) creationUnconfirmed = false
            throw e
        }
        creationUnconfirmed = false
        sftp.chmod(448, dir) // 0700
    }

    private fun targetExists(sftp: ChannelSftp): Boolean = try {
        sftp.lstat(target)
        true
    } catch (e: SftpException) {
        if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e
        false
    }

    fun write(sftp: ChannelSftp, input: InputStream, size: Long?, checkActive: () -> Unit, progress: (Long) -> Unit): Long {
        var count = 0L
        var lastUpdate = System.nanoTime()
        val buffer = ByteArray(64 * 1024)
        sftp.put(payload).use { output ->
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (size != null && n > size - count) throw IOException("本地文件大小已变化，请重新选择")
                checkActive()
                output.write(buffer, 0, n)
                count += n
                val now = System.nanoTime()
                if (count == n.toLong() || now - lastUpdate >= 150_000_000L) {
                    progress(count)
                    lastUpdate = now
                }
            }
        }
        checkActive()
        val attributes = sftp.lstat(payload)
        if ((size != null && count != size) || !attributes.isReg || attributes.size != count) throw IOException("传输长度不符，文件未发布")
        return count
    }

    fun publish(sftp: ChannelSftp) {
        try {
            sftp.renameNoReplace(payload, target)
        } catch (e: SftpException) {
            if (runCatching { targetExists(sftp) }.getOrNull() == true && sftp.isConnected && e.cause == null) {
                throw IOException("目标目录已有同名文件，无法上传", e)
            }
            throw IOException("未收到发布成功确认，请刷新远端目录核对文件", e)
        }
    }

    fun remove(sftp: ChannelSftp, published: Boolean) {
        if (!owned) return
        if (!published) ignoreMissing { sftp.rm(payload) }
        ignoreMissing { sftp.rmdir(dir) }
    }

    private fun ignoreMissing(block: () -> Unit) {
        try { block() } catch (e: SftpException) { if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e }
    }
}
