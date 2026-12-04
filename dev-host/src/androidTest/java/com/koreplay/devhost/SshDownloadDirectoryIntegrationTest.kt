@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.koreplay.devhost

import android.app.Activity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.github.tvbox.osc.mobile.ext.ssh.TransferPanel
import com.github.tvbox.osc.mobile.ext.ssh.rememberDownloadTarget
import org.junit.Rule
import java.util.concurrent.atomic.AtomicReference
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.DownloadDirectory
import com.github.tvbox.osc.mobile.ext.ssh.DownloadGrants
import com.github.tvbox.osc.mobile.ext.ssh.DownloadQueue
import com.github.tvbox.osc.mobile.ext.ssh.DownloadStatus
import com.github.tvbox.osc.mobile.ext.ssh.RemoteFile
import com.github.tvbox.osc.mobile.ext.ssh.RemoteKind
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.SftpATTRS
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit

@SdkSuppress(minSdkVersion = 29)
class SshDownloadDirectoryIntegrationTest {
    @Test fun firstPickIsReusedAfterReopenAndAcrossHostsAndQueuedFilesKeepTheirTree() = DirectoryFixture().use { f ->
        val old = f.target.tree
        val new = f.target.alternate
        val first = f.queue("first host")
        val initial = first.requestDownload(f.file)
        f.awaitPicker(first, initial)
        first.targetSelected(old, ACCESS)
        f.verify(first, initial, old, "first host")
        first.close()
        assertEquals(listOf(old), f.grants.taken())

        // A new preference handle to the same file gives this store a fresh process-local state.
        val reopened = f.newDirectory()
        reopened.refresh()
        assertEquals(old, reopened.current.value?.tree)
        val a = f.queue("A bytes", reopened)
        val b = f.queue("B bytes", reopened)
        f.verify(b, b.requestDownload(f.file), old, "B bytes")
        assertFalse(b.pickerRequested.value)
        val gate = f.target.pauseNextWrite()
        try {
            val running = a.requestDownload(f.file)
            assertTrue("first write", gate.started.await(10, TimeUnit.SECONDS))
            val waiting = a.requestDownload(f.file)
            // Submit the change after the previous request on the directory executor; leave the worker blocked.
            DownloadDirectory.io.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(DownloadStatus.QUEUED, a.items.value.single { it.id == waiting }.status)
            b.requestDirectoryChange()
            assertTrue(b.beginPicker())
            b.targetSelected(null)
            assertEquals(old, reopened.current.value?.tree)
            f.verify(b, b.requestDownload(f.file), old, "B bytes")
            assertEquals(listOf(old), f.grants.taken())

            b.requestDirectoryChange()
            assertTrue(b.beginPicker())
            b.targetSelected(new, ACCESS)
            eventually("new default") { reopened.current.value?.tree == new }
            f.verify(b, b.requestDownload(f.file), new, "B bytes")
            assertEquals(ACCESS, f.grants.persisted(old))
            gate.release.countDown()
            f.verify(a, running, old, "A bytes")
            f.verify(a, waiting, old, "A bytes")
            eventually("release the old grant after its final task") { f.grants.persisted(old) == 0 }
            f.verify(a, a.requestDownload(f.file), new, "A bytes")
            assertEquals(listOf(old, new), f.grants.taken())
        } finally { gate.release.countDown() }
    }

    @Test fun revokedDefaultKeepsTheSamePendingDownloadThroughCancelAndReselection() = DirectoryFixture().use { f ->
        val q = f.queue("fixture bytes")
        val old = f.target.tree
        val new = f.target.alternate
        val initial = q.requestDownload(f.file)
        f.awaitPicker(q, initial)
        q.targetSelected(old, ACCESS)
        f.verify(q, initial, old, "fixture bytes")
        f.grants.release(old, ACCESS)
        val pending = q.requestDownload(f.file)
        f.awaitPicker(q, pending)
        q.targetSelected(null)
        assertEquals(DownloadStatus.WAITING_DIRECTORY, q.items.value.single { it.id == pending }.status)
        q.requestDirectoryChange()
        assertTrue(q.beginPicker())
        q.targetSelected(new, ACCESS)
        f.verify(q, pending, new, "fixture bytes")
        assertEquals(listOf(initial, pending), q.items.value.map { it.id })
    }
}

internal const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

internal fun eventually(message: String, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
    while (!predicate()) {
        if (System.nanoTime() >= deadline) throw AssertionError(message)
        Thread.sleep(10)
    }
}

internal class DirectoryFixture : Closeable {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefsName = "ssh-directory-it-${UUID.randomUUID()}"
    private val root = Files.createTempDirectory(base.cacheDir.toPath(), "ssh-directory-it-").toFile()
    val target = SshDownloadEditorIntegrationTest.TargetProvider(root)
    private val resolver = ContentResolver.wrap(target)
    val grants = TestDirectoryGrants()
    val file = RemoteFile("fixture.txt", "/fixture.txt", RemoteKind.FILE, 0, 0)
    private val queues = mutableListOf<DownloadQueue>()
    private val context = object : ContextWrapper(base) { override fun getContentResolver() = resolver }

