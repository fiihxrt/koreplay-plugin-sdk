package com.github.tvbox.osc.mobile.ext.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HostProfileTest {
    private val profile = HostProfile("one", "家里的服务器", "server.example", 22, "alice")

    @Test
    fun acceptsDnsIpv4AndIpv6WithoutResolvingThem() {
        val hosts = listOf(
            "localhost", " ssh-2.example.invalid ", "HOST.EXAMPLE.", "例子.测试",
            "a".repeat(63), List(4) { "a".repeat(if (it == 3) 61 else 63) }.joinToString("."),
            "0.0.0.0", "255.255.255.255", "::", "::1", "[::1]", "2001:DB8::",
            "2001:0db8:0:0:0:ff00:0042:8329", "[::ffff:192.0.2.1]", "[fe80::1%wlan0]",
        )
        for (host in hosts) {
            assertNull(host, profileError("开发机", host, " 65535 ", "alice@example"))
        }
        assertNull(profileError("开发机", "localhost", "1", "alice"))
        assertEquals("2001:db8::1", sshHost(" [2001:db8::1] "))
        assertEquals("fe80::1%WLAN0", sshHost("[fe80::1%WLAN0]"))
        assertEquals("host.example.", sshHost(" HOST.Example. "))
        assertEquals("xn--fsqu00a.xn--0zwm56d", sshHost("例子.测试"))
    }

    @Test
    fun rejectsMalformedHostsAndEmbeddedConnectionDetails() {
        val badHosts = listOf(
            "", " ", ".", "-name", "name-.test", "a..b", "name_local", "two hosts",
            "a".repeat(64), List(4) { "a".repeat(63) }.joinToString("."), "host\n",
            "ssh://server", "user:secret@server", "server/path", "host?query", "host#fragment",
            "host:22", "[host]", "[127.0.0.1]", "[::1", "::1]", "[::1]:22", "[[::1]]",
            "256.1.2.3", "127.1", "01.2.3.4", "1.2.3.4.5", "12:34", "1:2:3:4:5:6:7:8:9",
            "1:2:3:4:5:6:7:8::", "1::2::3", "1:::2", "::12345", "::gg", "fe80::1%",
            "fe80::1%wlan0%1", "::ffff:256.0.2.1", "::192.0.2.1:1",
        )
        for (host in badHosts) assertNotNull(host, profileError("开发机", host, "22", "alice"))
    }

    @Test
    fun reportsTheFieldThatNeedsCorrectionInChinese() {
        assertEquals("请输入主机名称", profileError("  ", "server", "22", "alice"))
        assertEquals("请输入主机地址", profileError("开发机", " ", "22", "alice"))
        assertEquals("请输入用户名", profileError("开发机", "server", "22", "\t"))
        assertNotNull(profileError("开发\n机", "server", "22", "alice"))
        assertNotNull(profileError("开发机", "server", "22", "ali\u0000ce"))
        for (port in listOf("", " ", "0", "65536", "-1", "+22", "2 2", "22\n", "２２", "2.2", "99999999999")) {
            assertEquals(port, "端口必须是 1 到 65535 之间的整数", profileError("开发机", "server", port, "alice"))
        }
    }

    @Test
    fun reloadsUpdatesAndRemovesProfilesById() {
        val prefs = MemoryHostPreferences()
        val first = HostStore(prefs)
        val second = HostStore(prefs)
        assertTrue(first.load().isEmpty())
        val other = profile.copy(id = "one/host", user = "bob")
        first.save(profile)
        first.save(other)
        val edited = profile.copy(name = " 测试机器 ", host = " [::1] ", port = 2222, group = "工作", favorite = true)
        second.save(edited)
        assertEquals(setOf(other, edited.copy(name = "测试机器", host = "[::1]")), first.load().toSet())
        second.remove("one")
        first.remove("one")
        assertEquals(listOf(other), HostStore(prefs).load())
        val storedFields = setOf("name", "host", "port", "user", "group", "favorite", "mac", "lastConnected")
        assertEquals(storedFields.map { "profile/${other.id}/$it" }.toSet(), prefs.snapshot().keys)
        second.remove(other.id)
        assertTrue(first.load().isEmpty())
    }

    @Test
    fun ignoresBrokenRecordsAndDefaultsMissingOptionalFields() {
        val prefs = MemoryHostPreferences()
        val store = HostStore(prefs)
        store.save(profile)
        store.save(profile.copy(id = "bad"))
        prefs.commit(mapOf("profile/bad/port" to "wrong", "profile/one/group" to null, "profile/one/favorite" to null))
        assertEquals(listOf(profile), store.load())
        assertThrows(IllegalArgumentException::class.java) { store.save(profile.copy(host = "ssh://host")) }
        assertThrows(IllegalArgumentException::class.java) { store.save(profile.copy(id = " ")) }
        assertEquals(listOf(profile), store.load())
    }

    @Test
    fun profileWriteFailuresReachTheCaller() {
        val prefs = MemoryHostPreferences()
        val store = HostStore(prefs)
        prefs.failNextWrite = true
        assertThrows(IllegalStateException::class.java) { store.save(profile) }
        store.save(profile)
        prefs.failNextWrite = true
        assertThrows(IllegalStateException::class.java) { store.remove(profile.id) }
    }

    @Test
    fun trustSurvivesProfileDeletionAndIsSharedOnlyForTheSameEndpoint() {
        val prefs = MemoryHostPreferences()
        val alice = HostStore(prefs)
        val bob = HostStore(prefs)
        alice.save(profile)
        bob.save(profile.copy(id = "two", user = "bob"))
        assertNull(alice.fingerprint("SERVER.example", 22))
        assertTrue(alice.trustFirst("SERVER.example", 22, "SHA256:AbC"))
        assertTrue(bob.trustFirst("server.example.", 22, "SHA256:AbC"))
        assertFalse(bob.trustFirst("server.example", 22, "SHA256:abc"))
        assertTrue(bob.trustFirst("server.example", 2222, "port2"))
        assertTrue(bob.trustFirst("other.example", 22, "host2"))
        bob.remove("two")
        alice.remove("one")
        val reopened = HostStore(prefs)
        assertEquals("SHA256:AbC", reopened.fingerprint("server.example", 22))
        assertEquals("port2", reopened.fingerprint("server.example", 2222))
        assertEquals("host2", reopened.fingerprint("other.example", 22))
    }

    @Test
    fun equivalentIpv6LiteralsUseOnePinAndPreserveTheInterfaceScope() {
        val store = HostStore(MemoryHostPreferences())
        assertTrue(store.trustFirst(" [2001:DB8::42] ", 22, "v6"))
        assertEquals("v6", store.fingerprint("2001:0db8:0:0:0:0:0:0042", 22))
        assertFalse(store.trustFirst("2001:db8::42", 22, "changed"))
        assertTrue(store.trustFirst("[::ffff:192.0.2.1]", 22, "mapped"))
        assertEquals("mapped", store.fingerprint("::ffff:c000:201", 22))
        assertTrue(store.trustFirst("[fe80::1%eth0]", 22, "scoped"))
        assertEquals("scoped", store.fingerprint("fe80::1%eth0", 22))
        assertNull(store.fingerprint("fe80::1%ETH0", 22))
        assertNull(store.fingerprint("fe80::1", 22))
    }

    @Test
    fun invalidTrustRequestsAndFailedWritesCannotEstablishTrust() {
        val prefs = MemoryHostPreferences()
        val store = HostStore(prefs)
        assertFalse(store.trustFirst("[bad]", 22, "key"))
        assertFalse(store.trustFirst("host", 65536, "key"))
        assertNull(store.fingerprint("host", 0))
        assertFalse(store.trustFirst("host", 22, " "))
        assertFalse(store.trustFirst("host", 22, "a\nb"))
        assertTrue(prefs.snapshot().isEmpty())
        prefs.failNextWrite = true
        assertFalse(store.trustFirst("host", 22, "unwritten"))
        assertNull(store.fingerprint("host", 22))
        assertTrue(store.trustFirst("host", 22, "written"))
        assertFalse(store.trustFirst("host", 22, "unwritten"))
    }

    @Test
    fun simultaneousFirstTrustAcrossStoresHasExactlyOneWinner() {
        val prefs = MemoryHostPreferences()
        val workers = 8
        val barrier = CyclicBarrier(workers)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val attempts = (1..workers).map { index ->
                pool.submit(Callable {
                    val store = HostStore(prefs)
                    val host = if (index % 2 == 0) "[::1]" else "0:0:0:0:0:0:0:1"
                    val key = "key-$index"
                    barrier.await(5, TimeUnit.SECONDS)
                    key to store.trustFirst(host, 22, key)
                })
            }
            val winners = attempts.map { it.get(10, TimeUnit.SECONDS) }.filter { it.second }
            assertEquals(1, winners.size)
            assertEquals(winners.single().first, HostStore(prefs).fingerprint("::1", 22))
        } finally {
            pool.shutdownNow()
        }
    }

    private class MemoryHostPreferences : HostPreferences {
        private val values = mutableMapOf<String, String>()
        var failNextWrite = false

        @Synchronized
        override fun snapshot(): Map<String, String> = values.toMap()

        @Synchronized
        override fun commit(changes: Map<String, String?>): Boolean {
            for ((key, value) in changes) {
                if (value == null) values.remove(key) else values[key] = value
            }
            if (!failNextWrite) return true
            failNextWrite = false
            return false
        }
    }
}
