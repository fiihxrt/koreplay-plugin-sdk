package com.koreplay.devhost

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runners.model.MultipleFailureException
import java.io.Closeable
import java.util.UUID

/**
 * Run against the independent dual SSH exec fixture. sshHost defaults to 127.0.0.1.
 * For each suffix A/B supply sshPort, sshUser, sshPassword and sshPin (SHA256 fingerprint).
 * The fixture runner supplies all eight arguments. A fresh Activity/Workspace must reconnect
 * without any password input. Only disposable fixture container IDs and host profiles are used.
 */
class SshOperationsIntegrationTest {
    @get:Rule val app = createEmptyComposeRule()
    private val prefs get() = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("ssh.hosts", Context.MODE_PRIVATE)
    private val runId = UUID.randomUUID().toString().take(12)
    private val newPins = mutableMapOf<String, String>()
    private val timeout = 35_000L

    private class Endpoint(val side: String, val name: String, val host: String, val port: Int,
                           val user: String, val password: String, val pin: String) {
        val container = "fixture-${side.lowercase()}"
    }

    private fun endpoint(side: String): Endpoint {
        val args = InstrumentationRegistry.getArguments()
        fun required(prefix: String): String {
            val key = "ssh$prefix$side"
            val value = args.getString(key)
            assumeTrue("缺少测试 fixture 参数 $key", !value.isNullOrBlank())
            return requireNotNull(value)
        }
        val port = required("Port").toInt()
        require(port in 1..65535)
        return Endpoint(side, "运维验收-$side-$runId", args.getString("sshHost") ?: "127.0.0.1", port,
            required("User"), required("Password"), required("Pin"))
    }

    @Test fun savedLoginsMetricsAndDockerStayWithTheirHost() {
        val a = endpoint("A")
        val b = endpoint("B")
        require(a.port != b.port && a.pin != b.pin && a.user != b.user && a.password != b.password)
        val originalKeys = prefs.all.keys.toSet()
        var activity = ActivityScenario.launch(MainActivity::class.java)
        Closeable {
            activity.close()
            val failures = mutableListOf<Throwable>()
            // A new workspace starts at the library even after a failure inside a modal or an editor.
            runCatching {
                ActivityScenario.launch(MainActivity::class.java).use {
                    enterSettings()
                    for (host in listOf(a, b)) runCatching { deleteOwnProfile(host) }.exceptionOrNull()?.let(failures::add)
                }
            }.exceptionOrNull()?.let(failures::add)
            val changes = prefs.edit()
            newPins.forEach { (key, pin) ->
                if (key !in originalKeys && prefs.getString(key, null) == pin) changes.remove(key)
            }
            if (!changes.commit()) failures.add(AssertionError("无法清理测试指纹"))
            MultipleFailureException.assertEmpty(failures)
        }.use {
            enterSettings()
            addSavedHost(a)
            connect(a, first = true)
            verifyFileListing(a)
            showMetrics(a, refresh = true)
            library()
            addSavedHost(b)
            connect(b, first = true)
            verifyFileListing(b)
            showMetrics(b, refresh = true)
            click(online(a))
            showMetrics(a)
            click(online(b))
            showMetrics(b)

            // Destroy the owner (and its ViewModelStore) so a live session or one-shot password
            // cannot satisfy the reconnect assertion. Do not enter any password in the new activity.
            activity.close()
            activity = ActivityScenario.launch(MainActivity::class.java)
            enterSettings()
            selectHost(a)
            connect(a, first = false)
            showMetrics(a)
            library()
            selectHost(b)
            connect(b, first = false)
            showMetrics(b)

            val baselineB = dockerLogs(b)
            click(online(a))
            val baselineA = dockerLogs(a)
            changeContainer(a, "停止")
            val stopped = dockerLogs(a)
            assertEquals(baselineA.copy(stops = baselineA.stops + 1), stopped)
            click(online(b))
            assertEquals(baselineB, dockerLogs(b))
            click(online(a))
            changeContainer(a, "启动")
            changeContainer(a, "重启")
            assertEquals(stopped.copy(starts = stopped.starts + 1, restarts = stopped.restarts + 1), dockerLogs(a))
            click(online(b))
            assertEquals(baselineB, dockerLogs(b))
        }
    }

    private fun enterSettings() { click(button("设置")); click(button("SSH 管理")) }

    private fun addSavedHost(host: Endpoint) {
        click(button("添加主机"))
        for ((label, value) in listOf("主机名称" to host.name, "主机地址" to host.host, "端口" to host.port.toString(),
            "用户名" to host.user, "密码" to host.password)) {
            visible(hasSetTextAction() and hasText(label)).performTextReplacement(value)
        }
        val rememberPassword = hasText("在此设备保存密码") and isToggleable()
        if (exists(rememberPassword and isOff())) click(rememberPassword)
        app.onNode(rememberPassword).assertIsOn()
        click(button("保存"))
    }

    private fun connect(host: Endpoint, first: Boolean) {
        click(button("连接主机"))
        val prompt = hasText("核对服务器指纹")
        await(online(host) or prompt or hasText("连接到 ${host.name}") or hasText("主机指纹已变更"))
        app.onNode(hasText("连接到 ${host.name}")).assertDoesNotExist()
        app.onNode(hasText("主机指纹已变更")).assertDoesNotExist()
        if (exists(prompt)) {
            assertTrue("已信任的测试端点不应再次询问", first)
            await(hasText(host.pin))
            val before = prefs.all.keys.toSet()
            try { click(button("信任并连接")) } finally {
                prefs.all.forEach { (key, value) ->
                    if (key !in before && key.startsWith("fingerprint/${host.port}/") && value == host.pin) newPins[key] = host.pin
                }
            }
        } else {
            assertTrue("只接受已固定到专用 fixture 的端点", prefs.all.any { (key, value) ->
                key.startsWith("fingerprint/${host.port}/") && value == host.pin
            })
        }
        await(online(host))
    }

