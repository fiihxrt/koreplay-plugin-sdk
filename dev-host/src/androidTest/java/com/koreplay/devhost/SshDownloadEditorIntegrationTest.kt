@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE") // Exercise the plugin implementation from the dev-host test APK.

package com.koreplay.devhost

import android.app.Activity
import android.content.Intent
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.CodeEditor
import com.github.tvbox.osc.mobile.ext.ssh.DownloadQueue
import com.github.tvbox.osc.mobile.ext.ssh.DownloadStatus
import com.github.tvbox.osc.mobile.ext.ssh.HostPreferences
import com.github.tvbox.osc.mobile.ext.ssh.HostProfile
import com.github.tvbox.osc.mobile.ext.ssh.HostStore
import com.github.tvbox.osc.mobile.ext.ssh.RemoteFile
import com.github.tvbox.osc.mobile.ext.ssh.SftpConnection
import com.github.tvbox.osc.mobile.ext.ssh.SshTab
import com.github.tvbox.osc.mobile.ext.ssh.TextDocument
import com.github.tvbox.osc.mobile.ext.ssh.TransferPanel
import com.github.tvbox.osc.mobile.ext.ssh.rememberDownloadTarget
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SshDownloadEditorIntegrationTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    /** Same runner arguments and read-only remote fixtures as SshWorkspaceIntegrationTest. */
    @Test @SdkSuppress(minSdkVersion = 29) // ContentResolver.wrap, for a private SAF destination without a manifest entry.
    fun downloadsMatchBothServersAndCancellationIsScopedToTheOwningTab() {
        val a = endpoint("A")
        val b = endpoint("B")
        require(a.profile.port != b.profile.port) { "sshPortA 和 sshPortB 必须不同" }
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(base.cacheDir.toPath(), "ssh-queue-it-").toFile()
        val target = TargetProvider(directory)
        val resolver = ContentResolver.wrap(target)
        val context = object : ContextWrapper(base) { override fun getContentResolver() = resolver }
        val tabA = SshTab(a.profile, HostStore(TestPreferences()), context)
        val tabB = SshTab(b.profile, HostStore(TestPreferences()), context)
        val qa = tabA.downloads
        val qb = tabB.downloads
        try {
            val expectedA = referenceBytes(a, connect(tabA, a), NOTE)
            val expectedB = referenceBytes(b, connect(tabB, b), VIDEO)
            assertTrue("B 的 MP4 fixture 必须非空", expectedB.isNotEmpty())
            val video: RemoteFile = remoteFile(tabB, VIDEO)
            val note: RemoteFile = remoteFile(tabA, NOTE)

            fun verifyDownload(queue: DownloadQueue, file: RemoteFile, bytes: ByteArray): File {
                val id = enqueue(queue, file, target.tree)
                awaitStatus(queue, id, DownloadStatus.DONE)
                val row = queue.items.value.single { it.id == id }
                assertEquals(file.name, row.name)
                assertEquals(bytes.size.toLong(), row.size)
                assertEquals(row.size, row.bytes)
                return target.file(requireNotNull(row.destination)).also { assertArrayEquals(bytes, it.readBytes()) }
            }
            val savedVideo = verifyDownload(qb, video, expectedB)
            val savedNote = verifyDownload(qa, note, expectedA)
            val originals = setOf(savedNote, savedVideo)

            fun interruptDownload(file: RemoteFile, disconnect: Boolean) {
                val gate = target.pauseNextWrite()
                try {
                    val running = enqueue(qb, file, target.tree)
                    assertTrue("下载未写入目标", gate.started.await(35, TimeUnit.SECONDS))
                    assertEquals(DownloadStatus.RUNNING, qb.items.value.single { it.id == running }.status)
                    val partial = (directory.listFiles()!!.toSet() - originals).single()
                    assertArrayEquals(expectedB.copyOf(1), partial.readBytes())
                    val waiting = enqueue(qb, file, target.tree)
                    assertEquals(DownloadStatus.QUEUED, qb.items.value.single { it.id == waiting }.status)
                    // Browsing must use a different channel even while this tab's transfer is blocked.
                    remoteFile(tabB, "/sample.json")
                    if (disconnect) {
                        // A picker callback can arrive after the tab and both outstanding transfers were closed.
                        qb.requestDirectoryChange()
                        assertTrue(qb.beginPicker())
                        app.runOnIdle { tabB.close() }
                        qb.targetSelected(target.tree)
                        qb.requestDirectoryChange()
                        assertFalse(qb.beginPicker())
                    } else {
                        qb.cancel(waiting)
                        qb.cancel(running)
                    }
                    assertEquals(DownloadStatus.CANCELLING, qb.items.value.single { it.id == running }.status)
                    awaitStatus(qb, waiting, DownloadStatus.CANCELLED)
                    gate.release.countDown()
                    awaitStatus(qb, running, DownloadStatus.CANCELLED)
                    assertEquals(originals, directory.listFiles()!!.toSet())
                    assertArrayEquals(expectedB, savedVideo.readBytes())
                    assertArrayEquals(expectedA, savedNote.readBytes())
                } finally { gate.release.countDown() }
            }
            interruptDownload(video, disconnect = false)
            interruptDownload(video, disconnect = true)
            assertEquals(5, qb.items.value.size) // One completed file, two cancelled pairs, no stale picker row.
            verifyDownload(qa, remoteFile(tabA, NOTE), expectedA)
        } finally {
            app.runOnIdle { tabB.close(); tabA.close() }
            app.waitUntil("等待下载结束后清理本次目录", 35_000) {
                (qa.items.value + qb.items.value).all { it.status in terminal }
            }
            check(directory.deleteRecursively()) { "无法清理本次下载目录" }
        }
    }

    @Test fun editorFindsWrapsReplacesTheSelectedMatchAndRestoresItOnUndo() {
        val needle = "目标"
        val initial = "# 🐈\nfirst=$needle\nsecond=$needle\n"
        val document = TextDocument("/settings.conf", initial, "test-digest")
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                var draft by remember { mutableStateOf(initial) }
                MaterialTheme { CodeEditor(document, draft, false, null, { draft = it }, {}, {}) }
            }
        }
        val editor = app.onNode(hasSetTextAction() and hasContentDescription("文件内容"))
        val save = app.onNode(hasText("保存") and hasClickAction())
        fun assertEditor(text: String, range: TextRange) {
            val config = editor.fetchSemanticsNode().config
            assertEquals(text, config[SemanticsProperties.EditableText].text)
            assertEquals(range, config[SemanticsProperties.TextSelectionRange])
        }
        fun button(label: String) = app.onNodeWithContentDescription(label).performClick()
        fun history(label: String) {
            if (app.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()) button(label)
            else { button("编辑命令"); app.onNodeWithText(label).performClick() }
        }
        val first = TextRange(initial.indexOf(needle), initial.indexOf(needle) + needle.length)
        val last = TextRange(initial.lastIndexOf(needle), initial.lastIndexOf(needle) + needle.length)
        editor.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(0, 0, false)) }
        save.assertIsNotEnabled()
        button("查找")
        val query = app.onNode(hasSetTextAction() and hasContentDescription("查找内容"))
        query.performTextReplacement("missing")
        app.onNodeWithText("无匹配").assertExists()
        query.performTextReplacement(needle)
        assertEditor(initial, first)
        button("下一个"); assertEditor(initial, last)
        button("下一个"); assertEditor(initial, first)
        button("上一个"); assertEditor(initial, last)
        save.assertIsNotEnabled()
        button("关闭查找")
        val replacement = "已修改"
        val edited = initial.replaceRange(last.start, last.end, replacement)
        val caret = TextRange(last.start + replacement.length)
        editor.performSemanticsAction(SemanticsActions.InsertTextAtCursor) { assertTrue(it(AnnotatedString(replacement))) }
        assertEditor(edited, caret)
        save.assertIsEnabled()
        history("撤销"); assertEditor(initial, last)
        save.assertIsNotEnabled()
        history("重做"); assertEditor(edited, caret)
        save.assertIsEnabled()
    }

    private class Endpoint(val profile: HostProfile, val password: String)

    private fun endpoint(side: String): Endpoint {
        val args = InstrumentationRegistry.getArguments()
        fun required(key: String): String {
            val value = args.getString(key)
            assumeTrue("缺少 instrumentation 参数 $key", !value.isNullOrEmpty())
            return requireNotNull(value)
        }
        val port = required("sshPort$side").toIntOrNull()
        require(port != null && port in 1..65535) { "sshPort$side 必须是有效端口" }
        return Endpoint(HostProfile(UUID.randomUUID().toString(), "Queue-$side", args.getString("sshHost") ?: "127.0.0.1",
            port, required("sshUser$side")), required("sshPassword$side"))
    }

    private fun connect(tab: SshTab, endpoint: Endpoint): String {
        app.runOnIdle { tab.connect(endpoint.password.toByteArray()) }
        app.waitUntil("等待 fixture 指纹", 35_000) { !tab.busy }
        val pin = requireNotNull(tab.pendingKey) { "fixture 未进入首次指纹确认" }.fingerprint
        app.runOnIdle { tab.acceptKey() }
        app.waitUntil("等待 fixture 登录", 35_000) { !tab.busy }
        assertTrue("fixture 登录失败", tab.online)
        return pin
    }

    private fun referenceBytes(endpoint: Endpoint, pin: String, path: String): ByteArray {
        val connection = SftpConnection()
        try {
            connection.connect(endpoint.profile, pin, endpoint.password.toByteArray())
            val channel = connection.newSftpChannel()
            try { channel.connect(12_000); return channel.get(path).use { it.readBytes() } }
            finally { channel.disconnect() }
        } finally { connection.close() }
    }

    private fun remoteFile(tab: SshTab, path: String): RemoteFile {
        val parent = path.substringBeforeLast('/').ifEmpty { "/" }
        app.runOnIdle { tab.list(parent) }
        app.waitUntil("等待浏览通道", 35_000) { !tab.busy }
        assertNull("浏览操作失败", tab.error)
        return requireNotNull(tab.listing).files.single { it.path == path }
    }

    private fun enqueue(queue: DownloadQueue, file: RemoteFile, tree: Uri): Long {
        return queue.enqueueTo(file, tree)
    }

    private fun awaitStatus(queue: DownloadQueue, id: Long, expected: DownloadStatus) {
        app.waitUntil("等待下载 $id 进入终态", 35_000) {
            queue.items.value.single { it.id == id }.status in terminal
        }
        val result = queue.items.value.single { it.id == id }
        assertEquals("下载 $id 的终态", expected, result.status)
        if (expected == DownloadStatus.CANCELLED) assertNull(result.destination)
    }

    private class TestPreferences : HostPreferences {
        private val entries = mutableMapOf<String, String>()
        override fun snapshot(): Map<String, *> = entries.toMap()
        override fun commit(changes: Map<String, String?>): Boolean {
            for ((key, value) in changes) if (value == null) entries.remove(key) else entries[key] = value
            return true
        }
    }

    internal class Gate {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    /** An in-process SAF endpoint. The queue writes real file descriptors and only sees content URIs. */
    internal class TargetProvider(private val directory: File) : ContentProvider() {
        val tree: Uri = DocumentsContract.buildTreeDocumentUri("com.koreplay.devhost.test.queue", "root")
        private val pendingGate = AtomicReference<Gate?>()
        private val names = ConcurrentHashMap<String, String>()
        private val parents = ConcurrentHashMap<String, Uri>()
        val alternate: Uri = DocumentsContract.buildTreeDocumentUri(tree.authority!!, "alternate")
        private fun rootOf(uri: Uri): Uri = DocumentsContract.buildTreeDocumentUri(tree.authority!!, DocumentsContract.getTreeDocumentId(uri))
        fun pauseNextWrite() = Gate().also { check(pendingGate.compareAndSet(null, it)) }
        fun file(uri: Uri): File {
            require(uri.authority == tree.authority)
            val id = DocumentsContract.getDocumentId(uri)
            require(parents[id] == rootOf(uri))
            return File(directory, id)
        }

        override fun onCreate() = true
        @Suppress("DEPRECATION")
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            val input = requireNotNull(extras)
            val uri = requireNotNull(input.getParcelable<Uri>("uri"))
            return when (method) {
                "android:createDocument" -> {
                    val root = rootOf(uri)
                    require((root == tree || root == alternate) && uri == DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root)))
                    val name = requireNotNull(input.getString(Document.COLUMN_DISPLAY_NAME))
                    val id = File.createTempFile("document-", null, directory).name
                    names[id] = name
                    parents[id] = root
                    Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(root, id)) }
                }
                "android:deleteDocument" -> {
                    val target = file(uri)
                    check(target.delete())
                    names.remove(target.name)
                    parents.remove(target.name)
                    Bundle.EMPTY
                }
                else -> throw UnsupportedOperationException(method)
            }
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                           sortOrder: String?): MatrixCursor {
            val columns = requireNotNull(projection)
            val root = rootOf(uri)
            require(root == tree || root == alternate)
            val rootId = DocumentsContract.getTreeDocumentId(root)
            val ids = when (uri) {
                DocumentsContract.buildChildDocumentsUriUsingTree(root, rootId) -> parents.filterValues { it == root }.keys.toList()
                DocumentsContract.buildDocumentUriUsingTree(root, rootId) -> listOf(rootId)
                else -> listOf(file(uri).name)
            }
            return MatrixCursor(columns).apply {
                for (id in ids) addRow(columns.map { column -> when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> if (id == rootId) rootId else names.getValue(id)
                    Document.COLUMN_MIME_TYPE -> if (id == rootId) Document.MIME_TYPE_DIR else "application/octet-stream"
                    Document.COLUMN_FLAGS -> if (id == rootId) Document.FLAG_DIR_SUPPORTS_CREATE else 0
                    else -> throw UnsupportedOperationException(column)
                } })
            }
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            require(mode == "w")
            val pfd = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
            val gate = pendingGate.getAndSet(null) ?: return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            return object : AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH) {
                override fun createOutputStream(): FileOutputStream = object : ParcelFileDescriptor.AutoCloseOutputStream(pfd) {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        if (length == 0 || gate.started.count == 0L) { super.write(bytes, offset, length); return }
                        super.write(bytes, offset, 1)
                        gate.started.countDown()
                        if (!gate.release.await(60, TimeUnit.SECONDS)) throw IOException("测试未释放下载写入")
                        if (length > 1) super.write(bytes, offset + 1, length - 1)
                    }
                }
            }
        }
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            throw UnsupportedOperationException()
    }

    private companion object {
        const val NOTE = "/dir/sub/笔记.txt"
        const val VIDEO = "/测试视频.mp4"
        val terminal = setOf<DownloadStatus>(DownloadStatus.DONE, DownloadStatus.CANCELLED, DownloadStatus.FAILED)
    }
}
