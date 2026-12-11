package com.github.tvbox.osc.mobile.ext.catzip

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * 本地猫源 ZIP 校验与解压。规则对齐 Arcane：
 * 包内唯一 index.js 与 index.config.js；有 .md5 sidecar 时校验一致；
 * 防路径越界与重复条目。纯 JVM 逻辑，可单元测试。
 */
object CatZipImporter {

    data class Result(val files: List<String>, val md5Checked: Boolean)

    class ImportException(message: String) : Exception(message)

    private val REQUIRED = listOf("index.js", "index.config.js")
    private val SIDECARS = mapOf("index.js.md5" to "index.js", "index.config.js.md5" to "index.config.js")

    /**
     * 校验并解压到 [targetDir]（先解到同级临时目录，全部成功后整体替换，
     * 失败不破坏已有猫源）。[log] 接收每步日志。
     */
    fun importZip(open: () -> InputStream, targetDir: File, log: (String) -> Unit): Result {
        // 第一遍：收集条目并校验结构
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(open().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                if (!entry.isDirectory) {
                    if (name.startsWith("/") || name.split('/').any { it == ".." }) {
                        throw ImportException("ZIP 路径越界：$name")
                    }
                    if (entries.containsKey(name)) throw ImportException("ZIP 重复条目：$name")
                    entries[name] = zip.readBytes()
                }
                entry = zip.nextEntry
            }
        }
        log("读取 ZIP 完成，共 ${entries.size} 个文件：${entries.keys.joinToString()}")

        // 唯一 index.js / index.config.js（允许在任意一层目录内，但必须唯一）
        val located = HashMap<String, String>()
        for (req in REQUIRED) {
            val hits = entries.keys.filter { it == req || it.endsWith("/$req") }
            if (hits.isEmpty()) throw ImportException("ZIP 缺少 $req")
            if (hits.size > 1) throw ImportException("ZIP 需包含唯一的 $req，实际 ${hits.size} 个")
            located[req] = hits.single()
        }
        val baseDir = located.getValue("index.js").removeSuffix("index.js")
        if (located.getValue("index.config.js").removeSuffix("index.config.js") != baseDir) {
            throw ImportException("index.js 与 index.config.js 不在同一目录")
        }
        log("结构校验通过，猫源目录前缀：${baseDir.ifEmpty { "(根目录)" }}")

        // md5 sidecar 校验（有才校验）
        var md5Checked = false
        for ((sidecar, target) in SIDECARS) {
            val sidecarBytes = entries[baseDir + sidecar] ?: continue
            val expected = String(sidecarBytes, Charsets.UTF_8).trim().lowercase()
            val actual = md5Hex(entries.getValue(located.getValue(target)))
            if (expected != actual) {
                throw ImportException("$target 校验失败：md5 不一致（期望 $expected，实际 $actual）")
            }
            md5Checked = true
            log("$target md5 校验通过")
        }
        if (!md5Checked) log("ZIP 无 md5 sidecar，跳过校验")

        // 解压到临时目录后整体替换
        val parent = targetDir.absoluteFile.parentFile
        parent.mkdirs()
        val tmp = File(parent, targetDir.name + ".tmp-" + System.currentTimeMillis())
        try {
            var written = 0
            for ((name, bytes) in entries) {
                if (!name.startsWith(baseDir)) continue
                val rel = name.removePrefix(baseDir)
                if (rel.isEmpty()) continue
                val out = File(tmp, rel)
                if (!out.canonicalPath.startsWith(tmp.canonicalPath + File.separator)) {
                    throw ImportException("ZIP 路径越界：$name")
                }
                out.parentFile?.mkdirs()
                out.writeBytes(bytes)
                written++
            }
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!tmp.renameTo(targetDir)) {
                tmp.copyRecursively(targetDir, overwrite = true)
                tmp.deleteRecursively()
            }
            log("解压完成：$written 个文件 -> ${targetDir.absolutePath}")
            return Result(entries.keys.filter { it.startsWith(baseDir) }.map { it.removePrefix(baseDir) }, md5Checked)
        } catch (e: Exception) {
            tmp.deleteRecursively()
            throw e
        }
    }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
