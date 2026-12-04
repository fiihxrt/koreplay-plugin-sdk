package com.github.tvbox.osc.mobile.ext.ssh

import android.content.ContentResolver
import android.content.SharedPreferences
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal const val DIRECTORY_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

internal interface DownloadGrants {
    fun persisted(tree: Uri): Int
    fun take(tree: Uri, flags: Int)
    fun release(tree: Uri, flags: Int)
}

private class SystemDownloadGrants(private val resolver: ContentResolver) : DownloadGrants {
    override fun persisted(tree: Uri): Int {
        val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == tree } ?: return 0
        var flags = 0
        if (permission.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (permission.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return flags
    }
    override fun take(tree: Uri, flags: Int) = resolver.takePersistableUriPermission(tree, flags)
    override fun release(tree: Uri, flags: Int) = resolver.releasePersistableUriPermission(tree, flags)
}

internal data class DownloadLocation(val tree: Uri, val label: String)
internal class DownloadLease(val tree: Uri) {
    internal var released = false
}

internal class DownloadDirectory(
    context: Context,
    private val grants: DownloadGrants = SystemDownloadGrants(context.contentResolver),
    preferencesName: String = "ssh.download-directory",
) {
    private val prefs = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val state = stateFor(prefs)
    val current: StateFlow<DownloadLocation?> get() = state.location

    init {
        io.execute { synchronized(state) { state.location.value = read(); collectUnused() } }
    }

    private fun read(): DownloadLocation? {
        val uri = prefs.getString(TREE, null)?.let(Uri::parse) ?: return null
        return DownloadLocation(uri, prefs.getString(LABEL, null) ?: DocumentsContract.getTreeDocumentId(uri))
    }

    fun refresh() = synchronized(state) { state.location.value = read() }

    fun leaseDefault(): DownloadLease? = synchronized(state) {
        val selected = read()
        state.location.value = selected
        selected?.let { lease(it.tree) }
    }

    private fun lease(tree: Uri): DownloadLease {
        state.users[tree] = (state.users[tree] ?: 0) + 1
        return DownloadLease(tree)
    }

    fun release(lease: DownloadLease) = synchronized(state) {
        if (lease.released) return@synchronized
        lease.released = true
        val count = state.users.getValue(lease.tree) - 1
        if (count == 0) state.users.remove(lease.tree) else state.users[lease.tree] = count
        collectUnused()
    }

    // A persisted permission can outlive a removed folder. Query the actual directory before writing.
    fun describe(tree: Uri): DownloadLocation {
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(tree) || grants.persisted(tree) != DIRECTORY_ACCESS) {
            throw IOException("下载目录的读写授权已失效")
        }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        val label = resolver.query(doc, columns, null, null, null)?.use { c ->
            if (!c.moveToFirst()) throw IOException("下载目录已移动或删除")
            if (c.getString(1) != Document.MIME_TYPE_DIR || (c.getInt(2) and Document.FLAG_DIR_SUPPORTS_CREATE) == 0) {
                throw IOException("所选目录无法创建文件")
            }
            c.getString(0).orEmpty()
        } ?: throw IOException("无法读取下载目录")
        val display = if (tree.authority == "com.android.externalstorage.documents" && ':' in id) {
            val volume = id.substringBefore(':').let { if (it == "primary") "内部存储" else it }
            listOf(volume, id.substringAfter(':')).filter { it.isNotBlank() }.joinToString("/")
        } else label.ifBlank { id }
        return DownloadLocation(tree, display)
    }

    fun choose(tree: Uri, flags: Int, reservations: Int): List<DownloadLease> = synchronized(state) {
        require(reservations >= 0)
        val before = grants.persisted(tree)
        val missing = DIRECTORY_ACCESS and before.inv()
        if (flags and missing != missing) throw IOException("系统未授予下载目录读写权限")
        val key = GRANT + tree
        val owned = prefs.getInt(key, 0)
        if (missing != 0) {
            // Record only the bits this plugin is about to take. A restart can recover an interrupted pick.
            if (!prefs.edit().putInt(key, owned or missing).commit()) throw IOException("无法记录下载目录授权")
        }
        val selected = try {
            if (missing != 0) grants.take(tree, missing)
            describe(tree)
        } catch (e: Exception) {
            collectUnused()
            throw e
        }
        val previous = read()
        if (!prefs.edit().putString(TREE, tree.toString()).putString(LABEL, selected.label).commit()) {
            prefs.edit().putString(TREE, previous?.tree?.toString()).putString(LABEL, previous?.label).commit()
            collectUnused()
            throw IOException("无法保存下载目录")
        }
        val leases = List(reservations) { lease(tree) }
        state.location.value = selected
        collectUnused()
        leases
    }

    private fun collectUnused() {
        val currentUri = prefs.getString(TREE, null)
        for ((key, value) in prefs.all) {
            if (!key.startsWith(GRANT) || value !is Int) continue
            val text = key.removePrefix(GRANT)
            val uri = Uri.parse(text)
            if (text == currentUri || state.users.containsKey(uri)) continue
            try {
                val owned = value and grants.persisted(uri)
                if (owned != 0) grants.release(uri, owned)
                prefs.edit().remove(key).commit()
            } catch (_: Exception) { /* Keep the record for the next cleanup. */ }
        }
    }

    private class State {
        val users = mutableMapOf<Uri, Int>()
        val location = MutableStateFlow<DownloadLocation?>(null)
    }

    companion object {
        private const val TREE = "tree"
        private const val LABEL = "label"
        private const val GRANT = "owned:"
        private var instance: DownloadDirectory? = null
        private val states = WeakHashMap<SharedPreferences, State>()
        @Synchronized private fun stateFor(prefs: SharedPreferences): State = states.getOrPut(prefs) { State() }
        internal val io = Executors.newSingleThreadExecutor { work -> Thread(work, "SSH download directories") }
        @Synchronized fun shared(context: Context): DownloadDirectory = instance ?: DownloadDirectory(context.applicationContext).also { instance = it }
    }
}
