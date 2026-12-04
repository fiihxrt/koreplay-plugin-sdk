@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.koreplay.devhost

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.DIRECTORY_ACCESS
import com.github.tvbox.osc.mobile.ext.ssh.DownloadDirectory
import com.github.tvbox.osc.mobile.ext.ssh.DownloadQueue
import com.github.tvbox.osc.mobile.ext.ssh.DownloadStatus
import com.github.tvbox.osc.mobile.ext.ssh.RemoteFile
import com.github.tvbox.osc.mobile.ext.ssh.RemoteKind
import com.github.tvbox.osc.mobile.ext.ssh.TransferPanel
import com.github.tvbox.osc.mobile.ext.ssh.rememberDownloadTarget
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.SftpATTRS
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Run only on the selected emulator with adb -s SERIAL shell am instrument -w -e class
 * com.koreplay.devhost.SshSystemPickerIntegrationTest com.koreplay.pluginstudio.test/androidx.test.runner.AndroidJUnitRunner. */
@SdkSuppress(minSdkVersion = 31) // UiAutomation.executeShellCommandRw on the Android 12 MuMu target.
class SshSystemPickerIntegrationTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val automation get() = instrumentation.uiAutomation
    private val runId = UUID.randomUUID().toString()
    private val root = "ssh-picker-$runId"
    private val preferences = "ssh.system-picker-test.$runId"
    private val first = "First-$runId"
    private val second = "Second-$runId"
    private fun documentId(folder: String) = "primary:$root/$folder"
    private fun tree(folder: String): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, documentId(folder))
    private val samples = (1..4).associate { "sample-$it.txt" to "$runId\n本地样本 $it\n".toByteArray() }
    private val send = AtomicReference<(RemoteFile) -> Unit>()
    private val allowedDestination = AtomicReference<Uri>()
    private val launches = CopyOnWriteArrayList<Intent>()
    private val nextFolder = AtomicReference<String?>()

    // Only the initial navigation hint is changed. DocumentsUI supplies the result URI and grant flags
    // to the production ActivityResult callback. An unplanned picker is counted and cancelled.
    private val monitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_OPEN_DOCUMENT_TREE) return null
            launches.add(Intent(intent))
            val folder = nextFolder.getAndSet(null) ?: return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(AUTHORITY, documentId(folder)))
            return null
        }
    }

    @Test fun realTreeGrantSurvivesReopenAndChangingDirectoryRedirectsOnlySubsequentDownloads() {
        val parent = "/sdcard/$root"
        shellOk("mkdir $parent") // Exclusive creation; only a directory created by this invocation may be cleaned up.
        var queue: DownloadQueue? = null
        instrumentation.addMonitor(monitor)
        try {
            shellOk("mkdir $parent/$first $parent/$second")
            assertEquals(0, grantFlags(tree(first)))
            assertEquals(0, grantFlags(tree(second)))
            val initial: DownloadQueue = openTransfers()
            queue = initial
            nextFolder.set(first)
            submit(1, first)
            approveInDocumentsUi(first, 1, initial)
            completed(initial, 1, first)
            assertEquals(1, launches.size)
            assertTrue(!launches[0].hasExtra(DocumentsContract.EXTRA_INITIAL_URI))

            submit(2, first)
            completed(initial, 2, first)
            assertEquals("Second download reopened DocumentsUI", 1, launches.size)

            initial.close()
            app.activityRule.scenario.recreate()
            val reopened: DownloadQueue = openTransfers()
            queue = reopened
            await("saved directory on reopening") { reopened.directory.current.value?.tree == tree(first) }
            submit(3, first)
            completed(reopened, 3, first)
            assertEquals("Reopened transfers asked for the directory again", 1, launches.size)

            nextFolder.set(second)
            app.onNodeWithText("修改目录").performClick()
            approveInDocumentsUi(second, 2, reopened)
            await("new default directory") { reopened.directory.current.value?.tree == tree(second) }
            assertEquals(2, launches.size)
            @Suppress("DEPRECATION")
            val previous = launches[1].getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
            assertEquals(tree(first), previous)
            submit(4, second)
            completed(reopened, 4, second)
            assertEquals(2, launches.size)
            await("release of the old directory grant") { grantFlags(tree(first)) == 0 }
            assertEquals(listOf("sample-1.txt", "sample-2.txt", "sample-3.txt"), shell("ls -1 $parent/$first").lines().sorted())
            assertEquals("sample-4.txt", shell("ls -1 $parent/$second"))
        } finally {
            instrumentation.removeMonitor(monitor)
            try {
                // Lifetime and cancellation apply only to this test's queue.
                queue?.let { owned ->
                    owned.close()
                    await("test transfers to stop") { owned.items.value.all { it.status in terminal } }
                }
                DownloadDirectory.io.submit {}.get(10, TimeUnit.SECONDS)
            } finally {
                try {
                    for (folder in listOf(first, second)) {
                        val uri = tree(folder)
                        val flags = grantFlags(uri)
                        if (flags != 0) resolver.releasePersistableUriPermission(uri, flags)
                    }
                } finally {
                    context.deleteSharedPreferences(preferences)
                    // rmdir deliberately fails if any file other than our four samples exists.
                    for (folder in listOf(first, second)) {
                        val path = "$parent/$folder"
                        val files = samples.keys.joinToString(" ") { "$path/$it" }
                        shellOk("if [ -d $path ]; then rm -f $files && rmdir $path; fi")
                    }
                    shellOk("rmdir $parent")
                }
            }
        }
    }

    private fun openTransfers(): DownloadQueue {
        val directory = DownloadDirectory(context, preferencesName = preferences)
        val queue = DownloadQueue(context, directory) {
            check(directory.current.value?.tree == allowedDestination.get()) { "Refusing to write outside the expected test folder" }
            object : ChannelSftp() {
                override fun connect(timeout: Int) = Unit
                override fun disconnect() = Unit
                private fun bytes(path: String) = samples.getValue(path.removePrefix("/"))
                override fun get(path: String) = bytes(path).inputStream()
                override fun lstat(path: String) = object : SftpATTRS() {
                    init { setSIZE(bytes(path).size.toLong()) }
                    override fun isReg() = true
                }
            }
        }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    val download = rememberDownloadTarget(queue)
                    SideEffect { send.set(download) }
                    TransferPanel(queue)
                }
            }
        }
        app.waitForIdle()
        return queue
    }

    private fun submit(index: Int, folder: String) {
        val name = "sample-$index.txt"
        allowedDestination.set(tree(folder))
        app.runOnIdle { send.get().invoke(RemoteFile(name, "/$name", RemoteKind.FILE, samples.getValue(name).size.toLong(), 0)) }
    }

    private fun completed(queue: DownloadQueue, index: Int, folder: String) {
        val name = "sample-$index.txt"
        await("$name download") {
            check(launches.size <= (if (folder == first) 1 else 2)) { "Unexpected system directory picker for $name" }
            queue.items.value.any { it.name == name && it.status in terminal }
        }
        val item = queue.items.value.single { it.name == name }
        assertEquals(item.message, DownloadStatus.DONE, item.status)
        assertEquals(DIRECTORY_ACCESS, grantFlags(tree(folder)))
        val uri = requireNotNull(item.destination) { "Download returned no destination" }
        assertEquals(AUTHORITY, uri.authority)
        assertEquals("${documentId(folder)}/$name", DocumentsContract.getDocumentId(uri))
        val written = resolver.openInputStream(uri)!!.use { it.readBytes() }
        assertArrayEquals(samples.getValue(name), written)
    }

    private fun grantFlags(uri: Uri): Int {
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return 0
        val read = if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
        val write = if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        return read or write
    }

    private fun approveInDocumentsUi(folder: String, expectedLaunch: Int, queue: DownloadQueue) {
        // The download worker signals a Compose LaunchedEffect. Advance its test clock before
        // switching to wall-clock polling of the independent DocumentsUI process.
        try {
            app.waitUntil("launch system folder picker", 10_000) { launches.size >= expectedLaunch }
        } catch (e: AssertionError) {
            throw AssertionError("Picker $expectedLaunch: launches=${launches.size}, requested=${queue.pickerRequested.value}, " +
                "notice=${queue.directoryNotice.value}, rows=${queue.items.value.map { it.status }}", e)
        }
        val info = automation.serviceInfo
        val oldFlags = info.flags
        info.flags = oldFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        automation.serviceInfo = info
        var confirmed = false
        try {
            await("DocumentsUI showing the test directory $folder") {
                val window = pickerWindow() ?: return@await false
                // Verify the folder in the path/title, not a similarly named row in the file list.
                val title = window.findAccessibilityNodeInfosByText(folder).any { node ->
                    (node.text?.toString() == folder || node.contentDescription?.toString() == folder) &&
                        generateSequence(node) { it.parent }.any { ancestor ->
                            val id = ancestor.viewIdResourceName.orEmpty().substringAfterLast('/')
                            id.contains("toolbar") || id.contains("breadcrumb") || id == "action_bar" || id == "navigation"
                        }
                }
                title && clickButton(window, listOf("action_menu_select", "button_select"),
                    listOf("Use this folder", "Use folder", "使用此文件夹", "使用此文件夹存储", "使用此資料夾", "选择此文件夹"))
            }
            await("DocumentsUI read/write permission confirmation for $folder") {
                if (grantFlags(tree(folder)) == DIRECTORY_ACCESS) return@await true
                val window = pickerWindow() ?: return@await false
                val dialog = window.findAccessibilityNodeInfosByText(folder).isNotEmpty()
                if (dialog) clickButton(window, listOf("button1"), listOf("Allow", "允许", "允許"))
                false
            }
            confirmed = true
        } catch (e: AssertionError) {
            val packages = automation.windows.mapNotNull { it.root?.packageName?.toString() }.distinct()
            throw AssertionError("${e.message}; accessible window packages=$packages", e)
        } finally {
            if (!confirmed && pickerWindow() != null) automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            info.flags = oldFlags
            automation.serviceInfo = info
        }
    }

    private fun pickerWindow(): AccessibilityNodeInfo? {
        fun isPicker(node: AccessibilityNodeInfo) = node.packageName?.toString()?.endsWith(".documentsui", true) == true
        // MuMu can expose the foreground picker through its window list with no active root.
        return automation.rootInActiveWindow?.takeIf(::isPicker)
            ?: automation.windows.asSequence().mapNotNull { it.root }.firstOrNull(::isPicker)
    }

    private fun clickButton(root: AccessibilityNodeInfo, ids: List<String>, labels: List<String>): Boolean {
        val packages = listOf(root.packageName.toString(), "android")
        val candidates = ids.flatMap { id -> packages.flatMap { pkg -> root.findAccessibilityNodeInfosByViewId("$pkg:id/$id") } } +
            labels.flatMap { label -> root.findAccessibilityNodeInfosByText(label).filter { it.text?.toString().equals(label, true) } }
        for (candidate in candidates) {
            val button = generateSequence(candidate) { it.parent }.firstOrNull { it.isClickable && it.isEnabled && it.isVisibleToUser }
            if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        }
        return false
    }

    private fun await(description: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000L
        while (!ready()) {
            if (SystemClock.elapsedRealtime() >= end) throw AssertionError("Timed out waiting for $description (picker launches: ${launches.size})")
            SystemClock.sleep(80)
        }
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
        .bufferedReader().use { it.readText().trim() }

    private fun shellOk(command: String) {
        val (stdout, stdin) = automation.executeShellCommandRw("sh")
        val output = ParcelFileDescriptor.AutoCloseInputStream(stdout).bufferedReader().use { reader ->
            ParcelFileDescriptor.AutoCloseOutputStream(stdin).bufferedWriter().use { it.write("$command && echo ok\nexit\n") }
            reader.readText().trim()
        }
        assertEquals("Failed isolated directory operation: $command", "ok", output)
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        val terminal = setOf(DownloadStatus.DONE, DownloadStatus.FAILED, DownloadStatus.CANCELLED)
    }
}