    fun newDirectory() = run {
        val handle = object : SharedPreferences by base.getSharedPreferences(prefsName, Context.MODE_PRIVATE) {}
        val fresh = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                check(name == prefsName)
                return handle
            }
        }
        DownloadDirectory(fresh, grants, prefsName)
    }

    // The directory tests need repeatable bytes and no network. The separate dual-endpoint test uses real SFTP.
    fun queue(payload: String, directory: DownloadDirectory = newDirectory()) = run {
        val bytes = payload.toByteArray()
        DownloadQueue(context, directory) {
            object : ChannelSftp() {
                override fun connect(timeout: Int) = Unit
                override fun disconnect() = Unit
                override fun lstat(path: String): SftpATTRS {
                    check(path == file.path)
                    return object : SftpATTRS() { override fun isReg() = true }.apply { setSIZE(bytes.size.toLong()) }
                }
                override fun get(path: String): InputStream { check(path == file.path); return bytes.inputStream() }
            }
        }.also(queues::add)
    }

    fun awaitPicker(queue: DownloadQueue, id: Long) {
        eventually("waiting for directory for row $id") {
            queue.pickerRequested.value && queue.items.value.single { it.id == id }.status == DownloadStatus.WAITING_DIRECTORY
        }
        assertTrue(queue.beginPicker())
    }

    fun verify(queue: DownloadQueue, id: Long, tree: Uri, contents: String) {
        eventually("download $id did not finish") {
            when (val state = queue.items.value.single { it.id == id }.status) {
                DownloadStatus.DONE -> true
                DownloadStatus.WAITING_DIRECTORY -> {
                    check(!queue.pickerRequested.value) { "Unexpected directory prompt for $id" }; false
                }
                DownloadStatus.FAILED, DownloadStatus.CANCELLED ->
                    throw AssertionError("download $id entered $state: ${queue.items.value.single { it.id == id }.message}")
                else -> false
            }
        }
        val row = queue.items.value.single { it.id == id }
        val uri = requireNotNull(row.destination)
        assertEquals(tree.authority, uri.authority)
        assertEquals(DocumentsContract.getTreeDocumentId(tree), DocumentsContract.getTreeDocumentId(uri))
        assertArrayEquals(contents.toByteArray(), target.file(uri).readBytes())
    }

    override fun close() {
        queues.forEach { it.close() }
        eventually("queue teardown") { queues.all { q -> q.items.value.all {
            it.status == DownloadStatus.DONE || it.status == DownloadStatus.CANCELLED || it.status == DownloadStatus.FAILED
        } } }
        DownloadDirectory.io.submit {}.get(10, TimeUnit.SECONDS)
        base.deleteSharedPreferences(prefsName)
        check(root.deleteRecursively())
    }
}

internal class TestDirectoryGrants : DownloadGrants {
    private val permissions = mutableMapOf<Uri, Int>()
    private val takes = mutableListOf<Uri>()
    @Synchronized override fun persisted(tree: Uri) = permissions[tree] ?: 0
    @Synchronized override fun take(tree: Uri, flags: Int) { permissions[tree] = persisted(tree) or flags; takes += tree }
    @Synchronized override fun release(tree: Uri, flags: Int) { permissions[tree] = persisted(tree) and flags.inv() }
    @Synchronized fun taken() = takes.toList()
}

@SdkSuppress(minSdkVersion = 29)
class SshDownloadDirectoryPanelTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test
    fun emptyTransferPanelChangesDefaultAndCancelledPickerKeepsItsLabelAndGrant() = DirectoryFixture().use { f ->
        val queue = f.queue("unused")
        val launch = AtomicReference<Pair<Int, Intent>?>()
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                launch.set(requestCode to contract.createIntent(app.activity, input))
            }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MaterialTheme { rememberDownloadTarget(queue); TransferPanel(queue) }
            }
        } }
        @Suppress("DEPRECATION")
        fun pick(previous: Uri?, selected: Uri?) {
            app.onNodeWithText("修改目录").performClick()
            app.waitUntil("启动目录选择器", 10_000) { launch.get() != null }
            val (code, intent) = requireNotNull(launch.getAndSet(null))
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
            assertEquals(previous, intent.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI))
            val flags = ACCESS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            assertEquals(flags, intent.flags and flags)
            app.runOnIdle {
                val data = selected?.let { Intent().setData(it).addFlags(flags) }
                assertTrue(registry.dispatchResult(code, if (data == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data))
            }
            app.waitUntil("传输页显示所选目录", 10_000) { queue.directory.current.value?.tree == (selected ?: previous) }
        }
        app.onNodeWithText("尚未选择").assertExists()
        pick(null, f.target.tree)
        pick(f.target.tree, null)
        app.onNodeWithText("root").assertExists()
        assertEquals(ACCESS, f.grants.persisted(f.target.tree))
        pick(f.target.tree, f.target.alternate)
        app.onNodeWithText("alternate").assertExists()
        assertEquals(listOf(f.target.tree, f.target.alternate), f.grants.taken())
        assertTrue(queue.items.value.isEmpty())
    }
}
