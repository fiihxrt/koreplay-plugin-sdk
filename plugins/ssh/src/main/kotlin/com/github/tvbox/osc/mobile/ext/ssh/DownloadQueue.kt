package com.github.tvbox.osc.mobile.ext.ssh

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class DownloadStatus { WAITING_DIRECTORY, QUEUED, RUNNING, CANCELLING, DONE, CANCELLED, FAILED }

internal data class DownloadItem(
    val id: Long,
    val name: String,
    val status: DownloadStatus,
    val bytes: Long = 0,
    val size: Long = -1,
    val message: String? = null,
    val destination: Uri? = null,
)

// One queue per host session. The factory returns a fresh, unconnected channel on that session.
internal class DownloadQueue(
    context: Context,
    val directory: DownloadDirectory = DownloadDirectory.shared(context),
    private val openChannel: () -> ChannelSftp,
) : Closeable {
    private val resolver = context.contentResolver
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "SSH downloads") }
    private val lock = Any()
    private var closed = false
    private var sequence = 0L
    private val rows = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> get() = rows

    val pickerKey = UUID.randomUUID().toString()
    private val request = MutableStateFlow(false)
    val pickerRequested: StateFlow<Boolean> get() = request
    private var pickerOpen = false
    private val notice = MutableStateFlow<String?>(null)
    val directoryNotice: StateFlow<String?> get() = notice

    private class Task(val id: Long, val file: RemoteFile) {
        @Volatile var cancelled = false
        lateinit var tree: Uri
        var lease: DownloadLease? = null
        var channel: ChannelSftp? = null
        var document: Closeable? = null
        fun checkActive() { if (cancelled) throw CancellationException() }
    }
    private val tasks = mutableMapOf<Long, Task>()
    private class DirectoryUnavailable(cause: Exception) : IOException(cause.localizedMessage ?: "下载目录不可用", cause)

    private fun newTask(file: RemoteFile): Task {
        check(!closed) { "下载队列已关闭" }
        require(file.kind == RemoteKind.FILE) { "只能下载普通文件" }
        sequence += 1
        val task = Task(sequence, file)
        tasks[task.id] = task
        rows.value += DownloadItem(task.id, file.name, DownloadStatus.QUEUED, size = file.size)
        return task
    }

    fun requestDownload(file: RemoteFile): Long = synchronized(lock) {
        val task = newTask(file)
        DownloadDirectory.io.execute {
            try {
                val lease = directory.leaseDefault()
                if (lease != null) bind(task, lease.tree, lease)
                else waitForDirectory(task, "请选择下载目录")
            } catch (e: Exception) { waitForDirectory(task, e.localizedMessage ?: "无法读取下载目录") }
        }
        task.id
    }

    // The caller supplies an already granted, single-use destination (e.g. a private test provider).
    fun enqueueTo(file: RemoteFile, tree: Uri): Long = synchronized(lock) {
        val task = newTask(file)
        bind(task, tree, null)
        task.id
    }

    private fun bind(task: Task, tree: Uri, lease: DownloadLease?) {
        synchronized(lock) {
            if (!closed && tasks[task.id] === task && !task.cancelled) {
                task.tree = tree
                task.lease = lease
                change(task.id) { it.copy(status = DownloadStatus.QUEUED, bytes = 0, message = null) }
                worker.execute { transfer(task) }
                return
            }
        }
        if (lease != null) releaseLater(lease)
    }

    private fun releaseLater(lease: DownloadLease) {
        DownloadDirectory.io.execute { runCatching { directory.release(lease) } }
    }

    private fun waitForDirectory(task: Task, reason: String) = synchronized(lock) {
        if (closed || task.cancelled || tasks[task.id] !== task) return@synchronized
        change(task.id) { it.copy(status = DownloadStatus.WAITING_DIRECTORY, bytes = 0, message = reason) }
        notice.value = reason
        if (!pickerOpen) request.value = true
    }

    fun requestDirectoryChange() = synchronized(lock) {
        if (!closed && !pickerOpen) request.value = true
    }

    fun beginPicker(): Boolean = synchronized(lock) {
        if (closed || pickerOpen || !request.value) return false
        request.value = false
        pickerOpen = true
        true
    }

    fun refreshDirectory() {
        DownloadDirectory.io.execute { runCatching { directory.refresh() } }
    }

    fun targetSelected(tree: Uri?, flags: Int = DIRECTORY_ACCESS, error: String? = null) {
        synchronized(lock) {
            if (closed) return
            request.value = false
            if (tree == null) {
                pickerOpen = false
                notice.value = error ?: if (rows.value.any { it.status == DownloadStatus.WAITING_DIRECTORY }) "待下载文件已保留，请重新选择目录" else null
                return
            }
            pickerOpen = true
        }
        val selectedTree = tree ?: return
        DownloadDirectory.io.execute {
            try {
                val pending = synchronized(lock) {
                    if (closed) return@execute
                    rows.value.filter { it.status == DownloadStatus.WAITING_DIRECTORY }.mapNotNull { tasks[it.id] }
                }
                val leases = directory.choose(selectedTree, flags, pending.size)
                for ((index, task) in pending.withIndex()) bind(task, selectedTree, leases[index])
                synchronized(lock) {
                    val waiting = rows.value.any { it.status == DownloadStatus.WAITING_DIRECTORY }
                    if (!waiting) notice.value = null
                    if (waiting && !closed) request.value = true
                    pickerOpen = false
                }
            } catch (e: Exception) {
                synchronized(lock) {
                    notice.value = e.localizedMessage ?: "无法保存目录，请重新选择"
                    pickerOpen = false
                }
            }
        }
    }

    private fun change(id: Long, update: (DownloadItem) -> DownloadItem) {
        rows.value = rows.value.map { if (it.id == id) update(it) else it }
    }

    fun cancel(id: Long) {
        val resources = synchronized(lock) {
            val task = tasks[id] ?: return
            if (task.cancelled) return
            task.cancelled = true
            val queued = rows.value.any { it.id == id && (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.WAITING_DIRECTORY) }
            if (queued) {
                tasks.remove(id)
                task.lease?.let(::releaseLater)
                task.lease = null
            }
            change(id) { it.copy(status = if (queued) DownloadStatus.CANCELLED else DownloadStatus.CANCELLING) }
            task.channel to task.document
        }
        // Closing either provider or SSH I/O may block. Keep this off the UI thread.
        resources.first?.let { channel ->
            Thread({ runCatching { channel.disconnect() } }, "SSH cancel channel").start()
        }
        resources.second?.let { stream ->
            Thread({ runCatching { stream.close() } }, "SSH cancel output").start()
        }
    }

    fun clearFinished() = synchronized(lock) {
        rows.value = rows.value.filter { it.status in activeStatuses }
    }

    override fun close() {
        val ids = synchronized(lock) {
            if (closed) return
            closed = true
            request.value = false
            tasks.keys.toList()
        }
        ids.forEach(::cancel)
        worker.shutdown()
    }

    private fun transfer(task: Task) {
        synchronized(lock) {
            if (task.cancelled) return
            change(task.id) { it.copy(status = DownloadStatus.RUNNING) }
        }
        var created: Uri? = null
        var savedName = task.file.name
        var channel: ChannelSftp? = null
        var failure: Exception? = null
        try {
            if (task.lease != null) {
                try { directory.describe(task.tree) } catch (e: Exception) { throw DirectoryUnavailable(e) }
            }
            task.checkActive()
            val sftp = openChannel()
            channel = sftp
            synchronized(lock) { task.checkActive(); task.channel = sftp }
            sftp.connect(12_000)
            task.checkActive()
            val path = task.file.path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")
            val before = sftp.lstat(path)
            if (!before.isReg || before.size < 0) throw IOException("只能下载普通文件")
            val size = before.size
            progress(task, 0, size)
            sftp.get(path).use { input ->
                task.checkActive()
                val name = safeName(task.file.name)
                val target = createTarget(task, name)
                created = target
                savedName = runCatching {
                    resolver.query(target, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull() ?: name
                task.checkActive()
                val output = resolver.openOutputStream(target, "w") ?: throw IOException("无法写入目标文件")
                try {
                    output.use {
                        synchronized(lock) { task.checkActive(); task.document = output }
                        copy(task, input, output, size)
                    }
                } finally { synchronized(lock) { task.document = null } }
            }
            val after = sftp.lstat(path)
            if (!after.isReg || before.size != after.size || before.mTime != after.mTime) throw IOException("下载期间远程文件已变化，请重试")
            synchronized(lock) {
                task.checkActive()
                tasks.remove(task.id)
                change(task.id) { it.copy(status = DownloadStatus.DONE, message = savedName, destination = created) }
                created = null
            }
        } catch (e: Exception) {
            failure = e
        } finally {
            synchronized(lock) { task.channel = null }
            runCatching { channel?.disconnect() }
            val partial = created
            val retained = partial != null && !runCatching { DocumentsContract.deleteDocument(resolver, partial) }.getOrDefault(false)
            val lease = task.lease
            val lostDirectory = lease != null && failure != null && !task.cancelled &&
                (failure is DirectoryUnavailable || runCatching { directory.describe(lease.tree) }.isFailure)
            synchronized(lock) {
                task.lease = null
                if (lostDirectory && !closed && !task.cancelled) {
                    val reason = if (retained) "原目录不可用，可能留有未完成文件：$savedName。请重新选择目录" else "原下载目录不可用，请重新选择"
                    waitForDirectory(task, reason)
                } else if (tasks.remove(task.id) != null) {
                    val status = if (task.cancelled) DownloadStatus.CANCELLED else DownloadStatus.FAILED
                    val reason = if (task.cancelled) "已取消" else failure?.localizedMessage?.take(160) ?: "下载失败"
                    change(task.id) { it.copy(status = status,
                        message = if (retained) "$reason。目标目录可能留有未完成文件：$savedName" else reason,
                        destination = if (retained) partial else null) }
                }
            }
            if (lease != null) releaseLater(lease)
        }
    }

    private fun createTarget(task: Task, name: String): Uri {
        val tree = task.tree
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(tree)) {
            throw IOException("请选择可写入的目标目录")
        }
        val parentId = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val existingIds = HashSet<String>()
        resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) throw IOException("目标目录仍在加载，请稍后重试")
            while (cursor.moveToNext()) {
                task.checkActive()
                existingIds.add(cursor.getString(0))
            }
        } ?: throw IOException("无法读取目标目录")
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT))
            ?: "application/octet-stream"
        task.checkActive()
        val target = DocumentsContract.createDocument(resolver, parent, mime, name) ?: throw IOException("无法创建目标文件")
        val id = DocumentsContract.getDocumentId(target)
        if (target.authority != tree.authority || id == parentId || id in existingIds) {
            throw IOException("存储服务未返回新文件，请选择其他目录")
        }
        return target
    }

    private fun copy(task: Task, input: InputStream, output: OutputStream, size: Long) {
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        var lastReport = SystemClock.elapsedRealtime()
        while (true) {
            task.checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            if (n > size - bytes) throw IOException("远程文件大小已变化，请重试")
            task.checkActive()
            output.write(buffer, 0, n)
            bytes += n
            val now = SystemClock.elapsedRealtime()
            if (now - lastReport >= 150) {
                progress(task, bytes, size)
                lastReport = now
            }
        }
        if (bytes != size) throw IOException("远程文件传输不完整，请重试")
        output.flush()
        progress(task, bytes, size)
    }

    private fun progress(task: Task, bytes: Long, size: Long) = synchronized(lock) {
        task.checkActive()
        change(task.id) { it.copy(bytes = bytes, size = size) }
    }

    private fun safeName(name: String): String = name.map {
        if (it == '/' || it == '\\' || it.isISOControl()) '_' else it
    }.joinToString("").takeUnless { it.isBlank() || it == "." || it == ".." } ?: "download"

    private companion object {
        val activeStatuses = setOf(DownloadStatus.WAITING_DIRECTORY, DownloadStatus.QUEUED, DownloadStatus.RUNNING, DownloadStatus.CANCELLING)
    }
}