    private fun selectHost(host: Endpoint) {
        val row = button(host.name)
        app.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        click(row)
        await(button("连接主机"))
    }

    private fun library() {
        click(button("主机库"))
        if (exists(hasText("主机详情"))) click(hasContentDescription("返回"))
        await(button("添加主机"))
    }

    private fun deleteOwnProfile(host: Endpoint) {
        fun stored() = prefs.all.any { (key, value) -> key.startsWith("profile/") && key.endsWith("/name") && value == host.name }
        if (!stored()) return
        selectHost(host)
        click(button("删除"))
        await(hasText("删除主机？"))
        await(hasText("“${host.name}”", substring = true))
        click(button("删除") and hasAnyAncestor(isDialog()))
        app.waitUntil("删除本轮主机及其保存的密码", timeout) { !stored() }
    }

    private fun verifyFileListing(host: Endpoint) {
        click(button("文件"))
        for (section in listOf("概览", "容器", "传输")) await(button(section))
        await(hasText("/"))
        val marker = button("only-${host.side}.txt")
        app.onNode(hasScrollToIndexAction()).performScrollToNode(marker)
        await(marker)
    }

    private fun showMetrics(host: Endpoint, refresh: Boolean = false) {
        click(button("概览"))
        val identity = hasText("主机名　probe-${host.side.lowercase()}")
        await(identity)
        await(hasText(if (host.side == "A") "已用 75.0%" else "已用 50.0%"))
        await(hasText("占用 30.0%"))
        await(hasText("已用 40%"))
        await(hasText("1 天 2 小时"))
        if (refresh) {
            // The first load average increases on each real exec request. A stale timestamp or
            // another host's cached values cannot satisfy the assertion after refresh.
            val load = SemanticsMatcher("fixture 的 1 分钟负载") { node ->
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { Regex("[0-9]+\\.25").matches(it.text) }
            }
            await(load)
            val previous = app.onNode(load).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            click(button("刷新") and isEnabled())
            app.waitUntil("同一主机返回更新的采样", timeout) {
                app.onAllNodes(load).fetchSemanticsNodes().any { node ->
                    node.config[SemanticsProperties.Text].any { (it.text.toDoubleOrNull() ?: 0.0) > previous.toDouble() }
                }
            }
            await(identity)
        }
    }

    private data class Counts(val starts: Int, val stops: Int, val restarts: Int)

    private fun expandContainer(host: Endpoint) {
        click(button("容器"))
        await(hasContentDescription("刷新") and isEnabled())
        val list = app.onNode(hasScrollToIndexAction())
        val row = button(host.container)
        list.performScrollToNode(row)
        // Clicking an already-expanded row would collapse the actions.
        if (!exists(button("近期日志"))) click(row)
        await(button("近期日志"))
    }

    private fun clickContainerAction(host: Endpoint, label: String) {
        expandContainer(host)
        // The buttons are in a horizontal scroller within the last (and only) container row.
        // Bring that row's bottom into the lazy viewport before scrolling the button horizontally.
        val list = app.onNode(hasScrollToIndexAction())
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, 10_000f) }
        val action = visible(button(label) and isEnabled())
        action.assertIsDisplayed().performClick()
    }

    private fun dockerLogs(host: Endpoint): Counts {
        clickContainerAction(host, "近期日志")
        val log = hasText("fixture=${host.side} container=${host.container}", substring = true)
        await(hasText("最近 100 行"))
        // The log page is lazy. Wait for network completion before searching off-screen rows.
        await(hasContentDescription("刷新") and isEnabled())
        app.onNode(hasScrollToIndexAction()).performScrollToNode(log)
        await(log)
        val countLine = hasText("starts=", substring = true)
        app.onNode(hasScrollToIndexAction()).performScrollToNode(countLine)
        val text = app.onNode(countLine).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        val counts = requireNotNull(Regex("starts=(\\d+) stops=(\\d+) restarts=(\\d+)").find(text)).groupValues.drop(1).map(String::toInt)
        click(hasContentDescription("返回"))
        return Counts(counts[0], counts[1], counts[2])
    }

    private fun changeContainer(host: Endpoint, label: String) {
        clickContainerAction(host, label)
        val dialog = hasAnyAncestor(isDialog())
        val address = if (':' in host.host) "[${host.host.removeSurrounding("[", "]")}]" else host.host
        val endpoint = "$address:${host.port}"
        await(hasText("主机：${host.name}（$endpoint）\n容器：${host.container}\nID：${host.side.lowercase().repeat(12)}") and dialog)
        click(button("确认$label") and dialog)
        val state = if (label == "停止") "已退出" else "运行中"
        val row = button(host.container) and hasText(state)
        await(hasContentDescription("刷新") and isEnabled())
        // Feedback reports command completion. The row below checks the subsequent Docker ls result.
        app.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("已$label ${host.container}"))
        app.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        await(row)
        await(button(if (label == "停止") "启动" else "停止") and isEnabled())
    }

    private fun online(host: Endpoint) = hasText(host.name) and hasContentDescription("在线")
    private fun button(label: String) = hasText(label) and hasClickAction()
    private fun click(matcher: SemanticsMatcher) { visible(matcher).performClick() }
    private fun visible(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        await(matcher)
        val node = app.onNode(matcher)
        if (exists(matcher and hasAnyAncestor(hasScrollAction()))) node.performScrollTo()
        return node
    }
    private fun exists(matcher: SemanticsMatcher) = app.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun await(matcher: SemanticsMatcher) = app.waitUntil(matcher.description, timeout) { exists(matcher) }
}
