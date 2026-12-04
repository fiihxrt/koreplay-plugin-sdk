@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.koreplay.devhost

import android.app.Activity
import android.content.*
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.core.app.ActivityOptionsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.ext.ssh.HostStore
import com.github.tvbox.osc.mobile.ext.ssh.PluginEntry
import com.github.tvbox.osc.mobile.ext.ssh.HostProfile
import com.github.tvbox.osc.mobile.ext.ssh.SftpConnection
import com.github.tvbox.osc.mobile.ext.ssh.UnknownServer
import com.github.tvbox.osc.mobile.ext.ssh.UploadPanel
import com.github.tvbox.osc.mobile.ext.ssh.UploadQueue
import com.github.tvbox.osc.mobile.ext.ssh.UploadStatus
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Dedicated writable SFTP fixture A: sshPortA, sshUserA, sshPasswordA; optional sshHost, sshPinA,
 * sshUploadRoot (default: fixture login directory). All remote writes are under a new UUID directory.
 * Only the external picker is intercepted. The file provider, upload queue and SFTP server exchange actual bytes. */
class SshUploadIntegrationTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test @SdkSuppress(minSdkVersion = 29)
    fun uploadBytesRefuseCollisionsAndCancelWithoutPublishing() {
        val args = InstrumentationRegistry.getArguments()
        fun required(key: String): String {
            val value = args.getString(key)
            assumeTrue("缺少 fixture 参数 $key", !value.isNullOrEmpty())
            return requireNotNull(value)
        }
        val port = required("sshPortA").toInt().also { require(it in 1..65535) }
        val profile = HostProfile(UUID.randomUUID().toString(), "upload-fixture", args.getString("sshHost") ?: "127.0.0.1",
            port, required("sshUserA"))
        val secret = required("sshPasswordA")
        val pin = args.getString("sshPinA") ?: SftpConnection().let { probe ->
            try {
                probe.connect(profile, null, secret.toByteArray())
                error("fixture 未请求首次主机指纹确认")
            } catch (unknown: UnknownServer) { unknown.key.fingerprint } finally { probe.close() }
        }
        val connection = SftpConnection()
        Closeable { connection.close() }.use {
            connection.connect(profile, pin, secret.toByteArray())
            val observer = connection.newSftpChannel()
            Closeable { observer.disconnect() }.use {
                observer.connect(12_000)
                val parent = observer.realpath(args.getString("sshUploadRoot") ?: observer.pwd())
                require(parent.startsWith('/'))
                val remote = parent.trimEnd('/') + "/upload-it-${UUID.randomUUID()}"
                observer.mkdir(remote)
                Closeable { removeTree(observer, remote) }.use { exercise(connection, observer, remote, profile, pin, secret) }
            }
        }
    }

    private fun exercise(connection: SftpConnection, observer: ChannelSftp, remote: String, profile: HostProfile, pin: String, secret: String) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val local = Files.createTempDirectory(base.cacheDir.toPath(), "upload-it-").toFile()
        Closeable { check(local.deleteRecursively()) }.use {
            val source = SourceProvider(local)
            val resolver = ContentResolver.wrap(source)
            val context = object : ContextWrapper(base) { override fun getContentResolver() = resolver }
            val notifications = ConcurrentLinkedQueue<String>()
            val queue = UploadQueue(context, onPublished = { notifications.add(it) }) { connection.newSftpChannel() }
            val alternate = "$remote/other"
            observer.mkdir(alternate)
            val bytes = ByteArray(256 * 1024 + 17) { (it * 37 % 251).toByte() }
            val document = source.document("数据 @ [1].bin", bytes)
            val race = source.document("竞态.bin", bytes)
            val cancelled = source.document("取消.bin", bytes)
            val queued = source.document("排队.bin", bytes)
            try {
                app.runOnUiThread { app.activity.setContent { MaterialTheme { UploadPanel(queue) } } }
                fun enqueue(uri: Uri): Long {
                    assertTrue(queue.selectSource(remote))
                    queue.sourceSelected(uri)
                    return queue.items.value.last().id
                }
                fun await(id: Long, expected: UploadStatus) {
                    app.waitUntil("等待上传 $id 结束", 35_000) { queue.items.value.single { it.id == id }.finished }
                    val item = queue.items.value.single { it.id == id }
                    assertEquals(item.message, expected, item.status)
                }
                fun names(path: String) = observer.ls(quote(path)).map { it.filename }.toSet() - setOf(".", "..")
                fun read(name: String) = observer.get(quote("$remote/$name")).use { it.readBytes() }

                val first = enqueue(document)
                await(first, UploadStatus.DONE)
                val saved = queue.items.value.single { it.id == first }
                assertEquals(bytes.size.toLong(), saved.bytes)
                assertEquals(remote, saved.directory)
                assertArrayEquals(bytes, read("数据 @ [1].bin"))
                assertTrue(names(alternate).isEmpty())

                val sentinel = byteArrayOf(0, 42, -1, 10)
                source.replace(document, sentinel)
                await(enqueue(document), UploadStatus.FAILED)
                assertArrayEquals("已有同名文件被改写", bytes, read("数据 @ [1].bin"))

                // The target appears after preflight/PUT, before renameNoReplace. Its bytes must win.
                source.gateNext().use { gate ->
                    val ticket = enqueue(race)
                    gate.awaitRead()
                    observer.put(sentinel.inputStream(), quote("$remote/竞态.bin"))
                    gate.release()
                    await(ticket, UploadStatus.FAILED)
                    assertArrayEquals(sentinel, read("竞态.bin"))
                }
                queue.clearFinished()
                source.gateNext().use { gate ->
                    val active = enqueue(cancelled)
                    gate.awaitRead()
                    val copying = queue.items.value.single { it.id == active }
                    assertEquals(UploadStatus.UPLOADING, copying.status)
                    assertTrue("未记录首个文件块的进度", copying.bytes in 1L until bytes.size.toLong())
                    assertTrue("没有观察到独立暂存目录", names(remote).any { it.startsWith(".ssh-upload-") })
                    val waiting = enqueue(queued)
                    queue.cancel(waiting)
                    await(waiting, UploadStatus.CANCELLED)
                    app.onNodeWithText("取消").performClick()
                    gate.release()
                    await(active, UploadStatus.CANCELLED)
                }
                assertEquals("仅发布成功的上传应触发刷新", listOf(remote), notifications.toList())
                assertEquals(setOf("other", "数据 @ [1].bin", "竞态.bin"), names(remote))
                assertTrue(names(alternate).isEmpty())
                assertArrayEquals(bytes, read("数据 @ [1].bin"))
            } finally {
                source.releaseGates()
                queue.close()
                app.waitUntil("等待上传清理结束", 35_000) { queue.items.value.all { it.finished } }
            }
            fileMenuUpload(profile, pin, secret, source, local, remote, alternate, observer, bytes)
        }
    }

    private fun fileMenuUpload(profile: HostProfile, pin: String, secret: String, source: SourceProvider, local: File,
        remote: String, alternate: String, observer: ChannelSftp, bytes: ByteArray) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = ContentResolver.wrap(source)
        val fixturePreferences = java.util.concurrent.CopyOnWriteArraySet<String>()
        val fixtureStorage = object : ContextWrapper(base.applicationContext) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver() = resolver
            override fun getNoBackupFilesDir() = local
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val scoped = "upload-ui-${profile.id}-$name"
                fixturePreferences.add(scoped)
                return base.getSharedPreferences(scoped, MODE_PRIVATE)
            }
        }
        // PluginEntry locates its Activity by walking baseContext. Keep window services and the
        // ViewModel owner on the actual Activity; only the workspace's application storage is isolated.
        val uiContext = object : ContextWrapper(app.activity) {
            override fun getApplicationContext(): Context = fixtureStorage
        }
        val picker = Picker(uiContext)
        val registry = ExtensionRegistry().also { PluginEntry().register(it) }
        val name = "菜单上传.bin"
        val uri = source.document(name, bytes)
        fun waitFor(matcher: SemanticsMatcher) {
            app.waitUntil(matcher.description, 35_000) { app.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        }
        fun click(label: String) {
            val matcher = hasText(label) and hasClickAction()
            waitFor(matcher)
            val node = app.onNode(matcher)
            if (app.onAllNodes(matcher and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) {
                node.performScrollTo()
            }
            node.performClick()
        }
        fun enter(name: String, path: String) {
            val row = hasText(name) and hasClickAction()
            app.onNode(hasScrollToIndexAction()).performScrollToNode(row)
            app.onNode(row).performClick()
            waitFor(hasText(path))
        }
        try {
            HostStore(fixtureStorage).apply {
                save(profile)
                assertTrue(trustFirst(profile.host, profile.port, pin))
            }
            // Mount the registered workspace, including its own file menu, picker and per-tab queue.
            app.runOnUiThread {
                app.activity.setContent {
                    CompositionLocalProvider(LocalContext provides uiContext, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme { HostNavigation(registry, null) {} }
                    }
                }
            }
            click("设置")
            click("SSH 管理")
            click(profile.name)
            val connectHost = hasText("连接主机") and hasClickAction() and isEnabled()
            waitFor(connectHost)
            app.onNode(connectHost).performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            val inDialog = hasAnyAncestor(isDialog())
            val loginTitle = hasText("连接到 ${profile.name}") and inDialog
            val storageError = hasText("主机资料") and inDialog
            app.waitUntil("等待 fixture 主机的连接密码弹窗", 35_000) {
                app.onAllNodes(loginTitle).fetchSemanticsNodes().isNotEmpty() ||
                    app.onAllNodes(storageError).fetchSemanticsNodes().isNotEmpty()
            }
            app.onNode(storageError).assertDoesNotExist()
            app.onNode(loginTitle).assertExists()
            // The dialog has exactly one editable field. Its Material label can be a separate node.
            val password = hasSetTextAction() and inDialog
            waitFor(password)
            app.onNode(password).performTextReplacement(secret)
            val submit = hasText("连接") and hasClickAction() and isEnabled() and inDialog
            waitFor(submit)
            app.onNode(submit).performClick()
            var current = observer.pwd().trimEnd('/').ifEmpty { "/" }
            waitFor(hasText(current))
            while (current != "/" && !remote.startsWith("$current/")) {
                app.onNodeWithContentDescription("上一级").performClick()
                current = current.substringBeforeLast('/').ifEmpty { "/" }
                waitFor(hasText(current))
            }
            for (part in remote.removePrefix(current).trim('/').split('/').filter { it.isNotEmpty() }) {
                current = current.trimEnd('/') + "/" + part
                enter(part, current)
            }
            enter("other", alternate)
            app.onNodeWithContentDescription("文件操作").performClick()
            click("上传文件")
            // Delay the external result while the real file page changes directory.
            app.onNodeWithContentDescription("上一级").performClick()
            waitFor(hasText(remote))
            app.runOnIdle { picker.deliver(uri) }
            val transfers = hasText("传输 (1)") and hasClickAction()
            waitFor(transfers)
            app.onNode(transfers).performClick()
            waitFor(hasText("已上传"))
            app.onNodeWithText("目标目录：$alternate").assertExists()
            assertArrayEquals(bytes, observer.get(quote("$alternate/$name")).use { it.readBytes() })
            assertFalse("上传发生在 picker 返回时所在的目录", observer.ls(quote(remote)).any { it.filename == name })
            click("文件")
            waitFor(hasText(remote))
            enter("other", alternate)
            waitFor(hasText(name) and hasClickAction())
            observer.rm(quote("$alternate/$name"))
        } finally {
            try {
                app.activityRule.scenario.close() // Also clears the Activity-owned SSH workspace and session.
            } finally {
                fixturePreferences.forEach { base.deleteSharedPreferences(it) }
            }
        }
    }

    private class Picker(private val context: Context) : ActivityResultRegistryOwner {
        private var request: Int? = null
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                val intent = contract.createIntent(context, input)
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                check(request == null)
                request = requestCode
            }
        }
        fun deliver(uri: Uri) {
            val code = requireNotNull(request)
            request = null
            assertTrue(activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri)))
        }
    }

    private class Gate : Closeable {
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        fun awaitRead() = assertTrue("上传未开始读取第二个文件块", reading.await(30, TimeUnit.SECONDS))
        fun release() = resume.countDown()
        override fun close() = release()
    }

    private class SourceProvider(private val directory: File) : ContentProvider() {
        private val authority = "upload.fixture.${UUID.randomUUID()}"
        private val pending = AtomicReference<Gate?>()
        private val active = AtomicReference<Gate?>()
        private val names = java.util.concurrent.ConcurrentHashMap<String, String>()
        fun document(name: String, bytes: ByteArray): Uri {
            val file = File.createTempFile("source-", ".bin", directory)
            names[file.name] = name
            file.writeBytes(bytes)
            return Uri.Builder().scheme("content").authority(authority).appendPath(file.name).build()
        }
        private fun file(uri: Uri): File {
            val id = requireNotNull(uri.lastPathSegment)
            require(uri.authority == authority && names.containsKey(id))
            return File(directory, id)
        }
        fun replace(uri: Uri, bytes: ByteArray) = file(uri).writeBytes(bytes)
        fun gateNext() = Gate().also { check(pending.compareAndSet(null, it)) }
        fun releaseGates() { pending.getAndSet(null)?.release(); active.getAndSet(null)?.release() }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                           sortOrder: String?): MatrixCursor {
            val f = file(uri)
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply { addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) names[f.name] else f.length() }) }
        }
        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            require(mode == "r")
            val pfd = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
            val gate = pending.getAndSet(null) ?: return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            active.set(gate)
            return object : AssetFileDescriptor(pfd, 0, UNKNOWN_LENGTH) {
                override fun createInputStream(): FileInputStream = object : ParcelFileDescriptor.AutoCloseInputStream(pfd) {
                    private var first = true
                    override fun read(b: ByteArray) = read(b, 0, b.size)
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (!first) {
                            gate.reading.countDown()
                            if (!gate.resume.await(30, TimeUnit.SECONDS)) throw IOException("测试未释放上传读取")
                        }
                        first = false
                        return super.read(b, off, len)
                    }
                    override fun close() { gate.release(); super.close() }
                }
            }
        }
        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?) = openAssetFile(uri, "r")
        override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    }

    private fun quote(path: String) = path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")
    // Only called for the fresh run directory and its children. Never traverse symlinks.
    private fun removeTree(sftp: ChannelSftp, dir: String) {
        for (entry in sftp.ls(quote(dir))) {
            val name = entry.filename
            if (name == "." || name == "..") continue
            require(name.isNotEmpty() && '/' !in name && '\u0000' !in name)
            val child = "$dir/$name"
            if (entry.attrs.isDir && !entry.attrs.isLink) removeTree(sftp, child) else sftp.rm(quote(child))
        }
        sftp.rmdir(quote(dir))
    }
}
