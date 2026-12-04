package com.koreplay.devhost

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.ChannelSftp
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.HostKeyRepository
import com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.JSch
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runners.model.MultipleFailureException
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * AndroidJUnitRunner 参数：sshHost（设备可达的地址，默认 127.0.0.1），以及必填的
 * sshPortA、sshUserA、sshPasswordA、sshPortB、sshUserB、sshPasswordB。缺任何必填项即跳过。
 * 选择不同的、首次连接的专用测试端口。已经信任的地址会使首次信任断言失败，原 pin 保留。
 *
 * 两端提供以 / 为根的测试文件树。A 的 /dir/sub/笔记.txt 是专用于本测试的小 UTF-8 普通文件，
 * 允许 BOM、LF 或 CRLF，账号需有同目录原子替换权限。B 的 /dir/sub、/sample.json（UTF-8）和
 * /测试视频.mp4（小型非空 MP4）可读。运行期间请勿同时修改该笔记。/说明.txt 无需修改。
 * 登录目录可以是根的子目录。设置操作、首次信任、编辑、切换、导航、断开均通过已注册的界面。
 * 独立的 SFTP 连接仅用于 fixture 备份、字节核验和还原，复用界面确认过的 SHA-256 指纹。
 */
class SshWorkspaceIntegrationTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val runId = UUID.randomUUID().toString()
    private val editor = hasSetTextAction() and hasContentDescription("文件内容")
    private val timeout = 35_000L

    @Test fun twoOnlineSessionsKeepTheirDirectoryAndDraft() {
        val args = InstrumentationRegistry.getArguments()
        val host = args.getString("sshHost") ?: "127.0.0.1"
        fun endpoint(side: String): Endpoint {
            fun required(key: String): String {
                val value = args.getString(key)
                assumeTrue("缺少 instrumentation 参数 $key", !value.isNullOrEmpty())
                return requireNotNull(value)
            }
            val port = required("sshPort$side").toIntOrNull()
            require(port != null && port in 1..65535) { "sshPort$side 必须是有效端口" }
            return Endpoint(host, port, required("sshUser$side"), required("sshPassword$side"), "IT-$side-$runId")
        }
        val a = endpoint("A")
        val b = endpoint("B")
        require(a.port != b.port) { "sshPortA 和 sshPortB 必须不同" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("ssh.hosts", Context.MODE_PRIVATE)
        val originalKeys = prefs.all.keys.toSet()
        val pins = mutableMapOf<String, String>()
        val cleanup = mutableListOf<() -> Unit>()
        cleanup += { removeTestSettings(prefs, originalKeys, setOf(a.name, b.name), pins) }

        Closeable {
            // onDestroy closes every remaining plugin session, including a pending login on failure.
            app.activityRule.scenario.close()
            // SshTab.close dispatches transport.disconnect on this short-lived thread.
            Thread.getAllStackTraces().keys.filter { it.name == "SSH disconnect" }.forEach {
                it.join(25_000)
                check(!it.isAlive) { "会话仍在断开，尚未开始还原 fixture" }
            }
            val failures = cleanup.asReversed().mapNotNull { runCatching(it).exceptionOrNull() }
            MultipleFailureException.assertEmpty(failures)
        }.use {
            click(button("设置"))
            click(button("SSH 管理"))
            val pinA = addAndTrust(a, prefs, pins)
            openRoot()
            createAndEditFromFileMenu(a, pinA, cleanup)
            val original = withSftp(a, pinA) { sftp ->
                Note(sftp.get(NOTE).use { it.readBytes() }, sftp.lstat(NOTE).mTime)
            }
            openRoot()
            openEntry("dir", "/dir")
            openEntry("sub", "/dir/sub")
            clickFile("笔记.txt")
            await(hasText(NOTE))
            val initial = original.bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            val crlf = "\r\n" in initial && '\n' !in initial.replace("\r\n", "")
            val plain = if (crlf) initial.replace("\r\n", "\n") else initial
            val draft = "$plain\n会话草稿 · $runId · 雪\n"
            assertDraft(plain)
            app.onNode(editor).performTextReplacement(draft)
            assertDraft(draft)

            click(button("主机库"))
            // The narrow layout remembers the previous profile's inspector when returning to the library.
            if (exists(hasText("主机详情"))) click(hasContentDescription("返回"))
            val pinB = addAndTrust(b, prefs, pins)
            openRoot()
            openEntry("dir", "/dir")
            await(online(a))
            await(online(b))
            click(online(a))
            await(hasText(NOTE))
            assertDraft(draft)
            click(online(b))
            await(hasText("/dir"))
            app.onNode(editor).assertDoesNotExist()
            click(online(a))
            assertDraft(draft)
            withSftp(a, pinA) { sftp -> assertArrayEquals(original.bytes, sftp.get(NOTE).use { it.readBytes() }) }

            // Arm recovery before sending Save, even if the UI assertion after the write fails.
            cleanup += { withSftp(a, pinA) { sftp -> restoreNote(sftp, original) } }
            click(button("保存"))
            await(online(a) and isEnabled())
            await(button("保存") and isNotEnabled())
            val savedText = (if (initial.length != original.bytes.toString(Charsets.UTF_8).length) "\uFEFF" else "") +
                (if (crlf) draft.replace("\n", "\r\n") else draft)
            withSftp(a, pinA) { sftp -> assertArrayEquals(savedText.toByteArray(), sftp.get(NOTE).use { it.readBytes() }) }
            click(hasContentDescription("返回"))
            await(hasText("/dir/sub"))
            clickFile("笔记.txt")
            assertDraft(draft)
            click(hasContentDescription("返回"))
            disconnect(a)
            await(online(b))
            await(hasText("/dir"))
            click(hasContentDescription("上一级"))
            await(hasText("/"))
            val json = withSftp(b, pinB) { sftp -> sftp.get("/sample.json").bufferedReader(Charsets.UTF_8).use { it.readText() } }
            clickFile("sample.json")
            assertDraft(json.removePrefix("\uFEFF").replace("\r\n", "\n"))
            click(hasContentDescription("返回"))

            val cache = File(context.cacheDir, "ssh-media").canonicalFile
            val beforeVideo = cache.listFiles().orEmpty().map { it.name }.toSet()
            val digest = withSftp(b, pinB) { sftp -> sftp.get(VIDEO).use(::sha256) }
            fun ownCopy(file: File): Boolean = file.canonicalFile.parentFile == cache && file.isFile &&
                file.name !in beforeVideo && file.name.startsWith("sftp-") && file.extension == "mp4" &&
                file.inputStream().use(::sha256) == digest
            cleanup += {
                val copies = cache.listFiles().orEmpty().filter(::ownCopy)
                check(copies.size <= 1) { "有多个相同的新增缓存，无法确认本次文件" }
                copies.forEach { check(it.delete()) { "无法清理测试视频缓存" } }
            }
            val title = VIDEO.removePrefix("/")
            clickFile(title)
            await(hasText("简介"))
            await(hasText(title))
            val prefix = "站源：push_fallback\n影片 ID：$title\$"
            val route = texts(hasText(prefix, substring = true)).single { it.startsWith(prefix) }
            val uri = Uri.parse(route.removePrefix(prefix))
            assertEquals("file", uri.scheme)
            assertTrue("导航应携带本次下载的完整视频", ownCopy(File(requireNotNull(uri.path))))
            click(button("返回"))
            await(online(b))
            await(hasText("/"))
            disconnect(b)
            val libraryTitle = hasText("主机库") and !hasClickAction()
            val detailTitle = hasText("主机详情")
            await(libraryTitle or detailTitle)
            app.onNode(button("主机库")).assertDoesNotExist()
            if (exists(detailTitle)) click(hasContentDescription("返回"))
            await(libraryTitle)
        }
    }

    private fun addAndTrust(endpoint: Endpoint, prefs: SharedPreferences, pins: MutableMap<String, String>): String {
        click(button("添加主机"))
        for ((label, value) in listOf("主机名称" to endpoint.name, "主机地址" to endpoint.host,
            "端口" to endpoint.port.toString(), "用户名" to endpoint.user)) {
            field(label).performTextReplacement(value)
        }
        click(button("保存"))
        click(button("连接主机"))
        await(hasText("连接到 ${endpoint.name}"))
        field("密码").performTextReplacement(endpoint.password)
        click(button("连接"))
        app.waitUntil(timeout) { exists(hasText("核对服务器指纹")) || exists(online(endpoint)) ||
            exists(hasText("主机指纹已变更")) || exists(button("重新连接")) }
        assertTrue("${endpoint.name} 需要可首次信任的测试端口 ${endpoint.port}", exists(hasText("核对服务器指纹")))
        await(hasText("首次连接 ${endpoint.host}:${endpoint.port}。", substring = true))
        val fingerprint = texts(hasText("SHA256:", substring = true)).single { it.matches(Regex("SHA256:[A-Za-z0-9+/]{43}")) }
        val before = prefs.all.keys.toSet()
        // Trust is committed synchronously by this button. Record the exact newly inserted key even on failure.
        try {
            click(button("信任并连接"))
        } finally {
            val inserted = prefs.all.filter { (key, value) -> key !in before && key.startsWith("fingerprint/${endpoint.port}/") && value == fingerprint }
            if (inserted.size == 1) pins[inserted.keys.single()] = fingerprint
        }
        check(fingerprint in pins.values && pins.keys.any { it.startsWith("fingerprint/${endpoint.port}/") }) { "未找到本次新增的端点指纹" }
        await(online(endpoint))
        await(hasContentDescription("文件操作"))
        return fingerprint
    }

    private fun disconnect(endpoint: Endpoint) {
        click(hasContentDescription("文件操作"))
        click(button("断开连接"))
        await(hasText("将关闭 ${endpoint.name} 的会话。其他主机会继续连接。"))
        click(button("断开"))
        app.waitUntil(timeout) { !exists(hasText(endpoint.name) and hasContentDescription("在线")) }
        // A closed tab must disappear, including the offline or busy variants.
        for (state in listOf("在线", "离线", "处理中", "待确认")) {
            app.onNode(hasText(endpoint.name) and hasContentDescription(state)).assertDoesNotExist()
        }
    }

    private fun createAndEditFromFileMenu(endpoint: Endpoint, pin: String, cleanup: MutableList<() -> Unit>) {
        val folder = "studio-ui-$runId"
        val file = "说明 新.txt"
        val path = "/$folder/$file"
        val content = "新建文件经编辑器写回\n"
        fun create(command: String, name: String) {
            click(hasContentDescription("文件操作"))
            click(button(command))
            field("名称").performTextReplacement(name)
            click(button("创建") and isEnabled())
        }
        // Reserve cleanup only for our generated directory and named file.
        withSftp(endpoint, pin) { assertFalse(it.ls("/").any { entry -> entry.filename == folder }) }
        cleanup += {
            withSftp(endpoint, pin) { channel ->
                if (channel.ls("/").any { it.filename == folder }) {
                    if (channel.ls("/$folder").any { it.filename == file }) channel.rm(path)
                    channel.rmdir("/$folder")
                }
            }
        }
        create("新建目录", folder)
        app.waitUntil("等待目录创建", timeout) { !exists(isDialog()) }
        openEntry(folder, "/$folder")
        create("新建文件", file)
        assertDraft("")
        app.onNode(editor).performTextReplacement(content)
        click(button("保存") and isEnabled())
        await(button("保存") and isNotEnabled())
        withSftp(endpoint, pin) { assertArrayEquals(content.toByteArray(), it.get(path).use { input -> input.readBytes() }) }
        click(hasContentDescription("返回"))
        await(button(file))
        click(hasContentDescription("上一级"))
        await(hasText("/"))
    }

    private fun openRoot() {
        val up = hasContentDescription("上一级")
        while (!exists(hasText("/"))) {
            val path = texts(SemanticsMatcher("绝对目录路径") { node ->
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text.startsWith('/') }
            }).single { it.startsWith('/') }
            click(up and isEnabled())
            await(hasText(path.substringBeforeLast('/').ifEmpty { "/" }))
        }
    }

    private fun openEntry(name: String, path: String) { clickFile(name); await(hasText(path)) }

    private fun clickFile(name: String) {
        val row = button(name)
        app.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        click(row and isEnabled())
    }

    private fun assertDraft(expected: String) {
        await(editor)
        assertEquals(expected, app.onNode(editor).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    private fun field(label: String): SemanticsNodeInteraction = visible(hasSetTextAction() and hasText(label))
    private fun online(endpoint: Endpoint) = hasText(endpoint.name) and hasContentDescription("在线")
    private fun button(label: String) = hasText(label) and hasClickAction()
    private fun click(matcher: SemanticsMatcher) { visible(matcher).performClick() }
    private fun exists(matcher: SemanticsMatcher) = app.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun await(matcher: SemanticsMatcher) = app.waitUntil(matcher.description, timeout) { exists(matcher) }
    private fun texts(matcher: SemanticsMatcher): List<String> {
        await(matcher)
        return app.onNode(matcher).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
    }
    private fun visible(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        await(matcher)
        val node = app.onNode(matcher)
        if (exists(matcher and hasAnyAncestor(hasScrollAction()))) node.performScrollTo()
        return node
    }

    private class Endpoint(val host: String, val port: Int, val user: String, val password: String, val name: String)
    private class Note(val bytes: ByteArray, val mtime: Int)

    private fun <T> withSftp(endpoint: Endpoint, pin: String, action: (ChannelSftp) -> T): T {
        val ssh = JSch()
        ssh.setHostKeyRepository(object : HostKeyRepository by ssh.hostKeyRepository {
            override fun check(host: String, key: ByteArray): Int =
                if ("SHA256:" + sha256(key.inputStream()) == pin) HostKeyRepository.OK else HostKeyRepository.CHANGED
        })
        val session = ssh.getSession(endpoint.user, endpoint.host.removeSurrounding("[", "]"), endpoint.port)
        try {
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setConfig("PreferredAuthentications", "password")
            session.setPassword(endpoint.password)
            session.timeout = 20_000
            session.connect(12_000)
            val channel = session.openChannel("sftp") as ChannelSftp
            try { channel.connect(12_000); return action(channel) } finally { channel.disconnect() }
        } finally { session.disconnect() }
    }

    private fun sha256(input: InputStream): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        while (true) {
            val length = input.read(buf)
            if (length < 0) break
            hash.update(buf, 0, length)
        }
        return Base64.encodeToString(hash.digest(), Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun restoreNote(channel: ChannelSftp, note: Note) {
        if (!channel.get(NOTE).use { it.readBytes() }.contentEquals(note.bytes)) {
            channel.put(note.bytes.inputStream(), NOTE)
            assertArrayEquals("fixture 字节还原失败", note.bytes, channel.get(NOTE).use { it.readBytes() })
        }
        channel.setMtime(NOTE, note.mtime)
    }

    private fun removeTestSettings(prefs: SharedPreferences, before: Set<String>, names: Set<String>, pins: Map<String, String>) {
        val current = prefs.all
        val profiles = current.filter { (key, value) -> key !in before && key.startsWith("profile/") &&
            key.endsWith("/name") && value is String && value in names }.keys.map { it.removeSuffix("name") }
        val owned = current.keys.filter { key -> key !in before &&
            (profiles.any { key.startsWith(it) } || (key in pins && current[key] == pins[key])) }
        val changes = prefs.edit()
        owned.forEach { changes.remove(it) }
        check(changes.commit()) { "本次主机资料或指纹清理失败" }
    }

    private companion object {
        const val NOTE = "/dir/sub/笔记.txt"
        const val VIDEO = "/测试视频.mp4"
    }
}
