@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.koreplay.devhost

import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.HostProfile
import com.github.tvbox.osc.mobile.ext.ssh.RemoteKind
import com.github.tvbox.osc.mobile.ext.ssh.SftpConnection
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class SshFileActionsIntegrationTest {
    @Test fun createAndRenameInsideFixtureRejectsExistingTargets() {
        val args = InstrumentationRegistry.getArguments()
        fun required(key: String): String {
            val value = args.getString(key)
            assumeTrue("需要专用的 SSH fixture 参数 $key", !value.isNullOrEmpty())
            return requireNotNull(value)
        }
        val profile = HostProfile("file-actions", "fixture", args.getString("sshHost") ?: "127.0.0.1",
            required("sshPortA").toInt(), required("sshUserA"))
        val pin = required("sshPinA")
        val client = SftpConnection()
        try {
            val initial = client.connect(profile, pin, required("sshPasswordA").toByteArray())
            val name = "studio-test-${UUID.randomUUID()}"
            val parent = initial.path.trimEnd('/') + "/" + name
            client.makeDirectory(initial.path, name)
            val cleanup = client.newSftpChannel()
            try {
                cleanup.connect(12_000)
                val source = "文件 [一].txt"
                val other = "已存在.txt"
                val renamed = "已改名 [二].txt"
                val original = "新文件\n".toByteArray()
                val occupied = "保留原件\r\n".toByteArray()
                val newDoc = client.makeFile(parent, source)
                assertEquals("", newDoc.text)
                assertEquals(0L, cleanup.lstat(newDoc.path).size)
                client.save(newDoc, original.toString(Charsets.UTF_8))
                assertThrows(IOException::class.java) { client.makeFile(parent, source) }
                assertArrayEquals(original, cleanup.get(newDoc.path).use { it.readBytes() })
                cleanup.put(occupied.inputStream(), "$parent/$other")
                client.makeDirectory(parent, "目录 一")
                assertThrows(IOException::class.java) { client.makeDirectory(parent, "目录 一") }
                val directory = client.list(parent).files.single { it.name == "目录 一" }
                assertEquals(RemoteKind.DIRECTORY, directory.kind)
                client.rename(directory, "目录 二")
                val file = client.list(parent).files.single { it.name == source }
                assertThrows(IOException::class.java) { client.rename(file, other) }
                assertArrayEquals(occupied, cleanup.get("$parent/$other").use { it.readBytes() })
                client.rename(file, renamed)
                assertEquals(setOf(renamed, other, "目录 二"), client.list(parent).files.map { it.name }.toSet())
                assertArrayEquals(original, cleanup.get("$parent/$renamed").use { it.readBytes() })
                assertThrows(IllegalArgumentException::class.java) { client.makeDirectory(parent, "../escape") }
            } finally {
                try {
                    if (cleanup.isConnected) {
                        client.list(parent).files.forEach { entry ->
                            if (entry.kind == RemoteKind.DIRECTORY) cleanup.rmdir(entry.path) else cleanup.rm(entry.path)
                        }
                        cleanup.rmdir(parent)
                    }
                } finally { cleanup.disconnect() }
            }
        } finally { client.close() }
    }
}
